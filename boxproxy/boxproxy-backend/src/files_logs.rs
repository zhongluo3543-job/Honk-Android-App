//! Sandboxed runtime file manager, streaming SHA-256 (`lf0.t` parity),
//! and bounded tail/level/regex log search engine — all I/O offloaded to `spawn_blocking`.

use crate::config_rules::parse_config_document;
use crate::error::ApiError;
use crate::state::BackendState;
use axum::{
    extract::{Query, State},
    Json,
};
use regex::RegexBuilder;
use ring::digest::{Context as DigestContext, SHA256};
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::fs::{self, File};
use std::io::{Read, Seek, SeekFrom, Write};
use std::path::{Component, Path, PathBuf};
use std::sync::Arc;
use std::time::UNIX_EPOCH;

const MAX_HASH_FILE_BYTES: u64 = 256 * 1024 * 1024;
const MAX_READ_TEXT_BYTES: u64 = 8 * 1024 * 1024;
const MAX_WRITE_TEXT_BYTES: usize = 16 * 1024 * 1024;
const MAX_LOG_TAIL_BYTES: u64 = 4 * 1024 * 1024;
const MAX_REGEX_BYTES: usize = 1024 * 1024;

pub fn sha256_bytes(data: &[u8]) -> String {
    let mut ctx = DigestContext::new(&SHA256);
    ctx.update(data);
    bytes_to_hex(ctx.finish().as_ref())
}

fn bytes_to_hex(bytes: &[u8]) -> String {
    let mut out = String::with_capacity(bytes.len() * 2);
    for b in bytes {
        use std::fmt::Write;
        let _ = write!(&mut out, "{b:02x}");
    }
    out
}

pub fn sha256_file_streaming(path: &Path) -> Result<(bool, u64, String), ApiError> {
    let meta = match fs::metadata(path) {
        Ok(m) if m.is_file() => m,
        _ => return Ok((false, 0, String::new())),
    };
    let len = meta.len();
    if len == 0 {
        return Ok((true, 0, String::new()));
    }
    if len > MAX_HASH_FILE_BYTES {
        return Err(ApiError::payload_too_large(format!(
            "file exceeds max hash size ({MAX_HASH_FILE_BYTES} bytes)"
        )));
    }
    let mut file = File::open(path)
        .map_err(|e| ApiError::storage(format!("open {} failed: {e}", path.display())))?;
    let mut ctx = DigestContext::new(&SHA256);
    let mut buf = [0u8; 64 * 1024];
    loop {
        let n = file
            .read(&mut buf)
            .map_err(|e| ApiError::storage(format!("read {} failed: {e}", path.display())))?;
        if n == 0 {
            break;
        }
        ctx.update(&buf[..n]);
    }
    Ok((true, len, bytes_to_hex(ctx.finish().as_ref())))
}

/// Resolves a relative path strictly inside `home`, rejecting `..`, root prefixes,
/// and symlink escapes outside `home`.
pub fn resolve_sandbox_path(home: &Path, raw: &str) -> Result<PathBuf, ApiError> {
    let cleaned = raw.trim().trim_start_matches('/');
    let mut rel = PathBuf::new();
    for comp in Path::new(cleaned).components() {
        match comp {
            Component::Normal(p) => rel.push(p),
            Component::CurDir => {}
            Component::ParentDir | Component::RootDir | Component::Prefix(_) => {
                return Err(ApiError::forbidden_path(
                    "path traversal outside box_home is forbidden",
                ));
            }
        }
    }
    let canon_home = fs::canonicalize(home).unwrap_or_else(|_| home.to_path_buf());
    let candidate = canon_home.join(&rel);
    if candidate.exists() {
        let canon = fs::canonicalize(&candidate)
            .map_err(|e| ApiError::storage(format!("canonicalize failed: {e}")))?;
        if !canon.starts_with(&canon_home) {
            return Err(ApiError::forbidden_path("symlink escape outside box_home"));
        }
        return Ok(canon);
    }
    // Check nearest existing ancestor for symlink safety
    let mut ancestor = candidate.parent();
    while let Some(a) = ancestor {
        if a.exists() {
            let canon_a = fs::canonicalize(a)
                .map_err(|e| ApiError::storage(format!("canonicalize ancestor failed: {e}")))?;
            if !canon_a.starts_with(&canon_home) {
                return Err(ApiError::forbidden_path("ancestor symlink escape outside box_home"));
            }
            break;
        }
        ancestor = a.parent();
    }
    Ok(candidate)
}

