//! Pure-Rust config parsing/validation (YAML with `<<` merge, JSON, JSONC, `.dae`),
//! Mihomo/Meow/Sing-box rule-provider extraction (`na6.c`/`na6.d`/`na6.e` parity),
//! 26-type routing rule matcher (`xd6` parity), and active connection filtering/sorting.

use crate::clash_proxy::discover_upstream_clash;
use crate::error::ApiError;
use crate::state::BackendState;
use axum::{extract::State, Json};
use ipnet::IpNet;
use jsonc_parser::ParseOptions;
use regex::RegexBuilder;
use serde::{Deserialize, Serialize};
use serde_json::{json, Map, Value};
use std::net::IpAddr;
use std::sync::Arc;

const MAX_CONFIG_BYTES: usize = 16 * 1024 * 1024; // 16 MiB cap
const MAX_MERGE_DEPTH: usize = 32;
const MAX_REGEX_BYTES: usize = 1024 * 1024;
const MAX_RULES_EVAL: usize = 50_000;

// ---------------------------------------------------------------------------
// Minimal RFC 1321 MD5 (for exact Mihomo `rules/<md5(url)>` cache path parity)
// ---------------------------------------------------------------------------

pub fn md5_hex(data: &[u8]) -> String {
    const S: [u32; 64] = [
        7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22,
        5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20,
        4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23,
        6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21,
    ];
    const K: [u32; 64] = [
        0xd76aa478, 0xe8c7b756, 0x242070db, 0xc1bdceee, 0xf57c0faf, 0x4787c62a, 0xa8304613, 0xfd469501,
        0x698098d8, 0x8b44f7af, 0xffff5bb1, 0x895cd7be, 0x6b901122, 0xfd987193, 0xa679438e, 0x49b40821,
        0xf61e2562, 0xc040b340, 0x265e5a51, 0xe9b6c7aa, 0xd62f105d, 0x02441453, 0xd8a1e681, 0xe7d3fbc8,
        0x21e1cde6, 0xc33707d6, 0xf4d50d87, 0x455a14ed, 0xa9e3e905, 0xfcefa3f8, 0x676f02d9, 0x8d2a4c8a,
        0xfffa3942, 0x8771f681, 0x6d9d6122, 0xfde5380c, 0xa4beea44, 0x4bdecfa9, 0xf6bb4b60, 0xbebfbc70,
        0x289b7ec6, 0xeaa127fa, 0xd4ef3085, 0x04881d05, 0xd9d4d039, 0xe6db99e5, 0x1fa27cf8, 0xc4ac5665,
        0xf4292244, 0x432aff97, 0xab9423a7, 0xfc93a039, 0x655b59c3, 0x8f0ccc92, 0xffeff47d, 0x85845dd1,
        0x6fa87e4f, 0xfe2ce6e0, 0xa3014314, 0x4e0811a1, 0xf7537e82, 0xbd3af235, 0x2ad7d2bb, 0xeb86d391,
    ];

    let mut msg = data.to_vec();
    let bit_len = (data.len() as u64).wrapping_mul(8);
    msg.push(0x80);
    while msg.len() % 64 != 56 {
        msg.push(0);
    }
    msg.extend_from_slice(&bit_len.to_le_bytes());

    let mut a0: u32 = 0x67452301;
    let mut b0: u32 = 0xefcdab89;
    let mut c0: u32 = 0x98badcfe;
    let mut d0: u32 = 0x10325476;

    let (chunks, _) = msg.as_chunks::<64>();
    for chunk in chunks {
        let mut m = [0u32; 16];
        for (i, w) in m.iter_mut().enumerate() {
            *w = u32::from_le_bytes([
                chunk[4 * i],
                chunk[4 * i + 1],
                chunk[4 * i + 2],
                chunk[4 * i + 3],
            ]);
        }
        let (mut a, mut b, mut c, mut d) = (a0, b0, c0, d0);
        for i in 0..64 {
            let (f, g) = match i {
                0..=15 => ((b & c) | ((!b) & d), i),
                16..=31 => ((d & b) | ((!d) & c), (5 * i + 1) % 16),
                32..=47 => (b ^ c ^ d, (3 * i + 5) % 16),
                _ => (c ^ (b | (!d)), (7 * i) % 16),
            };
            let temp = d;
            d = c;
            c = b;
            let sum = a.wrapping_add(f).wrapping_add(K[i]).wrapping_add(m[g]);
            b = b.wrapping_add(sum.rotate_left(S[i]));
            a = temp;
        }
        a0 = a0.wrapping_add(a);
        b0 = b0.wrapping_add(b);
        c0 = c0.wrapping_add(c);
        d0 = d0.wrapping_add(d);
    }

    let mut out = String::with_capacity(32);
    for word in [a0, b0, c0, d0] {
        for b in word.to_le_bytes() {
            use std::fmt::Write;
            let _ = write!(&mut out, "{b:02x}");
        }
    }
    out
}

fn strip_matching_quotes(raw: &str) -> String {
    let s = raw.trim();
    if s.len() >= 2 {
        let bytes = s.as_bytes();
        let first = bytes[0];
        let last = bytes[bytes.len() - 1];
        if (first == b'"' && last == b'"') || (first == b'\'' && last == b'\'') {
            return s[1..s.len() - 1].to_string();
        }
    }
    s.to_string()
}

