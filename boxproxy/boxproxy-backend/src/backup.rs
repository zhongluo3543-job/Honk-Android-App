//! Streaming ZIP backup, integrity inspection, and safe restore engine (`cp.smali` offload).
//! Defends against ZipSlip path traversal, symlink escapes, zip-bombs (>128 MiB / >2000 entries),
//! and verifies per-file SHA-256 digests from `manifest.json`.

use crate::error::ApiError;
use crate::files_logs::{resolve_sandbox_path, sha256_bytes, sha256_file_streaming, write_file_atomic_in_sandbox};
use crate::state::BackendState;
use axum::{extract::State, Json};
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::collections::{BTreeMap, HashSet};
use std::fs::{self, File};
use std::io::{Read, Write};
use std::path::{Component, Path, PathBuf};
use std::sync::Arc;
use zip::write::SimpleFileOptions;
use zip::{CompressionMethod, ZipArchive, ZipWriter};

const MAX_ARCHIVE_ENTRIES: usize = 2000;
const MAX_UNCOMPRESSED_TOTAL: u64 = 128 * 1024 * 1024;
const MAX_SINGLE_ENTRY_BYTES: u64 = 64 * 1024 * 1024;

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct BackupManifest {
    pub format: String,
    pub package: String,
    pub created_at_ms: i64,
    pub scopes: Vec<String>,
    pub files: BTreeMap<String, String>,
}

fn validate_archive_rel_path(name: &str) -> Result<String, ApiError> {
    let trimmed = name.trim();
    if trimmed.is_empty() || trimmed.starts_with('/') || trimmed.contains('\\') {
        return Err(ApiError::forbidden_path(format!(
            "unsafe archive entry path: {name}"
        )));
    }
    let mut clean = PathBuf::new();
    for comp in Path::new(trimmed).components() {
        match comp {
            Component::Normal(p) => clean.push(p),
            Component::CurDir => {}
            Component::ParentDir | Component::RootDir | Component::Prefix(_) => {
                return Err(ApiError::forbidden_path(format!(
                    "ZipSlip attempt rejected: {name}"
                )));
            }
        }
    }
    if clean.as_os_str().is_empty() {
        return Err(ApiError::forbidden_path("empty archive path"));
    }
    Ok(clean.to_string_lossy().to_string())
}

fn collect_files_recursive(
    home: &Path,
    dir: &Path,
    out: &mut Vec<(String, PathBuf)>,
) -> Result<(), ApiError> {
    if !dir.is_dir() {
        return Ok(());
    }
    let canon_home = fs::canonicalize(home).unwrap_or_else(|_| home.to_path_buf());
    for entry in fs::read_dir(dir)
        .map_err(|e| ApiError::storage(format!("read_dir {} failed: {e}", dir.display())))?
        .flatten()
    {
        if out.len() >= MAX_ARCHIVE_ENTRIES {
            break;
        }
        let p = entry.path();
        let Ok(meta) = entry.metadata() else {
            continue;
        };
        if meta.file_type().is_symlink() {
            continue;
        }
        if meta.is_dir() {
            collect_files_recursive(home, &p, out)?;
        } else if meta.is_file() {
            let rel = p
                .strip_prefix(&canon_home)
                .or_else(|_| p.strip_prefix(home))
                .unwrap_or(&p)
                .to_string_lossy()
                .to_string();
            out.push((rel, p));
        }
    }
    Ok(())
}

#[derive(Debug, Deserialize)]
pub struct BackupExportRequest {
    #[serde(default)]
    pub output_path: Option<String>,
    #[serde(default)]
    pub scopes: Vec<String>,
    #[serde(default)]
    pub preferences: Option<Value>,
}