pub fn write_file_atomic_in_sandbox(
    home: &Path,
    rel: &str,
    data: &[u8],
) -> Result<PathBuf, ApiError> {
    if data.len() > MAX_WRITE_TEXT_BYTES {
        return Err(ApiError::payload_too_large("file exceeds 16 MiB write cap"));
    }
    let target = resolve_sandbox_path(home, rel)?;
    if target == fs::canonicalize(home).unwrap_or_else(|_| home.to_path_buf()) {
        return Err(ApiError::forbidden_path("cannot overwrite box_home root"));
    }
    if let Some(parent) = target.parent() {
        fs::create_dir_all(parent)
            .map_err(|e| ApiError::storage(format!("create parent dir failed: {e}")))?;
    }
    let tmp = target.with_extension(format!(
        "tmp.{}",
        boxctl::clashapi_history::now_ms()
    ));
    {
        let mut f = File::create(&tmp)
            .map_err(|e| ApiError::storage(format!("create temp file failed: {e}")))?;
        f.write_all(data)
            .map_err(|e| ApiError::storage(format!("write temp file failed: {e}")))?;
        let _ = f.sync_all();
    }
    fs::rename(&tmp, &target).map_err(|e| {
        let _ = fs::remove_file(&tmp);
        ApiError::storage(format!("atomic rename failed: {e}"))
    })?;
    Ok(target)
}

fn modified_ms(meta: &fs::Metadata) -> i64 {
    meta.modified()
        .ok()
        .and_then(|t| t.duration_since(UNIX_EPOCH).ok())
        .map(|d| d.as_millis() as i64)
        .unwrap_or(0)
}

#[derive(Debug, Deserialize)]
pub struct Sha256Request {
    pub path: String,
}

/// Streams SHA-256 digest of a file (exact `lf0.t(File)` parity: returns `""` when missing/empty).
pub async fn post_file_sha256(
    State(state): State<Arc<BackendState>>,
    Json(req): Json<Sha256Request>,
) -> Result<Json<Value>, ApiError> {
    let raw = req.path.trim().to_string();
    if raw.is_empty() {
        return Ok(Json(json!({
            "ok": true,
            "exists": false,
            "size_bytes": 0,
            "sha256": "",
        })));
    }
    let home = state.home.clone();
    let target = if Path::new(&raw).is_absolute() {
        // Allow hashing app-owned files (e.g. extracted cores / caches inside app data dir)
        let p = PathBuf::from(&raw);
        let app_root = home.parent().and_then(|p| p.parent()).unwrap_or(&home);
        let canon_app = fs::canonicalize(app_root).unwrap_or_else(|_| app_root.to_path_buf());
        if p.exists() {
            let canon_p = fs::canonicalize(&p)
                .map_err(|e| ApiError::storage(format!("canonicalize failed: {e}")))?;
            if !canon_p.starts_with(&canon_app) && !canon_p.starts_with(std::env::temp_dir()) {
                return Err(ApiError::forbidden_path(
                    "absolute sha256 path outside app sandbox",
                ));
            }
            canon_p
        } else {
            p
        }
    } else {
        resolve_sandbox_path(&home, &raw)?
    };

    let (exists, size_bytes, sha256) =
        tokio::task::spawn_blocking(move || sha256_file_streaming(&target))
            .await
            .map_err(|e| ApiError::internal(format!("sha256 task failed: {e}")))??;

    Ok(Json(json!({
        "ok": true,
        "exists": exists,
        "size_bytes": size_bytes,
        "sha256": sha256,
    })))
}

#[derive(Debug, Deserialize)]
pub struct FilePathQuery {
    #[serde(default)]
    pub path: String,
}

#[derive(Debug, Serialize)]
pub struct FileEntryDto {
    pub name: String,
    pub relative_path: String,
    pub is_dir: bool,
    pub size_bytes: u64,
    pub modified_ms: i64,
    pub extension: String,
    pub editable: bool,
}

