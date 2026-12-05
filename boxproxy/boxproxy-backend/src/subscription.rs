//! Pure-Rust subscription userinfo parser (`e52.r` parity), bounded remote subscription
//! fetcher, node extractor, and regex/protocol filter engine.

use crate::config_rules::parse_config_document;
use crate::error::ApiError;
use crate::files_logs::{sha256_bytes, write_file_atomic_in_sandbox};
use crate::state::BackendState;
use axum::{extract::State, Json};
use base64::Engine;
use regex::RegexBuilder;
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::sync::Arc;
use std::time::Duration;

const MAX_SUBSCRIPTION_BYTES: usize = 16 * 1024 * 1024;
const MAX_REGEX_BYTES: usize = 1024 * 1024;

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct SubscriptionUserinfo {
    pub valid: bool,
    pub upload_bytes: i64,
    pub download_bytes: i64,
    pub total_bytes: i64,
    pub expire_epoch_sec: i64,
    pub remaining_bytes: i64,
    pub title: Option<String>,
}

/// Exact parity with `e52.r(String) -> Lub7`: splits by `;`, case-insensitive keys
/// (`upload`, `download`, `total`, `expire`), valid iff `total > 0`.
pub fn parse_subscription_userinfo(header: &str, title: Option<String>) -> SubscriptionUserinfo {
    let mut upload = 0i64;
    let mut download = 0i64;
    let mut total = 0i64;
    let mut expire = 0i64;

    if !header.trim().is_empty() {
        for part in header.split(';') {
            let trimmed = part.trim();
            if let Some((k, v)) = trimmed.split_once('=') {
                let key = k.trim().to_ascii_lowercase();
                let val = v.trim().parse::<i64>().unwrap_or(0);
                match key.as_str() {
                    "upload" => upload = val,
                    "download" => download = val,
                    "total" => total = val,
                    "expire" => expire = val,
                    _ => {}
                }
            }
        }
    }

    let used = upload.saturating_add(download);
    let remaining = total.saturating_sub(used).max(0);
    SubscriptionUserinfo {
        valid: total > 0,
        upload_bytes: upload,
        download_bytes: download,
        total_bytes: total,
        expire_epoch_sec: expire,
        remaining_bytes: remaining,
        title,
    }
}

#[derive(Debug, Deserialize)]
pub struct UserinfoRequest {
    pub header: String,
    #[serde(default)]
    pub title: Option<String>,
}

pub async fn post_subscription_userinfo(
    Json(req): Json<UserinfoRequest>,
) -> Json<SubscriptionUserinfo> {
    Json(parse_subscription_userinfo(&req.header, req.title))
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct SubscriptionNodeSummary {
    pub name: String,
    pub protocol: String,
    pub server: String,
    pub port: u16,
}

fn try_decode_base64_uris(raw: &str) -> Option<String> {
    let compact: String = raw.chars().filter(|c| !c.is_whitespace()).collect();
    if compact.len() < 16 {
        return None;
    }
    let decoded = base64::engine::general_purpose::STANDARD
        .decode(&compact)
        .or_else(|_| base64::engine::general_purpose::URL_SAFE_NO_PAD.decode(&compact))
        .or_else(|_| base64::engine::general_purpose::STANDARD_NO_PAD.decode(&compact))
        .ok()?;
    let text = String::from_utf8(decoded).ok()?;
    if text.contains("://") {
        Some(text)
    } else {
        None
    }
}

fn parse_uri_line(line: &str) -> Option<SubscriptionNodeSummary> {
    let trimmed = line.trim();
    let (scheme, rest) = trimmed.split_once("://")?;
    let proto = scheme.to_ascii_lowercase();
    if !matches!(
        proto.as_str(),
        "ss" | "ssr" | "vmess" | "vless" | "trojan" | "hysteria" | "hysteria2" | "hy2" | "tuic" | "socks5" | "http"
    ) {
        return None;
    }
    if proto == "vmess" {
        if let Ok(raw) = base64::engine::general_purpose::STANDARD
            .decode(rest.trim())
            .or_else(|_| base64::engine::general_purpose::STANDARD_NO_PAD.decode(rest.trim()))
        {
            if let Ok(v) = serde_json::from_slice::<Value>(&raw) {
                let name = v.get("ps").and_then(|x| x.as_str()).unwrap_or("vmess").to_string();
                let server = v.get("add").and_then(|x| x.as_str()).unwrap_or("").to_string();
                let port = v
                    .get("port")
                    .and_then(|x| x.as_u64().or_else(|| x.as_str().and_then(|s| s.parse().ok())))
                    .unwrap_or(0) as u16;
                return Some(SubscriptionNodeSummary {
                    name,
                    protocol: "vmess".into(),
                    server,
                    port,
                });
            }
        }
    }
    let (before_frag, frag) = rest.split_once('#').unwrap_or((rest, ""));
    let name = if !frag.is_empty() {
        percent_decode_simple(frag)
    } else {
        format!("{proto}-node")
    };
    let host_part = before_frag
        .split('?')
        .next()
        .unwrap_or(before_frag)
        .rsplit('@')
        .next()
        .unwrap_or("");
    let (server, port) = if let Some((h, p)) = host_part.rsplit_once(':') {
        (
            h.trim_matches(|c| c == '[' || c == ']').to_string(),
            p.parse::<u16>().unwrap_or(0),
        )
    } else {
        (host_part.to_string(), 0)
    };
    Some(SubscriptionNodeSummary {
        name,
        protocol: proto,
        server,
        port,
    })
}

fn percent_decode_simple(s: &str) -> String {
    let bytes = s.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i] == b'%' && i + 2 < bytes.len() {
            if let Ok(hex_str) = std::str::from_utf8(&bytes[i + 1..i + 3]) {
                if let Ok(b) = u8::from_str_radix(hex_str, 16) {
                    out.push(b);
                    i += 3;
                    continue;
                }
            }
        }
        out.push(bytes[i]);
        i += 1;
    }
    String::from_utf8_lossy(&out).to_string()
}