pub fn export_backup_sync(
    home: &Path,
    req: &BackupExportRequest,
) -> Result<Value, ApiError> {
    let scopes: Vec<String> = if req.scopes.is_empty() {
        vec!["database".into(), "configs".into(), "preferences".into()]
    } else {
        req.scopes
            .iter()
            .map(|s| s.trim().to_ascii_lowercase())
            .filter(|s| !s.is_empty())
            .collect()
    };
    let scope_set: HashSet<&str> = scopes.iter().map(String::as_str).collect();
    let mut candidates: Vec<(String, PathBuf)> = Vec::new();

    if scope_set.contains("database") {
        let db = home.join("box.db");
        if db.is_file() {
            candidates.push(("database/box.db".into(), db));
        }
    }
    if scope_set.contains("configs") {
        for core_dir in [
            "mihomo",
            "meow",
            "sing-box",
            "xray",
            "v2fly",
            "hysteria",
            "honk",
        ] {
            let sub = home.join(core_dir);
            if sub.is_dir() {
                let mut found = Vec::new();
                collect_files_recursive(home, &sub, &mut found)?;
                for (rel, abs) in found {
                    candidates.push((format!("files/{rel}"), abs));
                }
            }
        }
    }
    if scope_set.contains("scripts") {
        let scripts = home.join("scripts");
        if scripts.is_dir() {
            let mut found = Vec::new();
            collect_files_recursive(home, &scripts, &mut found)?;
            for (rel, abs) in found {
                candidates.push((format!("files/{rel}"), abs));
            }
        }
    }

    let now = boxctl::clashapi_history::now_ms();
    let rel_out = req
        .output_path
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(String::from)
        .unwrap_or_else(|| format!("run/backups/boxproxy-honk-backup-{now}.zip"));

    let out_path = resolve_sandbox_path(home, &rel_out)?;
    if let Some(parent) = out_path.parent() {
        fs::create_dir_all(parent)
            .map_err(|e| ApiError::storage(format!("create backup dir failed: {e}")))?;
    }

    let tmp_path = out_path.with_extension(format!("zip.tmp.{now}"));
    let mut manifest = BackupManifest {
        format: "boxproxy-honk-backup-v1".into(),
        package: "com.boxproxy.honk".into(),
        created_at_ms: now,
        scopes: scopes.clone(),
        files: BTreeMap::new(),
    };

    {
        let f = File::create(&tmp_path)
            .map_err(|e| ApiError::storage(format!("create backup archive failed: {e}")))?;
        let mut zip = ZipWriter::new(f);
        let opts = SimpleFileOptions::default().compression_method(CompressionMethod::Deflated);
        let mut total_uncompressed = 0u64;

        for (archive_name, abs_path) in &candidates {
            let clean_name = validate_archive_rel_path(archive_name)?;
            let meta = match fs::metadata(abs_path) {
                Ok(m) if m.is_file() => m,
                _ => continue,
            };
            if meta.len() > MAX_SINGLE_ENTRY_BYTES
                || total_uncompressed.saturating_add(meta.len()) > MAX_UNCOMPRESSED_TOTAL
            {
                return Err(ApiError::payload_too_large(
                    "backup content exceeds uncompressed size cap (128 MiB)",
                ));
            }
            let data = fs::read(abs_path)
                .map_err(|e| ApiError::storage(format!("read {} failed: {e}", abs_path.display())))?;
            let digest = sha256_bytes(&data);
            zip.start_file(&clean_name, opts)
                .map_err(|e| ApiError::storage(format!("zip start_file failed: {e}")))?;
            zip.write_all(&data)
                .map_err(|e| ApiError::storage(format!("zip write failed: {e}")))?;
            total_uncompressed = total_uncompressed.saturating_add(data.len() as u64);
            manifest.files.insert(clean_name, digest);
        }

        if scope_set.contains("preferences") {
            if let Some(ref prefs) = req.preferences {
                let bytes = serde_json::to_vec_pretty(prefs)
                    .map_err(|e| ApiError::internal(format!("serialize preferences failed: {e}")))?;
                let digest = sha256_bytes(&bytes);
                zip.start_file("preferences.json", opts)
                    .map_err(|e| ApiError::storage(format!("zip preferences failed: {e}")))?;
                zip.write_all(&bytes)
                    .map_err(|e| ApiError::storage(format!("zip write preferences failed: {e}")))?;
                manifest.files.insert("preferences.json".into(), digest);
            }
        }

        let manifest_bytes = serde_json::to_vec_pretty(&manifest)
            .map_err(|e| ApiError::internal(format!("serialize manifest failed: {e}")))?;
        zip.start_file("manifest.json", opts)
            .map_err(|e| ApiError::storage(format!("zip manifest failed: {e}")))?;
        zip.write_all(&manifest_bytes)
            .map_err(|e| ApiError::storage(format!("zip write manifest failed: {e}")))?;
        zip.finish()
            .map_err(|e| ApiError::storage(format!("finalize zip failed: {e}")))?;
    }

    fs::rename(&tmp_path, &out_path).map_err(|e| {
        let _ = fs::remove_file(&tmp_path);
        ApiError::storage(format!("commit backup archive failed: {e}"))
    })?;

    let (_, size_bytes, archive_sha256) = sha256_file_streaming(&out_path)?;
    Ok(json!({
        "ok": true,
        "archive_path": rel_out,
        "size_bytes": size_bytes,
        "archive_sha256": archive_sha256,
        "entry_count": manifest.files.len(),
        "manifest": manifest,
    }))
}