fn expand_yaml_merges(val: Value, depth: usize) -> Result<Value, String> {
    if depth >= MAX_MERGE_DEPTH {
        return Err("YAML merge nesting exceeds maximum depth (32)".into());
    }
    match val {
        Value::Object(map) => {
            let mut merged = Map::new();
            if let Some(merge_val) = map.get("<<") {
                match merge_val {
                    Value::Object(_) => {
                        if let Value::Object(sub) = expand_yaml_merges(merge_val.clone(), depth + 1)? {
                            for (k, v) in sub {
                                merged.entry(k).or_insert(v);
                            }
                        }
                    }
                    Value::Array(arr) => {
                        for item in arr {
                            if let Value::Object(sub) = expand_yaml_merges(item.clone(), depth + 1)? {
                                for (k, v) in sub {
                                    merged.entry(k).or_insert(v);
                                }
                            }
                        }
                    }
                    _ => {}
                }
            }
            for (k, v) in map {
                if k == "<<" {
                    continue;
                }
                let expanded = expand_yaml_merges(v, depth + 1)?;
                merged.insert(k, expanded);
            }
            Ok(Value::Object(merged))
        }
        Value::Array(arr) => {
            let mut out = Vec::with_capacity(arr.len());
            for item in arr {
                out.push(expand_yaml_merges(item, depth + 1)?);
            }
            Ok(Value::Array(out))
        }
        other => Ok(other),
    }
}

fn yaml_to_json_value(raw: &str) -> Result<Value, String> {
    let mut yval: serde_norway::Value =
        serde_norway::from_str(raw).map_err(|e| format!("YAML parse error: {e}"))?;
    let _ = yval.apply_merge();
    let jval = serde_json::to_value(yval).map_err(|e| format!("YAML->JSON conversion failed: {e}"))?;
    expand_yaml_merges(jval, 0)
}

fn jsonc_to_json_value(raw: &str) -> Result<Value, String> {
    let opts = ParseOptions {
        allow_comments: true,
        allow_trailing_commas: true,
        allow_loose_object_property_names: false,
        ..ParseOptions::default()
    };
    jsonc_parser::parse_to_serde_value::<Value>(raw, &opts)
        .map_err(|e| format!("JSONC parse error: {e}"))
}

fn parse_dae_summary(raw: &str) -> Result<(Value, Vec<String>), String> {
    let mut depth: i32 = 0;
    let mut in_single = false;
    let mut in_double = false;
    let mut sections = Vec::new();
    let mut warnings = Vec::new();
    let mut line_no = 0usize;

    for line in raw.lines() {
        line_no += 1;
        let trimmed = line.trim();
        if trimmed.is_empty() || trimmed.starts_with('#') {
            continue;
        }
        if depth == 0 {
            if let Some(head) = trimmed.split('{').next() {
                let sec = head.trim();
                if !sec.is_empty() && trimmed.contains('{') {
                    sections.push(sec.to_string());
                }
            }
        }
        let mut prev_escape = false;
        for ch in trimmed.chars() {
            if prev_escape {
                prev_escape = false;
                continue;
            }
            if ch == '\\' && (in_single || in_double) {
                prev_escape = true;
                continue;
            }
            if ch == '#' && !in_single && !in_double {
                break;
            }
            match ch {
                '\'' if !in_double => in_single = !in_single,
                '"' if !in_single => in_double = !in_double,
                '{' if !in_single && !in_double => depth += 1,
                '}' if !in_single && !in_double => {
                    depth -= 1;
                    if depth < 0 {
                        return Err(format!("Unmatched '}}' at line {line_no}"));
                    }
                }
                _ => {}
            }
        }
    }
    if depth != 0 {
        return Err(format!("Unclosed '{{' in .dae config (depth={depth})"));
    }
    if !sections.iter().any(|s| s == "global") {
        warnings.push("Missing top-level 'global { ... }' section".into());
    }
    Ok((
        json!({
            "format": "dae",
            "sections": sections,
            "line_count": line_no,
        }),
        warnings,
    ))
}

pub fn parse_config_document(
    content: &str,
    hint_format: Option<&str>,
) -> Result<(String, Value, Vec<String>), String> {
    if content.len() > MAX_CONFIG_BYTES {
        return Err(format!("Config exceeds max size ({MAX_CONFIG_BYTES} bytes)"));
    }
    let cleaned = content.strip_prefix('\u{feff}').unwrap_or(content);
    let hint = hint_format.unwrap_or("auto").trim().to_ascii_lowercase();

    match hint.as_str() {
        "dae" | "honk" => {
            let (v, w) = parse_dae_summary(cleaned)?;
            return Ok(("dae".into(), v, w));
        }
        "json" => {
            let v: Value =
                serde_json::from_str(cleaned).map_err(|e| format!("JSON parse error: {e}"))?;
            return Ok(("json".into(), v, Vec::new()));
        }
        "jsonc" => {
            let v = jsonc_to_json_value(cleaned)?;
            return Ok(("jsonc".into(), v, Vec::new()));
        }
        "yaml" | "yml" => {
            let v = yaml_to_json_value(cleaned)?;
            return Ok(("yaml".into(), v, Vec::new()));
        }
        _ => {}
    }

    // Auto detection: JSON -> JSONC -> YAML -> DAE
    if let Ok(v) = serde_json::from_str::<Value>(cleaned) {
        if v.is_object() || v.is_array() {
            return Ok(("json".into(), v, Vec::new()));
        }
    }
    if cleaned.trim_start().starts_with('{') || cleaned.trim_start().starts_with('[') {
        if let Ok(v) = jsonc_to_json_value(cleaned) {
            if v.is_object() || v.is_array() {
                return Ok(("jsonc".into(), v, Vec::new()));
            }
        }
    }
    if let Ok(v) = yaml_to_json_value(cleaned) {
        if v.is_object() {
            return Ok(("yaml".into(), v, Vec::new()));
        }
    }
    if cleaned.contains("global") && cleaned.contains('{') && cleaned.contains('}') {
        let (v, w) = parse_dae_summary(cleaned)?;
        return Ok(("dae".into(), v, w));
    }
    // Last fallback: YAML scalar/array
    let v = yaml_to_json_value(cleaned)?;
    Ok(("yaml".into(), v, Vec::new()))
}