pub fn extract_nodes_from_subscription(content: &str) -> (String, Vec<SubscriptionNodeSummary>) {
    let trimmed = content.trim();
    if trimmed.is_empty() {
        return ("empty".into(), Vec::new());
    }

    // 1. Try Base64 URI bundle or raw URI lines first if it looks like URIs
    if let Some(decoded) = try_decode_base64_uris(trimmed) {
        let nodes: Vec<SubscriptionNodeSummary> = decoded.lines().filter_map(parse_uri_line).collect();
        if !nodes.is_empty() {
            return ("uri-base64".into(), nodes);
        }
    }
    let direct_uris: Vec<SubscriptionNodeSummary> = trimmed.lines().filter_map(parse_uri_line).collect();
    if !direct_uris.is_empty() && !trimmed.contains("proxies:") && !trimmed.contains("\"outbounds\"") {
        return ("uri-list".into(), direct_uris);
    }

    // 2. Try YAML / JSON / JSONC (Mihomo proxies or Sing-box outbounds)
    if let Ok((fmt, val, _)) = parse_config_document(trimmed, Some("auto")) {
        if let Some(proxies) = val.get("proxies").and_then(|v| v.as_array()) {
            let mut nodes = Vec::with_capacity(proxies.len());
            for p in proxies {
                let Some(obj) = p.as_object() else {
                    continue;
                };
                let name = obj
                    .get("name")
                    .and_then(|v| v.as_str())
                    .unwrap_or("")
                    .to_string();
                let protocol = obj
                    .get("type")
                    .and_then(|v| v.as_str())
                    .unwrap_or("unknown")
                    .to_ascii_lowercase();
                let server = obj
                    .get("server")
                    .and_then(|v| v.as_str())
                    .unwrap_or("")
                    .to_string();
                let port = obj.get("port").and_then(|v| v.as_u64()).unwrap_or(0) as u16;
                if !name.is_empty() {
                    nodes.push(SubscriptionNodeSummary {
                        name,
                        protocol,
                        server,
                        port,
                    });
                }
            }
            return (format!("mihomo-{fmt}"), nodes);
        }
        if let Some(outbounds) = val.get("outbounds").and_then(|v| v.as_array()) {
            let mut nodes = Vec::new();
            for ob in outbounds {
                let Some(obj) = ob.as_object() else {
                    continue;
                };
                let protocol = obj
                    .get("type")
                    .and_then(|v| v.as_str())
                    .unwrap_or("")
                    .to_ascii_lowercase();
                if matches!(protocol.as_str(), "direct" | "block" | "dns" | "selector" | "urltest") {
                    continue;
                }
                let name = obj
                    .get("tag")
                    .and_then(|v| v.as_str())
                    .unwrap_or("")
                    .to_string();
                let server = obj
                    .get("server")
                    .and_then(|v| v.as_str())
                    .unwrap_or("")
                    .to_string();
                let port = obj.get("server_port").and_then(|v| v.as_u64()).unwrap_or(0) as u16;
                if !name.is_empty() {
                    nodes.push(SubscriptionNodeSummary {
                        name,
                        protocol,
                        server,
                        port,
                    });
                }
            }
            return (format!("singbox-{fmt}"), nodes);
        }
        return (fmt, Vec::new());
    }

    ("raw".into(), Vec::new())
}