pub async fn get_files_list(
    State(state): State<Arc<BackendState>>,
    Query(q): Query<FilePathQuery>,
) -> Result<Json<Value>, ApiError> {
    let home = state.home.clone();
    let rel = q.path;
    let out = tokio::task::spawn_blocking(move || -> Result<Value, ApiError> {
        let dir = resolve_sandbox_path(&home, &rel)?;
        if !dir.exists() {
            return Err(ApiError::not_found(format!("directory not found: {rel}")));
        }
        if !dir.is_dir() {
            return Err(ApiError::bad_request(format!("not a directory: {rel}")));
        }
        let canon_home = fs::canonicalize(&home).unwrap_or_else(|_| home.clone());
        let mut entries = Vec::new();
        for item in fs::read_dir(&dir)
            .map_err(|e| ApiError::storage(format!("read_dir failed: {e}")))?
            .flatten()
        {
            let p = item.path();
            let Ok(meta) = item.metadata() else {
                continue;
            };
            let name = item.file_name().to_string_lossy().to_string();
            let ext = p
                .extension()
                .and_then(|e| e.to_str())
                .unwrap_or("")
                .to_ascii_lowercase();
            let editable = !meta.is_dir()
                && matches!(
                    ext.as_str(),
                    "yaml" | "yml" | "json" | "jsonc" | "dae" | "txt" | "list" | "sh" | "js" | "log" | "conf"
                );
            let rel_path = p
                .strip_prefix(&canon_home)
                .unwrap_or(&p)
                .to_string_lossy()
                .to_string();
            entries.push(FileEntryDto {
                name,
                relative_path: rel_path,
                is_dir: meta.is_dir(),
                size_bytes: if meta.is_dir() { 0 } else { meta.len() },
                modified_ms: modified_ms(&meta),
                extension: ext,
                editable,
            });
        }
        entries.sort_by(|a, b| {
            b.is_dir
                .cmp(&a.is_dir)
                .then_with(|| a.name.to_ascii_lowercase().cmp(&b.name.to_ascii_lowercase()))
        });
        Ok(json!({
            "ok": true,
            "path": rel,
            "count": entries.len(),
            "entries": entries,
        }))
    })
    .await
    .map_err(|e| ApiError::internal(format!("list files task failed: {e}")))??;
    Ok(Json(out))
}

pub async fn get_file_content(
    State(state): State<Arc<BackendState>>,
    Query(q): Query<FilePathQuery>,
) -> Result<Json<Value>, ApiError> {
    if q.path.trim().is_empty() {
        return Err(ApiError::bad_request("path query parameter is required"));
    }
    let home = state.home.clone();
    let rel = q.path;
    let out = tokio::task::spawn_blocking(move || -> Result<Value, ApiError> {
        let target = resolve_sandbox_path(&home, &rel)?;
        let meta = fs::metadata(&target)
            .map_err(|_| ApiError::not_found(format!("file not found: {rel}")))?;
        if !meta.is_file() {
            return Err(ApiError::bad_request(format!("not a regular file: {rel}")));
        }
        if meta.len() > MAX_READ_TEXT_BYTES {
            return Err(ApiError::payload_too_large("file exceeds 8 MiB read limit"));
        }
        let bytes = fs::read(&target)
            .map_err(|e| ApiError::storage(format!("read file failed: {e}")))?;
        let sha256 = sha256_bytes(&bytes);
        let content = String::from_utf8(bytes)
            .map_err(|_| ApiError::bad_request("file is not valid UTF-8 text"))?;
        Ok(json!({
            "ok": true,
            "path": rel,
            "size_bytes": meta.len(),
            "modified_ms": modified_ms(&meta),
            "sha256": sha256,
            "content": content,
        }))
    })
    .await
    .map_err(|e| ApiError::internal(format!("read file task failed: {e}")))??;
    Ok(Json(out))
}

#[derive(Debug, Deserialize)]
pub struct WriteFileRequest {
    pub path: String,
    pub content: String,
    #[serde(default)]
    pub validate_format: Option<String>,
}

pub async fn put_file_content(
    State(state): State<Arc<BackendState>>,
    Json(req): Json<WriteFileRequest>,
) -> Result<Json<Value>, ApiError> {
    if req.path.trim().is_empty() {
        return Err(ApiError::bad_request("path is required"));
    }
    if req.content.len() > MAX_WRITE_TEXT_BYTES {
        return Err(ApiError::payload_too_large("content exceeds 16 MiB write limit"));
    }
    let home = state.home.clone();
    let out = tokio::task::spawn_blocking(move || -> Result<Value, ApiError> {
        if let Some(ref fmt) = req.validate_format {
            if !fmt.trim().is_empty() {
                parse_config_document(&req.content, Some(fmt.as_str()))
                    .map_err(ApiError::parse_error)?;
            }
        }
        let bytes = req.content.as_bytes();
        let sha256 = sha256_bytes(bytes);
        let written = write_file_atomic_in_sandbox(&home, &req.path, bytes)?;
        Ok(json!({
            "ok": true,
            "path": req.path,
            "absolute_path": written.to_string_lossy(),
            "size_bytes": bytes.len(),
            "sha256": sha256,
        }))
    })
    .await
    .map_err(|e| ApiError::internal(format!("write file task failed: {e}")))??;
    Ok(Json(out))
}