#[derive(Debug, Deserialize)]
pub struct BackupPathRequest {
    pub archive_path: String,
    #[serde(default)]
    pub scopes: Vec<String>,
}

pub fn inspect_or_restore_sync(
    home: &Path,
    req: &BackupPathRequest,
    apply_restore: bool,
) -> Result<Value, ApiError> {
    let archive_abs = resolve_sandbox_path(home, &req.archive_path)?;
    let f = File::open(&archive_abs)
        .map_err(|_| ApiError::not_found(format!("archive not found: {}", req.archive_path)))?;
    let mut zip = ZipArchive::new(f)
        .map_err(|e| ApiError::parse_error(format!("invalid zip archive: {e}")))?;

    if zip.len() > MAX_ARCHIVE_ENTRIES {
        return Err(ApiError::payload_too_large(format!(
            "archive exceeds max entry count ({MAX_ARCHIVE_ENTRIES})"
        )));
    }

    let manifest: Option<BackupManifest> = match zip.by_name("manifest.json") {
        Ok(mut entry) => {
            if entry.size() > 2 * 1024 * 1024 {
                return Err(ApiError::payload_too_large("manifest.json too large"));
            }
            let mut s = String::new();
            entry
                .read_to_string(&mut s)
                .map_err(|e| ApiError::parse_error(format!("read manifest failed: {e}")))?;
            Some(
                serde_json::from_str(&s)
                    .map_err(|e| ApiError::parse_error(format!("parse manifest failed: {e}")))?,
            )
        }
        Err(_) => None,
    };

    let scope_filter: HashSet<String> = req
        .scopes
        .iter()
        .map(|s| s.trim().to_ascii_lowercase())
        .filter(|s| !s.is_empty())
        .collect();

    let mut total_bytes = 0u64;
    let mut verified_entries = Vec::new();
    let mut restored_files = Vec::new();
    let mut restored_prefs: Option<Value> = None;

    for i in 0..zip.len() {
        let mut entry = zip
            .by_index(i)
            .map_err(|e| ApiError::parse_error(format!("read zip entry {i} failed: {e}")))?;
        if entry.is_dir() {
            continue;
        }
        let clean_name = validate_archive_rel_path(entry.name())?;
        if clean_name == "manifest.json" {
            continue;
        }
        if entry.size() > MAX_SINGLE_ENTRY_BYTES {
            return Err(ApiError::payload_too_large(format!(
                "entry {clean_name} exceeds single-file cap"
            )));
        }
        let mut data = Vec::new();
        entry
            .by_ref()
            .take(MAX_SINGLE_ENTRY_BYTES + 1)
            .read_to_end(&mut data)
            .map_err(|e| ApiError::storage(format!("decompress {clean_name} failed: {e}")))?;
        if data.len() as u64 > MAX_SINGLE_ENTRY_BYTES {
            return Err(ApiError::payload_too_large(format!(
                "decompressed entry {clean_name} exceeds limit"
            )));
        }
        total_bytes = total_bytes.saturating_add(data.len() as u64);
        if total_bytes > MAX_UNCOMPRESSED_TOTAL {
            return Err(ApiError::payload_too_large(
                "total uncompressed backup size exceeds 128 MiB limit",
            ));
        }

        let actual_sha = sha256_bytes(&data);
        if let Some(ref mf) = manifest {
            if let Some(expected) = mf.files.get(&clean_name) {
                if expected != &actual_sha {
                    return Err(ApiError::parse_error(format!(
                        "SHA-256 mismatch for archive entry '{clean_name}'"
                    )));
                }
            }
        }
        verified_entries.push(json!({
            "path": clean_name,
            "size_bytes": data.len(),
            "sha256": actual_sha,
        }));

        if apply_restore {
            if clean_name == "database/box.db" {
                if scope_filter.is_empty() || scope_filter.contains("database") {
                    write_file_atomic_in_sandbox(home, "box.db", &data)?;
                    restored_files.push("box.db".to_string());
                }
            } else if clean_name == "preferences.json" {
                if scope_filter.is_empty() || scope_filter.contains("preferences") {
                    restored_prefs = serde_json::from_slice(&data).ok();
                }
            } else if let Some(rel_under_home) = clean_name.strip_prefix("files/") {
                if scope_filter.is_empty()
                    || scope_filter.contains("configs")
                    || scope_filter.contains("scripts")
                {
                    write_file_atomic_in_sandbox(home, rel_under_home, &data)?;
                    restored_files.push(rel_under_home.to_string());
                }
            }
        }
    }

    Ok(json!({
        "ok": true,
        "archive_path": req.archive_path,
        "verified": true,
        "total_uncompressed_bytes": total_bytes,
        "entry_count": verified_entries.len(),
        "manifest": manifest,
        "entries": verified_entries,
        "restored": apply_restore,
        "restored_files": restored_files,
        "preferences": restored_prefs,
    }))
}