pub fn filter_nodes(
    nodes: Vec<SubscriptionNodeSummary>,
    include_regex: Option<&str>,
    exclude_regex: Option<&str>,
    protocols: &[String],
) -> Result<Vec<SubscriptionNodeSummary>, String> {
    let inc = match include_regex.map(str::trim).filter(|s| !s.is_empty()) {
        Some(pat) => Some(
            RegexBuilder::new(pat)
                .case_insensitive(true)
                .size_limit(MAX_REGEX_BYTES)
                .build()
                .map_err(|e| format!("invalid include_regex: {e}"))?,
        ),
        None => None,
    };
    let exc = match exclude_regex.map(str::trim).filter(|s| !s.is_empty()) {
        Some(pat) => Some(
            RegexBuilder::new(pat)
                .case_insensitive(true)
                .size_limit(MAX_REGEX_BYTES)
                .build()
                .map_err(|e| format!("invalid exclude_regex: {e}"))?,
        ),
        None => None,
    };
    let proto_set: Vec<String> = protocols
        .iter()
        .map(|s| s.trim().to_ascii_lowercase())
        .filter(|s| !s.is_empty())
        .collect();

    Ok(nodes
        .into_iter()
        .filter(|n| {
            if !proto_set.is_empty() && !proto_set.iter().any(|p| p == &n.protocol) {
                return false;
            }
            if let Some(ref re) = inc {
                if !re.is_match(&n.name) {
                    return false;
                }
            }
            if let Some(ref re) = exc {
                if re.is_match(&n.name) {
                    return false;
                }
            }
            true
        })
        .collect())
}

#[derive(Debug, Deserialize)]
pub struct SubscriptionFetchRequest {
    pub url: String,
    #[serde(default)]
    pub user_agent: Option<String>,
    #[serde(default = "default_sub_timeout")]
    pub timeout_ms: u64,
    #[serde(default)]
    pub include_regex: Option<String>,
    #[serde(default)]
    pub exclude_regex: Option<String>,
    #[serde(default)]
    pub protocols: Vec<String>,
    #[serde(default)]
    pub save_relative_path: Option<String>,
}

fn default_sub_timeout() -> u64 {
    20_000
}

pub async fn post_subscription_fetch(
    State(state): State<Arc<BackendState>>,
    Json(req): Json<SubscriptionFetchRequest>,
) -> Result<Json<Value>, ApiError> {
    let url = req.url.trim().to_string();
    if !(url.starts_with("http://") || url.starts_with("https://")) {
        return Err(ApiError::bad_request("subscription URL must use http:// or https://"));
    }
    let ua = req
        .user_agent
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .unwrap_or("ClashMeta")
        .to_string();
    let timeout = Duration::from_millis(req.timeout_ms.clamp(1_000, 30_000));

    let resp = state
        .http_client
        .get(&url)
        .header(reqwest::header::USER_AGENT, ua)
        .timeout(timeout)
        .send()
        .await
        .map_err(|e| {
            if e.is_timeout() {
                ApiError::upstream_timeout(format!("subscription fetch timed out: {e}"))
            } else {
                ApiError::upstream_error(format!("subscription fetch failed: {e}"))
            }
        })?;

    let status = resp.status().as_u16();
    if let Some(cl) = resp.content_length() {
        if cl as usize > MAX_SUBSCRIPTION_BYTES {
            return Err(ApiError::payload_too_large("subscription payload exceeds 16 MiB"));
        }
    }

    let userinfo_hdr = resp
        .headers()
        .get("subscription-userinfo")
        .and_then(|v| v.to_str().ok())
        .unwrap_or("")
        .to_string();
    let title_hdr = resp
        .headers()
        .get("profile-title")
        .and_then(|v| v.to_str().ok())
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty());

    let bytes = resp
        .bytes()
        .await
        .map_err(|e| ApiError::upstream_error(format!("read subscription body failed: {e}")))?;
    if bytes.len() > MAX_SUBSCRIPTION_BYTES {
        return Err(ApiError::payload_too_large("subscription payload exceeds 16 MiB"));
    }
    if !(200..300).contains(&status) {
        return Err(ApiError::upstream_error(format!(
            "subscription server returned HTTP {status}"
        )));
    }

    let content_sha256 = sha256_bytes(&bytes);
    let body_text = String::from_utf8_lossy(&bytes).to_string();
    let home = state.home.clone();
    let save_rel = req.save_relative_path.clone();
    let inc = req.include_regex.clone();
    let exc = req.exclude_regex.clone();
    let protos = req.protocols.clone();

    let processed = tokio::task::spawn_blocking(move || -> Result<Value, ApiError> {
        let userinfo = parse_subscription_userinfo(&userinfo_hdr, title_hdr);
        let (format, all_nodes) = extract_nodes_from_subscription(&body_text);
        let total_nodes = all_nodes.len();
        let filtered = filter_nodes(all_nodes, inc.as_deref(), exc.as_deref(), &protos)
            .map_err(ApiError::bad_request)?;
        let saved_path = if let Some(rel) = save_rel.as_deref().filter(|s| !s.trim().is_empty()) {
            let p = write_file_atomic_in_sandbox(&home, rel, bytes.as_ref())?;
            Some(p.to_string_lossy().to_string())
        } else {
            None
        };
        Ok(json!({
            "ok": true,
            "http_status": status,
            "format": format,
            "size_bytes": bytes.len(),
            "content_sha256": content_sha256,
            "userinfo": userinfo,
            "total_nodes": total_nodes,
            "filtered_nodes": filtered.len(),
            "nodes": filtered,
            "saved_path": saved_path,
        }))
    })
    .await
    .map_err(|e| ApiError::internal(format!("subscription process task failed: {e}")))??;

    Ok(Json(processed))
}