pub async fn delete_file_content(
    State(state): State<Arc<BackendState>>,
    Query(q): Query<FilePathQuery>,
) -> Result<Json<Value>, ApiError> {
    let trimmed = q.path.trim().trim_start_matches('/').to_string();
    if trimmed.is_empty()
        || trimmed == "box.db"
        || trimmed == "box.db-wal"
        || trimmed == "box.db-shm"
    {
        return Err(ApiError::forbidden_path(
            "deleting protected root or database file is forbidden",
        ));
    }
    let home = state.home.clone();
    let out = tokio::task::spawn_blocking(move || -> Result<Value, ApiError> {
        let target = resolve_sandbox_path(&home, &trimmed)?;
        if !target.exists() {
            return Err(ApiError::not_found(format!("path not found: {trimmed}")));
        }
        if target.is_dir() {
            fs::remove_dir_all(&target)
                .map_err(|e| ApiError::storage(format!("remove_dir_all failed: {e}")))?;
        } else {
            fs::remove_file(&target)
                .map_err(|e| ApiError::storage(format!("remove_file failed: {e}")))?;
        }
        Ok(json!({
            "ok": true,
            "deleted": trimmed,
        }))
    })
    .await
    .map_err(|e| ApiError::internal(format!("delete file task failed: {e}")))??;
    Ok(Json(out))
}

// ---------------------------------------------------------------------------
// Bounded Log Discovery & Search/Filter Engine
// ---------------------------------------------------------------------------

pub async fn get_log_files(State(state): State<Arc<BackendState>>) -> Result<Json<Value>, ApiError> {
    let home = state.home.clone();
    let out = tokio::task::spawn_blocking(move || -> Result<Value, ApiError> {
        let run_dir = home.join("run");
        let canon_home = fs::canonicalize(&home).unwrap_or_else(|_| home.clone());
        let mut logs = Vec::new();
        let mut dirs_to_scan = vec![run_dir.clone(), run_dir.join("logs"), run_dir.join("state")];
        for d in dirs_to_scan.drain(..) {
            let Ok(rd) = fs::read_dir(&d) else {
                continue;
            };
            for entry in rd.flatten() {
                let p = entry.path();
                if !p.is_file() {
                    continue;
                }
                let name = entry.file_name().to_string_lossy().to_string();
                if !name.ends_with(".log") {
                    continue;
                }
                let Ok(meta) = entry.metadata() else {
                    continue;
                };
                let canon_p = fs::canonicalize(&p).unwrap_or(p);
                let rel = canon_p
                    .strip_prefix(&canon_home)
                    .unwrap_or(&canon_p)
                    .to_string_lossy()
                    .to_string();
                logs.push(json!({
                    "name": name,
                    "path": rel,
                    "size_bytes": meta.len(),
                    "modified_ms": modified_ms(&meta),
                }));
            }
        }
        logs.sort_by(|a, b| {
            b["modified_ms"]
                .as_i64()
                .unwrap_or(0)
                .cmp(&a["modified_ms"].as_i64().unwrap_or(0))
        });
        Ok(json!({
            "ok": true,
            "count": logs.len(),
            "files": logs,
        }))
    })
    .await
    .map_err(|e| ApiError::internal(format!("scan logs task failed: {e}")))??;
    Ok(Json(out))
}

#[derive(Debug, Deserialize)]
pub struct LogQueryParams {
    pub file: String,
    #[serde(default)]
    pub level: String,
    #[serde(default)]
    pub q: String,
    #[serde(default)]
    pub regex: String,
    #[serde(default = "default_log_limit")]
    pub limit: usize,
    #[serde(default)]
    pub offset: usize,
    #[serde(default = "default_tail_true")]
    pub tail: bool,
}

fn default_log_limit() -> usize {
    200
}
fn default_tail_true() -> bool {
    true
}

fn detect_log_level(line: &str) -> &'static str {
    let upper = line.to_ascii_uppercase();
    if upper.contains("FATAL") || upper.contains("PANIC") || upper.contains("ERROR") || upper.contains("LEVEL=ERROR") || upper.contains("[E]") {
        "ERROR"
    } else if upper.contains("WARN") || upper.contains("LEVEL=WARN") || upper.contains("[W]") {
        "WARN"
    } else if upper.contains("DEBUG") || upper.contains("TRACE") || upper.contains("LEVEL=DEBUG") || upper.contains("[D]") {
        "DEBUG"
    } else {
        "INFO"
    }
}