pub async fn post_backup_export(
    State(state): State<Arc<BackendState>>,
    Json(req): Json<BackupExportRequest>,
) -> Result<Json<Value>, ApiError> {
    let home = state.home.clone();
    let res = tokio::task::spawn_blocking(move || export_backup_sync(&home, &req))
        .await
        .map_err(|e| ApiError::internal(format!("backup export task failed: {e}")))??;
    Ok(Json(res))
}

pub async fn post_backup_inspect(
    State(state): State<Arc<BackendState>>,
    Json(req): Json<BackupPathRequest>,
) -> Result<Json<Value>, ApiError> {
    let home = state.home.clone();
    let res = tokio::task::spawn_blocking(move || inspect_or_restore_sync(&home, &req, false))
        .await
        .map_err(|e| ApiError::internal(format!("backup inspect task failed: {e}")))??;
    Ok(Json(res))
}

pub async fn post_backup_restore(
    State(state): State<Arc<BackendState>>,
    Json(req): Json<BackupPathRequest>,
) -> Result<Json<Value>, ApiError> {
    let home = state.home.clone();
    let res = tokio::task::spawn_blocking(move || inspect_or_restore_sync(&home, &req, true))
        .await
        .map_err(|e| ApiError::internal(format!("backup restore task failed: {e}")))??;
    Ok(Json(res))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn backup_export_inspect_and_restore_roundtrip_verifies_sha256() {
        let home = std::env::temp_dir().join(format!(
            "boxproxy-backup-test-{}",
            boxctl::clashapi_history::now_ms()
        ));
        fs::create_dir_all(home.join("mihomo")).unwrap();
        fs::write(home.join("mihomo/config.yaml"), "port: 7890\nmode: rule\n").unwrap();

        let exported = export_backup_sync(
            &home,
            &BackupExportRequest {
                output_path: Some("run/backups/test.zip".into()),
                scopes: vec!["configs".into(), "preferences".into()],
                preferences: Some(json!({ "theme": "miuix" })),
            },
        )
        .unwrap();
        assert_eq!(exported["ok"], true);
        assert_eq!(exported["entry_count"], 2);

        let inspected = inspect_or_restore_sync(
            &home,
            &BackupPathRequest {
                archive_path: "run/backups/test.zip".into(),
                scopes: vec![],
            },
            false,
        )
        .unwrap();
        assert_eq!(inspected["verified"], true);

        // Overwrite config and restore from backup
        fs::write(home.join("mihomo/config.yaml"), "corrupted").unwrap();
        let restored = inspect_or_restore_sync(
            &home,
            &BackupPathRequest {
                archive_path: "run/backups/test.zip".into(),
                scopes: vec!["configs".into(), "preferences".into()],
            },
            true,
        )
        .unwrap();
        assert_eq!(restored["restored"], true);
        assert_eq!(
            fs::read_to_string(home.join("mihomo/config.yaml")).unwrap(),
            "port: 7890\nmode: rule\n"
        );
        assert_eq!(restored["preferences"]["theme"], "miuix");

        let _ = fs::remove_dir_all(&home);
    }

    #[test]
    fn rejects_zipslip_paths() {
        assert!(validate_archive_rel_path("../../etc/passwd").is_err());
        assert!(validate_archive_rel_path("/abs/path").is_err());
        assert!(validate_archive_rel_path("files/mihomo/config.yaml").is_ok());
    }
}