#[derive(Debug, Deserialize)]
pub struct SubscriptionFilterRequest {
    pub content: String,
    #[serde(default)]
    pub include_regex: Option<String>,
    #[serde(default)]
    pub exclude_regex: Option<String>,
    #[serde(default)]
    pub protocols: Vec<String>,
}

pub async fn post_subscription_filter(
    Json(req): Json<SubscriptionFilterRequest>,
) -> Result<Json<Value>, ApiError> {
    if req.content.len() > MAX_SUBSCRIPTION_BYTES {
        return Err(ApiError::payload_too_large("subscription content exceeds 16 MiB"));
    }
    let out = tokio::task::spawn_blocking(move || -> Result<Value, ApiError> {
        let (format, all_nodes) = extract_nodes_from_subscription(&req.content);
        let total_nodes = all_nodes.len();
        let filtered = filter_nodes(
            all_nodes,
            req.include_regex.as_deref(),
            req.exclude_regex.as_deref(),
            &req.protocols,
        )
        .map_err(ApiError::bad_request)?;
        Ok(json!({
            "ok": true,
            "format": format,
            "total_nodes": total_nodes,
            "filtered_nodes": filtered.len(),
            "nodes": filtered,
        }))
    })
    .await
    .map_err(|e| ApiError::internal(format!("subscription filter task failed: {e}")))??;
    Ok(Json(out))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_subscription_userinfo_with_e52_semantics() {
        let info = parse_subscription_userinfo(
            "upload=100; download=400; total=2000; expire=1799999999",
            Some("Demo".into()),
        );
        assert!(info.valid);
        assert_eq!(info.upload_bytes, 100);
        assert_eq!(info.download_bytes, 400);
        assert_eq!(info.total_bytes, 2000);
        assert_eq!(info.remaining_bytes, 1500);
        assert_eq!(info.expire_epoch_sec, 1799999999);

        let invalid = parse_subscription_userinfo("upload=10; download=20", None);
        assert!(!invalid.valid);
    }

    #[test]
    fn extracts_and_filters_mihomo_and_base64_nodes() {
        let yaml = r#"
proxies:
  - { name: "HK-01-IEPL", type: trojan, server: hk1.example.com, port: 443 }
  - { name: "US-02-Relay", type: vless, server: us2.example.com, port: 8443 }
  - { name: "Expire: 2027-01-01", type: ss, server: info.example.com, port: 80 }
"#;
        let (fmt, nodes) = extract_nodes_from_subscription(yaml);
        assert_eq!(fmt, "mihomo-yaml");
        assert_eq!(nodes.len(), 3);
        let kept = filter_nodes(nodes, Some("HK|US"), Some("Expire"), &["trojan".into()]).unwrap();
        assert_eq!(kept.len(), 1);
        assert_eq!(kept[0].name, "HK-01-IEPL");

        let raw_uris = "trojan://pass@jp.example.com:443#JP-Tokyo\nvless://id@sg.example.com:443#SG-01\n";
        let b64 = base64::engine::general_purpose::STANDARD.encode(raw_uris);
        let (fmt2, nodes2) = extract_nodes_from_subscription(&b64);
        assert_eq!(fmt2, "uri-base64");
        assert_eq!(nodes2.len(), 2);
        assert_eq!(nodes2[0].name, "JP-Tokyo");
    }
}