pub async fn get_logs_query(
    State(state): State<Arc<BackendState>>,
    Query(params): Query<LogQueryParams>,
) -> Result<Json<Value>, ApiError> {
    if params.file.trim().is_empty() {
        return Err(ApiError::bad_request("file parameter is required"));
    }
    let home = state.home.clone();
    let out = tokio::task::spawn_blocking(move || -> Result<Value, ApiError> {
        let target = resolve_sandbox_path(&home, &params.file)?;
        let meta = fs::metadata(&target)
            .map_err(|_| ApiError::not_found(format!("log file not found: {}", params.file)))?;
        if !meta.is_file() {
            return Err(ApiError::bad_request("target is not a regular file"));
        }

        let rx = if !params.regex.trim().is_empty() {
            Some(
                RegexBuilder::new(params.regex.trim())
                    .case_insensitive(true)
                    .size_limit(MAX_REGEX_BYTES)
                    .build()
                    .map_err(|e| ApiError::bad_request(format!("invalid regex: {e}")))?,
            )
        } else {
            None
        };

        let mut file = File::open(&target)
            .map_err(|e| ApiError::storage(format!("open log failed: {e}")))?;
        let file_len = meta.len();
        let truncated = file_len > MAX_LOG_TAIL_BYTES;
        if truncated {
            file.seek(SeekFrom::End(-(MAX_LOG_TAIL_BYTES as i64)))
                .map_err(|e| ApiError::storage(format!("seek log failed: {e}")))?;
        }
        let mut buf = Vec::with_capacity(file_len.min(MAX_LOG_TAIL_BYTES) as usize);
        file.read_to_end(&mut buf)
            .map_err(|e| ApiError::storage(format!("read log failed: {e}")))?;

        let raw_text = String::from_utf8_lossy(&buf);
        let mut lines_iter = raw_text.lines();
        if truncated {
            // Drop partial first line after tail seek
            let _ = lines_iter.next();
        }

        let want_level = params.level.trim().to_ascii_uppercase();
        let want_q = params.q.trim().to_ascii_lowercase();
        let mut matched: Vec<Value> = Vec::new();

        for (idx, line) in lines_iter.enumerate() {
            let lvl = detect_log_level(line);
            if !want_level.is_empty() && want_level != "ALL" && lvl != want_level {
                continue;
            }
            if !want_q.is_empty() && !line.to_ascii_lowercase().contains(&want_q) {
                continue;
            }
            if let Some(ref r) = rx {
                if !r.is_match(line) {
                    continue;
                }
            }
            matched.push(json!({
                "line_no": idx + 1,
                "level": lvl,
                "text": line,
            }));
        }

        if params.tail {
            matched.reverse();
        }
        let total_matched = matched.len();
        let limit = params.limit.clamp(1, 2000);
        let page: Vec<Value> = matched.into_iter().skip(params.offset).take(limit).collect();

        Ok(json!({
            "ok": true,
            "file": params.file,
            "file_size_bytes": file_len,
            "truncated": truncated,
            "total_matched": total_matched,
            "returned": page.len(),
            "lines": page,
        }))
    })
    .await
    .map_err(|e| ApiError::internal(format!("log query task failed: {e}")))??;
    Ok(Json(out))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sandbox_blocks_path_traversal_and_hashes_streaming() {
        let dir = std::env::temp_dir().join(format!(
            "boxproxy-files-test-{}",
            boxctl::clashapi_history::now_ms()
        ));
        fs::create_dir_all(&dir).unwrap();
        assert!(resolve_sandbox_path(&dir, "../etc/passwd").is_err());

        let written = write_file_atomic_in_sandbox(&dir, "mihomo/test.yaml", b"port: 7890\n").unwrap();
        let (exists, len, digest) = sha256_file_streaming(&written).unwrap();
        assert!(exists);
        assert_eq!(len, 11);
        assert_eq!(digest.len(), 64);
        assert_eq!(digest, sha256_bytes(b"port: 7890\n"));

        let missing = sha256_file_streaming(&dir.join("nonexistent")).unwrap();
        assert_eq!(missing, (false, 0, String::new()));

        let _ = fs::remove_dir_all(&dir);
    }
}