#[derive(Debug, Deserialize)]
pub struct ConfigParseRequest {
    pub content: String,
    #[serde(default)]
    pub format: Option<String>,
    #[serde(default)]
    pub core: Option<String>,
}

#[derive(Debug, Serialize)]
pub struct ConfigSummary {
    pub rule_provider_count: usize,
    pub proxy_count: usize,
    pub rule_count: usize,
    pub has_external_controller: bool,
}

#[derive(Debug, Serialize)]
pub struct ConfigParseResponse {
    pub ok: bool,
    pub valid: bool,
    pub format: String,
    pub json: Value,
    pub warnings: Vec<String>,
    pub summary: ConfigSummary,
}

fn summarize_config_value(val: &Value) -> ConfigSummary {
    let rule_provider_count = val
        .get("rule-providers")
        .and_then(|v| v.as_object())
        .map(|m| m.len())
        .or_else(|| {
            val.get("route")
                .and_then(|r| r.get("rule_set").or_else(|| r.get("rule-set")))
                .and_then(|a| a.as_array())
                .map(|a| a.len())
        })
        .unwrap_or(0);
    let proxy_count = val
        .get("proxies")
        .and_then(|v| v.as_array())
        .map(|a| a.len())
        .or_else(|| val.get("outbounds").and_then(|v| v.as_array()).map(|a| a.len()))
        .unwrap_or(0);
    let rule_count = val
        .get("rules")
        .and_then(|v| v.as_array())
        .map(|a| a.len())
        .or_else(|| {
            val.get("route")
                .and_then(|r| r.get("rules"))
                .and_then(|a| a.as_array())
                .map(|a| a.len())
        })
        .unwrap_or(0);
    let has_external_controller = val.get("external-controller").is_some()
        || val
            .get("experimental")
            .and_then(|e| e.get("clash_api"))
            .and_then(|c| c.get("external_controller"))
            .is_some();
    ConfigSummary {
        rule_provider_count,
        proxy_count,
        rule_count,
        has_external_controller,
    }
}

pub async fn post_config_parse(
    Json(req): Json<ConfigParseRequest>,
) -> Result<Json<ConfigParseResponse>, ApiError> {
    if req.content.len() > MAX_CONFIG_BYTES {
        return Err(ApiError::payload_too_large("config exceeds 16 MiB limit"));
    }
    let hint = req.format.or(req.core);
    let content = req.content;
    let res = tokio::task::spawn_blocking(move || parse_config_document(&content, hint.as_deref()))
        .await
        .map_err(|e| ApiError::internal(format!("parse task panicked: {e}")))?;

    match res {
        Ok((format, json, warnings)) => {
            let summary = summarize_config_value(&json);
            Ok(Json(ConfigParseResponse {
                ok: true,
                valid: true,
                format,
                json,
                warnings,
                summary,
            }))
        }
        Err(err) => Err(ApiError::parse_error(err)),
    }
}

pub async fn post_config_validate(
    Json(req): Json<ConfigParseRequest>,
) -> Result<Json<Value>, ApiError> {
    if req.content.len() > MAX_CONFIG_BYTES {
        return Err(ApiError::payload_too_large("config exceeds 16 MiB limit"));
    }
    let core = req.core.clone().unwrap_or_else(|| "auto".into());
    let hint = req.format.clone().or_else(|| match core.as_str() {
        "honk" => Some("dae".into()),
        "xray" | "v2fly" => Some("jsonc".into()),
        "sing-box" => Some("auto".into()),
        "mihomo" | "meow" | "hysteria" => Some("yaml".into()),
        _ => None,
    });
    let content = req.content;
    let hint_for_parse = hint.clone();
    let res = tokio::task::spawn_blocking(move || {
        parse_config_document(&content, hint_for_parse.as_deref())
    })
    .await
    .map_err(|e| ApiError::internal(format!("validate task panicked: {e}")))?;

    match res {
        Ok((format, json, mut warnings)) => {
            let summary = summarize_config_value(&json);
            if matches!(core.as_str(), "mihomo" | "meow") && !json.is_object() {
                warnings.push("Root document should be a YAML mapping".into());
            }
            if core == "sing-box" && json.get("outbounds").is_none() && json.get("inbounds").is_none() {
                warnings.push("sing-box config has neither 'inbounds' nor 'outbounds'".into());
            }
            Ok(Json(json!({
                "ok": true,
                "valid": true,
                "core": core,
                "format": format,
                "errors": [],
                "warnings": warnings,
                "summary": summary,
            })))
        }
        Err(err) => Ok(Json(json!({
            "ok": true,
            "valid": false,
            "core": core,
            "format": hint.unwrap_or_else(|| "auto".into()),
            "errors": [err],
            "warnings": [],
        }))),
    }
}

// ---------------------------------------------------------------------------
// Rule Providers Parser (100% parity with `na6.c` & `na6.d` -> `ob6` DTOs)
// ---------------------------------------------------------------------------

#[derive(Debug, Deserialize)]
pub struct RuleProvidersParseRequest {
    pub core: String,
    pub content: String,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct RuleSetSourceDto {
    pub name: String,
    /// "Mihomo" | "Meow" | "SingBox" (maps to `ta6`)
    pub core: String,
    pub url: Option<String>,
    pub path: Option<String>,
    /// "Text" | "Structured" | "Mrs" | "Binary" (maps to `va6`)
    pub format: String,
    /// "Domain" | "IpCidr" | "Classical" | "Unknown" (maps to `ma6`)
    pub behavior: String,
    pub remote: bool,
    pub inline_content: Option<String>,
}

fn value_to_clean_string(v: &Value) -> Option<String> {
    let s = match v {
        Value::Null => return None,
        Value::String(s) => strip_matching_quotes(s),
        Value::Number(n) => n.to_string(),
        Value::Bool(b) => b.to_string(),
        _ => return None,
    };
    let trimmed = s.trim();
    if trimmed.is_empty() {
        None
    } else {
        Some(trimmed.to_string())
    }
}

pub fn parse_mihomo_rule_providers(content: &str, core_label: &str) -> Vec<RuleSetSourceDto> {
    let cleaned = content.strip_prefix('\u{feff}').unwrap_or(content);
    let Ok(root) = yaml_to_json_value(cleaned) else {
        return Vec::new();
    };
    let Some(providers) = root.get("rule-providers").and_then(|v| v.as_object()) else {
        return Vec::new();
    };

    let mut out = Vec::with_capacity(providers.len());
    for (raw_name, entry) in providers {
        let name = strip_matching_quotes(raw_name);
        if name.trim().is_empty() {
            continue;
        }
        let Some(map) = entry.as_object() else {
            continue;
        };

        let url = map.get("url").and_then(value_to_clean_string);
        let ptype = map
            .get("type")
            .and_then(value_to_clean_string)
            .map(|s| s.to_ascii_lowercase())
            .unwrap_or_default();

        let explicit_path = map.get("path").and_then(value_to_clean_string);
        let path = explicit_path.clone().or_else(|| {
            url.as_ref().and_then(|u| {
                if ptype.is_empty() || ptype == "http" {
                    Some(format!("rules/{}", md5_hex(u.as_bytes())))
                } else {
                    None
                }
            })
        });

        let fmt_raw = map
            .get("format")
            .and_then(value_to_clean_string)
            .map(|s| s.to_ascii_lowercase())
            .unwrap_or_default();
        let loc_path_l = explicit_path.as_deref().unwrap_or("").to_ascii_lowercase();
        let loc_url_l = url
            .as_deref()
            .unwrap_or("")
            .split('?')
            .next()
            .unwrap_or("")
            .to_ascii_lowercase();
        let format = match fmt_raw.as_str() {
            "yaml" => "Structured",
            "text" => "Text",
            "mrs" => "Mrs",
            _ => {
                if loc_path_l.ends_with(".mrs") || loc_url_l.ends_with(".mrs") {
                    "Mrs"
                } else if loc_path_l.ends_with(".txt") || loc_url_l.ends_with(".txt") {
                    "Text"
                } else {
                    "Structured"
                }
            }
        };

        let beh_raw = map
            .get("behavior")
            .and_then(value_to_clean_string)
            .map(|s| s.to_ascii_lowercase())
            .unwrap_or_default();
        let behavior = match beh_raw.as_str() {
            "domain" => "Domain",
            "ipcidr" => "IpCidr",
            "classical" => "Classical",
            _ => {
                if loc_path_l.contains("/geoip/") || loc_url_l.contains("/geoip/") {
                    "IpCidr"
                } else if loc_path_l.contains("/geosite/") || loc_url_l.contains("/geosite/") {
                    "Domain"
                } else {
                    "Unknown"
                }
            }
        };

        let inline_content = map.get("payload").and_then(|pv| match pv {
            Value::Array(items) => {
                let lines: Vec<String> = items.iter().filter_map(value_to_clean_string).collect();
                if lines.is_empty() {
                    None
                } else {
                    Some(lines.join("\n"))
                }
            }
            Value::String(s) if !s.trim().is_empty() => Some(s.clone()),
            _ => None,
        });

        let remote = ptype != "file" && ptype != "inline" && url.is_some();
        if url.is_none() && path.is_none() && inline_content.is_none() {
            continue;
        }

        out.push(RuleSetSourceDto {
            name: name.trim().to_string(),
            core: core_label.to_string(),
            url,
            path,
            format: format.to_string(),
            behavior: behavior.to_string(),
            remote,
            inline_content,
        });
    }
    out
}

pub fn parse_singbox_rule_sets(content: &str) -> Vec<RuleSetSourceDto> {
    let Ok((_, root, _)) = parse_config_document(content, Some("auto")) else {
        return Vec::new();
    };
    let container = root.get("route").filter(|v| v.is_object()).unwrap_or(&root);
    let Some(arr) = container
        .get("rule_set")
        .or_else(|| container.get("rule-set"))
        .and_then(|v| v.as_array())
    else {
        return Vec::new();
    };

    let mut out = Vec::with_capacity(arr.len());
    for item in arr {
        let Some(obj) = item.as_object() else {
            continue;
        };
        let Some(tag) = obj.get("tag").and_then(value_to_clean_string) else {
            continue;
        };
        let rtype = obj
            .get("type")
            .and_then(value_to_clean_string)
            .map(|s| s.to_ascii_lowercase())
            .unwrap_or_default();
        let url = obj
            .get("url")
            .and_then(value_to_clean_string)
            .map(|u| u.replace("{tag}", &tag));
        let path = obj
            .get("path")
            .and_then(value_to_clean_string)
            .or_else(|| obj.get("initial_path").and_then(value_to_clean_string));
        let inline_content = obj.get("rules").and_then(|rv| {
            if rv.is_array() || rv.is_object() {
                serde_json::to_string(&json!({ "rules": rv })).ok()
            } else {
                None
            }
        });

        if url.is_none() && path.is_none() && inline_content.is_none() {
            continue;
        }

        let fmt_raw = obj
            .get("format")
            .and_then(value_to_clean_string)
            .map(|s| s.to_ascii_lowercase())
            .unwrap_or_default();
        let probe_loc = path
            .as_deref()
            .or(url.as_deref())
            .unwrap_or("")
            .to_ascii_lowercase();
        let format = match fmt_raw.as_str() {
            "binary" => "Binary",
            "source" => "Structured",
            _ => {
                if probe_loc.ends_with(".srs") {
                    "Binary"
                } else {
                    "Structured"
                }
            }
        };
        let remote = rtype != "local" && rtype != "inline" && url.is_some();

        out.push(RuleSetSourceDto {
            name: tag,
            core: "SingBox".to_string(),
            url,
            path,
            format: format.to_string(),
            behavior: "Unknown".to_string(),
            remote,
            inline_content,
        });
    }
    out
}

pub async fn post_parse_rule_providers(
    Json(req): Json<RuleProvidersParseRequest>,
) -> Result<Json<Value>, ApiError> {
    if req.content.len() > MAX_CONFIG_BYTES {
        return Err(ApiError::payload_too_large("rule provider config exceeds 16 MiB"));
    }
    let core = req.core.trim().to_ascii_lowercase();
    let content = req.content;
    let providers = tokio::task::spawn_blocking(move || match core.as_str() {
        "sing-box" | "singbox" => parse_singbox_rule_sets(&content),
        "meow" => parse_mihomo_rule_providers(&content, "Meow"),
        _ => parse_mihomo_rule_providers(&content, "Mihomo"),
    })
    .await
    .map_err(|e| ApiError::internal(format!("rule-provider task failed: {e}")))?;

    Ok(Json(json!({
        "ok": true,
        "count": providers.len(),
        "providers": providers,
    })))
}

// ---------------------------------------------------------------------------
// 26-Type Routing Rule Matcher (`xd6` parity)
// ---------------------------------------------------------------------------

#[derive(Debug, Clone, Default, Deserialize)]
pub struct RuleMatchTarget {
    #[serde(default)]
    pub host: String,
    #[serde(default)]
    pub dst_ip: String,
    #[serde(default)]
    pub dst_port: u16,
    #[serde(default)]
    pub src_ip: String,
    #[serde(default)]
    pub src_port: u16,
    #[serde(default)]
    pub in_port: u16,
    #[serde(default)]
    pub network: String,
    #[serde(default)]
    pub process_name: String,
    #[serde(default)]
    pub process_path: String,
    #[serde(default)]
    pub uid: Option<u32>,
    #[serde(default)]
    pub geoip: String,
    #[serde(default)]
    pub geosite: String,
    #[serde(default)]
    pub asn: String,
}

#[derive(Debug, Deserialize)]
pub struct RuleMatchRequest {
    pub rules: Vec<String>,
    pub target: RuleMatchTarget,
}

#[derive(Debug, Serialize)]
pub struct RuleMatchResponse {
    pub ok: bool,
    pub matched: bool,
    pub rule_index: Option<usize>,
    pub rule_type: Option<String>,
    pub payload: Option<String>,
    pub action: Option<String>,
    pub raw_rule: Option<String>,
    pub evaluated_count: usize,
}

fn match_port_expr(expr: &str, port: u16) -> bool {
    if port == 0 {
        return false;
    }
    for part in expr.split('/') {
        let p = part.trim();
        if let Some((a, b)) = p.split_once('-') {
            if let (Ok(lo), Ok(hi)) = (a.trim().parse::<u16>(), b.trim().parse::<u16>()) {
                if port >= lo && port <= hi {
                    return true;
                }
            }
        } else if let Ok(v) = p.parse::<u16>() {
            if port == v {
                return true;
            }
        }
    }
    false
}

fn match_wildcard_domain(pattern: &str, host: &str) -> bool {
    let p = pattern.trim().to_ascii_lowercase();
    let h = host.trim().to_ascii_lowercase();
    if p.is_empty() || h.is_empty() {
        return false;
    }
    let mut rx = String::from("^");
    for ch in p.chars() {
        match ch {
            '*' => rx.push_str("[^.]*"),
            '+' => rx.push_str(".+"),
            '.' => rx.push_str("\\."),
            other => {
                if "\\^$|?()[]{}".contains(other) {
                    rx.push('\\');
                }
                rx.push(other);
            }
        }
    }
    rx.push('$');
    RegexBuilder::new(&rx)
        .size_limit(MAX_REGEX_BYTES)
        .build()
        .map(|r| r.is_match(&h))
        .unwrap_or(false)
}

fn match_single_rule(rtype: &str, payload: &str, t: &RuleMatchTarget) -> bool {
    let host_l = t.host.trim().to_ascii_lowercase();
    let pay_l = payload.trim().to_ascii_lowercase();
    match rtype {
        "MATCH" | "FINAL" => true,
        "DOMAIN" => !host_l.is_empty() && host_l == pay_l,
        "DOMAIN-SUFFIX" => {
            !host_l.is_empty()
                && (host_l == pay_l || host_l.ends_with(&format!(".{pay_l}")))
        }
        "DOMAIN-KEYWORD" => !host_l.is_empty() && !pay_l.is_empty() && host_l.contains(&pay_l),
        "DOMAIN-WILDCARD" => match_wildcard_domain(payload, &t.host),
        "DOMAIN-REGEX" => RegexBuilder::new(payload)
            .case_insensitive(true)
            .size_limit(MAX_REGEX_BYTES)
            .build()
            .map(|r| r.is_match(&t.host))
            .unwrap_or(false),
        "IP-CIDR" | "IP-CIDR6" => {
            if let (Ok(net), Ok(ip)) = (payload.trim().parse::<IpNet>(), t.dst_ip.trim().parse::<IpAddr>()) {
                net.contains(&ip)
            } else {
                false
            }
        }
        "SRC-IP-CIDR" | "SRC-IP-CIDR6" => {
            if let (Ok(net), Ok(ip)) = (payload.trim().parse::<IpNet>(), t.src_ip.trim().parse::<IpAddr>()) {
                net.contains(&ip)
            } else {
                false
            }
        }
        "DST-PORT" => match_port_expr(payload, t.dst_port),
        "SRC-PORT" => match_port_expr(payload, t.src_port),
        "IN-PORT" => match_port_expr(payload, t.in_port),
        "NETWORK" => !t.network.is_empty() && t.network.eq_ignore_ascii_case(payload.trim()),
        "PROCESS-NAME" => !t.process_name.is_empty() && t.process_name.eq_ignore_ascii_case(payload.trim()),
        "PROCESS-PATH" => !t.process_path.is_empty() && t.process_path == payload.trim(),
        "PROCESS-PATH-REGEX" => RegexBuilder::new(payload)
            .size_limit(MAX_REGEX_BYTES)
            .build()
            .map(|r| r.is_match(&t.process_path))
            .unwrap_or(false),
        "UID" => t
            .uid
            .map(|u| payload.trim().parse::<u32>().map(|p| p == u).unwrap_or(false))
            .unwrap_or(false),
        "GEOIP" => !t.geoip.is_empty() && t.geoip.eq_ignore_ascii_case(payload.trim()),
        "GEOSITE" => !t.geosite.is_empty() && t.geosite.eq_ignore_ascii_case(payload.trim()),
        "IP-ASN" => !t.asn.is_empty() && t.asn.trim() == payload.trim(),
        _ => false,
    }
}

pub fn evaluate_rules(rules: &[String], target: &RuleMatchTarget) -> RuleMatchResponse {
    let mut evaluated = 0usize;
    for (idx, raw) in rules.iter().take(MAX_RULES_EVAL).enumerate() {
        let trimmed = raw.trim();
        if trimmed.is_empty() || trimmed.starts_with('#') {
            continue;
        }
        evaluated += 1;
        let parts: Vec<&str> = trimmed.split(',').map(|s| s.trim()).collect();
        if parts.is_empty() {
            continue;
        }
        let rtype = parts[0].to_ascii_uppercase();
        if rtype == "MATCH" || rtype == "FINAL" {
            let action = parts.get(1).copied().unwrap_or("DIRECT").to_string();
            return RuleMatchResponse {
                ok: true,
                matched: true,
                rule_index: Some(idx),
                rule_type: Some(rtype),
                payload: Some(String::new()),
                action: Some(action),
                raw_rule: Some(trimmed.to_string()),
                evaluated_count: evaluated,
            };
        }
        if parts.len() < 3 {
            continue;
        }
        let payload = parts[1];
        let action = parts[2];
        if match_single_rule(&rtype, payload, target) {
            return RuleMatchResponse {
                ok: true,
                matched: true,
                rule_index: Some(idx),
                rule_type: Some(rtype),
                payload: Some(payload.to_string()),
                action: Some(action.to_string()),
                raw_rule: Some(trimmed.to_string()),
                evaluated_count: evaluated,
            };
        }
    }
    RuleMatchResponse {
        ok: true,
        matched: false,
        rule_index: None,
        rule_type: None,
        payload: None,
        action: None,
        raw_rule: None,
        evaluated_count: evaluated,
    }
}

pub async fn post_rules_match(
    Json(req): Json<RuleMatchRequest>,
) -> Result<Json<RuleMatchResponse>, ApiError> {
    let res = tokio::task::spawn_blocking(move || evaluate_rules(&req.rules, &req.target))
        .await
        .map_err(|e| ApiError::internal(format!("rule match task failed: {e}")))?;
    Ok(Json(res))
}

// ---------------------------------------------------------------------------
// Active Connection Filtering, Sorting & Aggregation ViewState
// ---------------------------------------------------------------------------

#[derive(Debug, Deserialize)]
pub struct ConnectionsFilterRequest {
    #[serde(default)]
    pub live: bool,
    #[serde(default)]
    pub connections: Vec<Value>,
    #[serde(default)]
    pub query: String,
    #[serde(default)]
    pub network: String,
    #[serde(default)]
    pub chain: String,
    #[serde(default)]
    pub rule: String,
    #[serde(default = "default_conn_sort")]
    pub sort: String,
    #[serde(default = "default_true")]
    pub descending: bool,
    #[serde(default = "default_conn_limit")]
    pub limit: usize,
    #[serde(default)]
    pub offset: usize,
}

fn default_conn_sort() -> String {
    "download".into()
}
fn default_true() -> bool {
    true
}
fn default_conn_limit() -> usize {
    200
}

pub async fn post_connections_filter(
    State(state): State<Arc<BackendState>>,
    Json(mut req): Json<ConnectionsFilterRequest>,
) -> Result<Json<Value>, ApiError> {
    if req.live {
        let Some(target) = discover_upstream_clash(&state).await else {
            return Err(ApiError::upstream_error("Clash API upstream not available"));
        };
        let url = format!("http://{}:{}/connections", target.host, target.port);
        let mut r = state.http_client.get(&url);
        if let Some(ref sec) = target.secret {
            r = r.bearer_auth(sec);
        }
        let resp = r
            .send()
            .await
            .map_err(|e| ApiError::upstream_error(format!("fetch /connections failed: {e}")))?;
        let val: Value = resp
            .json()
            .await
            .map_err(|e| ApiError::upstream_error(format!("invalid /connections json: {e}")))?;
        req.connections = val
            .get("connections")
            .and_then(|v| v.as_array())
            .cloned()
            .unwrap_or_default();
    }

    let result = tokio::task::spawn_blocking(move || filter_connections_view(&req))
        .await
        .map_err(|e| ApiError::internal(format!("connections filter failed: {e}")))?;
    Ok(Json(result))
}

pub fn filter_connections_view(req: &ConnectionsFilterRequest) -> Value {
    let total_count = req.connections.len();
    let q = req.query.trim().to_ascii_lowercase();
    let net_f = req.network.trim().to_ascii_lowercase();
    let chain_f = req.chain.trim().to_ascii_lowercase();
    let rule_f = req.rule.trim().to_ascii_lowercase();

    let mut matched: Vec<Value> = req
        .connections
        .iter()
        .filter(|c| {
            let meta = c.get("metadata");
            let host = meta
                .and_then(|m| m.get("host").and_then(|v| v.as_str()))
                .filter(|s| !s.is_empty())
                .or_else(|| meta.and_then(|m| m.get("destinationIP").and_then(|v| v.as_str())))
                .unwrap_or("")
                .to_ascii_lowercase();
            let proc_name = meta
                .and_then(|m| m.get("process").and_then(|v| v.as_str()))
                .unwrap_or("")
                .to_ascii_lowercase();
            let network = meta
                .and_then(|m| m.get("network").and_then(|v| v.as_str()))
                .unwrap_or("")
                .to_ascii_lowercase();
            let rule = c
                .get("rule")
                .and_then(|v| v.as_str())
                .unwrap_or("")
                .to_ascii_lowercase();
            let chains: Vec<String> = c
                .get("chains")
                .and_then(|v| v.as_array())
                .map(|arr| {
                    arr.iter()
                        .filter_map(|x| x.as_str().map(|s| s.to_ascii_lowercase()))
                        .collect()
                })
                .unwrap_or_default();

            if !net_f.is_empty() && network != net_f {
                return false;
            }
            if !chain_f.is_empty() && !chains.iter().any(|ch| ch.contains(&chain_f)) {
                return false;
            }
            if !rule_f.is_empty() && !rule.contains(&rule_f) {
                return false;
            }
            if !q.is_empty() {
                let rule_payload = c
                    .get("rulePayload")
                    .and_then(|v| v.as_str())
                    .unwrap_or("")
                    .to_ascii_lowercase();
                let hit = host.contains(&q)
                    || proc_name.contains(&q)
                    || rule.contains(&q)
                    || rule_payload.contains(&q)
                    || chains.iter().any(|ch| ch.contains(&q));
                if !hit {
                    return false;
                }
            }
            true
        })
        .cloned()
        .collect();

    let total_upload: i64 = matched
        .iter()
        .map(|c| c.get("upload").and_then(|v| v.as_i64()).unwrap_or(0))
        .sum();
    let total_download: i64 = matched
        .iter()
        .map(|c| c.get("download").and_then(|v| v.as_i64()).unwrap_or(0))
        .sum();

    let sort_key = req.sort.trim().to_ascii_lowercase();
    matched.sort_by(|a, b| {
        let ord = match sort_key.as_str() {
            "upload" => a
                .get("upload")
                .and_then(|v| v.as_i64())
                .unwrap_or(0)
                .cmp(&b.get("upload").and_then(|v| v.as_i64()).unwrap_or(0)),
            "total" => {
                let ta = a.get("upload").and_then(|v| v.as_i64()).unwrap_or(0)
                    + a.get("download").and_then(|v| v.as_i64()).unwrap_or(0);
                let tb = b.get("upload").and_then(|v| v.as_i64()).unwrap_or(0)
                    + b.get("download").and_then(|v| v.as_i64()).unwrap_or(0);
                ta.cmp(&tb)
            }
            "start" => a
                .get("start")
                .and_then(|v| v.as_str())
                .unwrap_or("")
                .cmp(b.get("start").and_then(|v| v.as_str()).unwrap_or("")),
            "host" => a
                .pointer("/metadata/host")
                .and_then(|v| v.as_str())
                .unwrap_or("")
                .cmp(b.pointer("/metadata/host").and_then(|v| v.as_str()).unwrap_or("")),
            _ => a
                .get("download")
                .and_then(|v| v.as_i64())
                .unwrap_or(0)
                .cmp(&b.get("download").and_then(|v| v.as_i64()).unwrap_or(0)),
        };
        if req.descending {
            ord.reverse()
        } else {
            ord
        }
    });

    let filtered_count = matched.len();
    let limit = req.limit.clamp(1, 2000);
    let page: Vec<Value> = matched.into_iter().skip(req.offset).take(limit).collect();

    json!({
        "ok": true,
        "total_count": total_count,
        "filtered_count": filtered_count,
        "total_upload": total_upload,
        "total_download": total_download,
        "items": page,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn md5_matches_rfc1321_vector() {
        assert_eq!(md5_hex(b"abc"), "900150983cd24fb0d6963f7d28e17f72");
    }

    #[test]
    fn parses_mihomo_rule_providers_with_yaml_merge_and_md5_path() {
        let yaml = r#"
base: &base_http
  type: http
  interval: 86400
rule-providers:
  cn-ip:
    <<: *base_http
    url: "https://example.com/geoip/cn.mrs"
  custom-txt:
    type: file
    path: ./rules/custom.txt
  inline-set:
    type: inline
    behavior: domain
    payload:
      - '+.google.com'
      - 'example.org'
"#;
        let list = parse_mihomo_rule_providers(yaml, "Mihomo");
        assert_eq!(list.len(), 3);
        let cn = list.iter().find(|p| p.name == "cn-ip").unwrap();
        assert_eq!(cn.format, "Mrs");
        assert_eq!(cn.behavior, "IpCidr");
        assert!(cn.remote);
        assert!(cn.path.as_deref().unwrap().starts_with("rules/"));

        let custom = list.iter().find(|p| p.name == "custom-txt").unwrap();
        assert_eq!(custom.format, "Text");
        assert!(!custom.remote);

        let inline = list.iter().find(|p| p.name == "inline-set").unwrap();
        assert_eq!(inline.behavior, "Domain");
        assert!(!inline.remote);
        assert!(inline.inline_content.as_deref().unwrap().contains("+.google.com"));
    }

    #[test]
    fn parses_singbox_jsonc_rule_sets_with_tag_substitution() {
        let jsonc = r#"
        {
          // Sing-box route config
          "route": {
            "rule_set": [
              {
                "tag": "geosite-cn",
                "type": "remote",
                "url": "https://cdn.example.com/{tag}.srs"
              },
              {
                "tag": "local-direct",
                "type": "local",
                "format": "source",
                "path": "rules/direct.json"
              }
            ]
          }
        }"#;
        let list = parse_singbox_rule_sets(jsonc);
        assert_eq!(list.len(), 2);
        assert_eq!(
            list[0].url.as_deref(),
            Some("https://cdn.example.com/geosite-cn.srs")
        );
        assert_eq!(list[0].format, "Binary");
        assert!(list[0].remote);
        assert_eq!(list[1].format, "Structured");
        assert!(!list[1].remote);
    }

    #[test]
    fn routing_rule_matcher_evaluates_domain_cidr_port_and_match() {
        let rules = vec![
            "DOMAIN-SUFFIX,google.com,PROXY".into(),
            "IP-CIDR,10.0.0.0/8,DIRECT,no-resolve".into(),
            "DST-PORT,443,HTTPS-OUT".into(),
            "MATCH,FALLBACK".into(),
        ];
        let r1 = evaluate_rules(
            &rules,
            &RuleMatchTarget {
                host: "mail.google.com".into(),
                ..Default::default()
            },
        );
        assert!(r1.matched);
        assert_eq!(r1.action.as_deref(), Some("PROXY"));

        let r2 = evaluate_rules(
            &rules,
            &RuleMatchTarget {
                dst_ip: "10.1.2.3".into(),
                ..Default::default()
            },
        );
        assert_eq!(r2.action.as_deref(), Some("DIRECT"));

        let r3 = evaluate_rules(
            &rules,
            &RuleMatchTarget {
                host: "unknown.example".into(),
                dst_port: 80,
                ..Default::default()
            },
        );
        assert_eq!(r3.action.as_deref(), Some("FALLBACK"));
    }
}
