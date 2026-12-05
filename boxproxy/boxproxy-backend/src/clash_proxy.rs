//! Clash API auto-discovery, transparent HTTP + WebSocket reverse proxy,
//! and background 6-table `clashapi_history` sampler.

use crate::state::BackendState;
use axum::{
    body::Body,
    extract::{
        ws::{Message as AxumWsMsg, WebSocket, WebSocketUpgrade},
        FromRequestParts, Request, State,
    },
    http::{header, Method, StatusCode},
    response::{IntoResponse, Response},
    Json,
};
use futures_util::{SinkExt, StreamExt};
use jsonc_parser::ParseOptions;
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::fs;
use std::path::PathBuf;
use std::sync::Arc;
use tokio_tungstenite::tungstenite::{
    client::IntoClientRequest,
    http::HeaderValue,
    Message as TungWsMsg,
};

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct UpstreamClashTarget {
    pub core: String,
    pub host: String,
    pub port: u16,
    pub secret: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ClashEndpointResponse {
    pub supported: bool,
    pub core: String,
    pub proxy_host: String,
    pub proxy_port: u16,
    pub proxy_token: String,
    pub upstream_host: Option<String>,
    pub upstream_port: Option<u16>,
    pub error: Option<String>,
}

fn normalize_host(raw: &str) -> String {
    let h = raw.trim().trim_matches('"').trim_matches('\'');
    match h {
        "" | "0.0.0.0" | "::" | "[::]" | "*" => "127.0.0.1".to_string(),
        other => other.trim_start_matches('[').trim_end_matches(']').to_string(),
    }
}

fn parse_host_port(raw: &str) -> Option<(String, u16)> {
    let cleaned = raw
        .trim()
        .trim_matches('"')
        .trim_matches('\'')
        .trim_start_matches("http://")
        .trim_start_matches("https://")
        .split('/')
        .next()?;
    let (h, p) = cleaned.rsplit_once(':')?;
    let port: u16 = p.trim().parse().ok()?;
    if port == 0 {
        return None;
    }
    Some((normalize_host(h), port))
}

fn parse_yaml_controller(content: &str) -> Option<(String, u16, Option<String>)> {
    let mut ctrl: Option<(String, u16)> = None;
    let mut secret: Option<String> = None;
    if let Ok(val) = serde_norway::from_str::<serde_norway::Value>(content) {
        if let Some(c) = val.get("external-controller").and_then(|v| v.as_str()) {
            ctrl = parse_host_port(c);
        }
        if let Some(s) = val.get("secret").and_then(|v| v.as_str()) {
            if !s.trim().is_empty() {
                secret = Some(s.trim().to_string());
            }
        }
    }
    if ctrl.is_none() {
        for line in content.lines() {
            let t = line.trim();
            if t.starts_with('#') {
                continue;
            }
            if let Some(rest) = t.strip_prefix("external-controller:") {
                let v = rest.split('#').next().unwrap_or("").trim();
                ctrl = parse_host_port(v);
            } else if let Some(rest) = t.strip_prefix("secret:") {
                let v = rest
                    .split('#')
                    .next()
                    .unwrap_or("")
                    .trim()
                    .trim_matches('"')
                    .trim_matches('\'');
                if !v.is_empty() {
                    secret = Some(v.to_string());
                }
            }
        }
    }
    ctrl.map(|(h, p)| (h, p, secret))
}

fn parse_singbox_controller(content: &str) -> Option<(String, u16, Option<String>)> {
    let parsed = jsonc_parser::parse_to_serde_value::<Value>(content, &ParseOptions::default()).ok()?;
    let clash_api = parsed.get("experimental")?.get("clash_api")?;
    let ext = clash_api.get("external_controller")?.as_str()?;
    let (h, p) = parse_host_port(ext)?;
    let secret = clash_api
        .get("secret")
        .and_then(|v| v.as_str())
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty());
    Some((h, p, secret))
}

fn strip_dae_value(rest: &str) -> String {
    let trimmed = rest.trim().trim_end_matches(';').trim();
    if let Some(inner) = trimmed.strip_prefix('\'') {
        if let Some(end) = inner.find('\'') {
            return inner[..end].trim().to_string();
        }
    }
    if let Some(inner) = trimmed.strip_prefix('"') {
        if let Some(end) = inner.find('"') {
            return inner[..end].trim().to_string();
        }
    }
    trimmed
        .split('#')
        .next()
        .unwrap_or("")
        .split("//")
        .next()
        .unwrap_or("")
        .trim()
        .trim_end_matches(';')
        .trim_matches('"')
        .trim_matches('\'')
        .trim()
        .to_string()
}

fn parse_honk_dae_controller(content: &str) -> Option<(String, u16, Option<String>)> {
    let mut block_ctrl: Option<(String, u16)> = None;
    let mut block_secret: Option<String> = None;
    let mut fallback_ctrl: Option<(String, u16)> = None;
    let mut fallback_secret: Option<String> = None;

    let mut depth: usize = 0;
    let mut clash_api_depth: Option<usize> = None;
    let mut pending_clash_api = false;

    for line in content.lines() {
        let t = line.trim();
        if t.starts_with('#') || t.starts_with("//") {
            continue;
        }
        let opens = t.chars().filter(|&c| c == '{').count();
        let closes = t.chars().filter(|&c| c == '}').count();

        let entering_clash_api = t
            .strip_prefix("clash_api")
            .map(|r| {
                let r = r.trim_start();
                r.is_empty() || r.starts_with('{')
            })
            .unwrap_or(false);
        if entering_clash_api {
            if opens > 0 {
                clash_api_depth = Some(depth + 1);
            } else {
                pending_clash_api = true;
            }
        } else if pending_clash_api && opens > 0 {
            clash_api_depth = Some(depth + 1);
            pending_clash_api = false;
        }

        let in_clash_api = clash_api_depth
            .map(|d| depth >= d || (entering_clash_api && opens > 0))
            .unwrap_or(false);

        for key in ["external-controller:", "external_controller:", "api_listen:"] {
            if let Some(rest) = t.strip_prefix(key) {
                let v = strip_dae_value(rest);
                if let Some(hp) = parse_host_port(&v) {
                    if in_clash_api {
                        block_ctrl = Some(hp);
                    } else if fallback_ctrl.is_none() {
                        fallback_ctrl = Some(hp);
                    }
                }
            }
        }

        let secret_keys: &[&str] = if in_clash_api {
            &[
                "external-controller-secret:",
                "external_controller_secret:",
                "api_secret:",
                "secret:",
            ]
        } else {
            &[
                "external-controller-secret:",
                "external_controller_secret:",
            ]
        };
        for key in secret_keys {
            if let Some(rest) = t.strip_prefix(key) {
                let v = strip_dae_value(rest);
                if !v.is_empty() {
                    if in_clash_api {
                        block_secret = Some(v);
                    } else if fallback_secret.is_none() {
                        fallback_secret = Some(v);
                    }
                }
            }
        }

        depth = depth.saturating_add(opens).saturating_sub(closes);
        if let Some(d) = clash_api_depth {
            if depth < d {
                clash_api_depth = None;
            }
        }
    }

    if let Some((h, p)) = block_ctrl {
        Some((h, p, block_secret))
    } else {
        fallback_ctrl.map(|(h, p)| (h, p, fallback_secret))
    }
}

fn candidate_config_paths(state: &BackendState, core: &str, cfg_name: &str) -> Vec<PathBuf> {
    let mut out = Vec::new();
    let startup = state.home.join("run/state/config/startup-config");
    if startup.is_file() {
        out.push(startup);
    }
    if !cfg_name.trim().is_empty() {
        out.push(state.home.join(core).join(cfg_name.trim()));
    }
    let default_file = match core {
        "sing-box" => "config.json",
        "honk" => "config.dae",
        _ => "config.yaml",
    };
    out.push(state.home.join(core).join(default_file));
    out
}

pub async fn discover_upstream_clash(state: &BackendState) -> Option<UpstreamClashTarget> {
    if let Some(custom) = state.custom_clash.read().await.clone() {
        if custom.enabled && custom.port > 0 {
            let prof = state.read_profile();
            return Some(UpstreamClashTarget {
                core: prof.core_name,
                host: normalize_host(&custom.host),
                port: custom.port,
                secret: custom.secret,
            });
        }
    }

    let prof = state.read_profile();
    let core = match prof.core_name.trim().to_ascii_lowercase().as_str() {
        "singbox" | "sing-box_ref1nd" => "sing-box",
        "mihomo_smart" => "mihomo",
        other => other,
    }
    .to_string();

    if !matches!(core.as_str(), "mihomo" | "meow" | "sing-box" | "honk") {
        return None;
    }

    for path in candidate_config_paths(state, &core, &prof.config_name) {
        let Ok(content) = fs::read_to_string(&path) else {
            continue;
        };
        let parsed = match core.as_str() {
            "sing-box" => parse_singbox_controller(&content).or_else(|| parse_yaml_controller(&content)),
            "honk" => parse_honk_dae_controller(&content).or_else(|| parse_yaml_controller(&content)),
            _ => parse_yaml_controller(&content),
        };
        if let Some((host, port, secret)) = parsed {
            return Some(UpstreamClashTarget {
                core,
                host,
                port,
                secret,
            });
        }
    }

    // Honk default Clash-compatible API fallback when running
    if core == "honk" {
        return Some(UpstreamClashTarget {
            core,
            host: "127.0.0.1".into(),
            port: 9090,
            secret: None,
        });
    }
    None
}

pub async fn get_clash_endpoint(
    State(state): State<Arc<BackendState>>,
) -> Json<ClashEndpointResponse> {
    let port = *state.listen_port.read().await;
    let prof = state.read_profile();
    match discover_upstream_clash(&state).await {
        Some(up) => Json(ClashEndpointResponse {
            supported: true,
            core: up.core,
            proxy_host: "127.0.0.1".into(),
            proxy_port: port,
            proxy_token: state.token.clone(),
            upstream_host: Some(up.host),
            upstream_port: Some(up.port),
            error: None,
        }),
        None => Json(ClashEndpointResponse {
            supported: false,
            core: prof.core_name,
            proxy_host: "127.0.0.1".into(),
            proxy_port: port,
            proxy_token: state.token.clone(),
            upstream_host: None,
            upstream_port: None,
            error: Some("unsupported".into()),
        }),
    }
}

/// Transparent Clash API reverse proxy (handles BOTH HTTP methods and WebSocket upgrades).
pub async fn proxy_clash_request(
    State(state): State<Arc<BackendState>>,
    req: Request,
) -> Response {
    let Some(upstream) = discover_upstream_clash(&state).await else {
        return (
            StatusCode::BAD_GATEWAY,
            Json(serde_json::json!({ "message": "clash_api_unsupported_or_not_configured" })),
        )
            .into_response();
    };

    let path_and_query = req
        .uri()
        .path_and_query()
        .map(|pq| pq.as_str().to_string())
        .unwrap_or_else(|| "/".to_string());

    // Strip proxy auth query parameter before forwarding upstream
    let cleaned_pq = strip_token_query(&path_and_query);

    let (mut parts, body) = req.into_parts();
    let is_ws = parts
        .headers
        .get(header::UPGRADE)
        .and_then(|v| v.to_str().ok())
        .map(|s| s.eq_ignore_ascii_case("websocket"))
        .unwrap_or(false);

    if is_ws {
        if let Ok(ws_up) = WebSocketUpgrade::from_request_parts(&mut parts, &state).await {
            let ws_url = format!("ws://{}:{}{}", upstream.host, upstream.port, cleaned_pq);
            let secret = upstream.secret.clone();
            return ws_up.on_upgrade(move |socket| bridge_websocket(socket, ws_url, secret));
        }
    }

    let url = format!("http://{}:{}{}", upstream.host, upstream.port, cleaned_pq);
    let method = reqwest::Method::from_bytes(parts.method.as_str().as_bytes())
        .unwrap_or(reqwest::Method::GET);
    let content_type = parts
        .headers
        .get(header::CONTENT_TYPE)
        .and_then(|v| v.to_str().ok())
        .map(|s| s.to_string());

    let body_bytes = match axum::body::to_bytes(body, 16 * 1024 * 1024).await {
        Ok(b) => b,
        Err(e) => {
            return (
                StatusCode::BAD_REQUEST,
                Json(serde_json::json!({ "message": format!("read body failed: {e}") })),
            )
                .into_response();
        }
    };

    let mut builder = state.http_client.request(method, &url);
    if let Some(ct) = content_type {
        builder = builder.header(header::CONTENT_TYPE, ct);
    }
    if let Some(sec) = upstream.secret {
        builder = builder.header(header::AUTHORIZATION, format!("Bearer {sec}"));
    }
    if !body_bytes.is_empty() {
        builder = builder.body(body_bytes);
    }

    match builder.send().await {
        Ok(resp) => {
            let status = StatusCode::from_u16(resp.status().as_u16())
                .unwrap_or(StatusCode::INTERNAL_SERVER_ERROR);
            let ct = resp
                .headers()
                .get(header::CONTENT_TYPE)
                .and_then(|v| v.to_str().ok())
                .unwrap_or("application/json; charset=utf-8")
                .to_string();
            let bytes = resp.bytes().await.unwrap_or_default();
            Response::builder()
                .status(status)
                .header(header::CONTENT_TYPE, ct)
                .body(Body::from(bytes))
                .unwrap_or_else(|_| StatusCode::INTERNAL_SERVER_ERROR.into_response())
        }
        Err(e) => (
            StatusCode::BAD_GATEWAY,
            Json(serde_json::json!({ "message": format!("upstream clash api unreachable: {e}") })),
        )
            .into_response(),
    }
}

fn strip_token_query(pq: &str) -> String {
    let Some((path, q)) = pq.split_once('?') else {
        return pq.to_string();
    };
    let kept: Vec<&str> = q
        .split('&')
        .filter(|pair| {
            let key = pair.split_once('=').map(|(k, _)| k).unwrap_or(pair);
            key != "token"
        })
        .collect();
    if kept.is_empty() {
        path.to_string()
    } else {
        format!("{path}?{}", kept.join("&"))
    }
}

async fn bridge_websocket(mut client_ws: WebSocket, upstream_url: String, secret: Option<String>) {
    let Ok(mut req) = upstream_url.into_client_request() else {
        return;
    };
    if let Some(sec) = secret {
        if let Ok(hv) = HeaderValue::from_str(&format!("Bearer {sec}")) {
            req.headers_mut().insert("Authorization", hv);
        }
    }
    let Ok((upstream_ws, _)) = tokio_tungstenite::connect_async(req).await else {
        let _ = client_ws.close().await;
        return;
    };
    let (mut up_tx, mut up_rx) = upstream_ws.split();
    let (mut cl_tx, mut cl_rx) = client_ws.split();

    let c2u = tokio::spawn(async move {
        while let Some(Ok(msg)) = cl_rx.next().await {
            let mapped = match msg {
                AxumWsMsg::Text(t) => TungWsMsg::Text(t.to_string().into()),
                AxumWsMsg::Binary(b) => TungWsMsg::Binary(b),
                AxumWsMsg::Ping(p) => TungWsMsg::Ping(p),
                AxumWsMsg::Pong(p) => TungWsMsg::Pong(p),
                AxumWsMsg::Close(_) => {
                    let _ = up_tx.close().await;
                    break;
                }
            };
            if up_tx.send(mapped).await.is_err() {
                break;
            }
        }
    });

    let u2c = tokio::spawn(async move {
        while let Some(Ok(msg)) = up_rx.next().await {
            let mapped = match msg {
                TungWsMsg::Text(t) => AxumWsMsg::Text(t.to_string().into()),
                TungWsMsg::Binary(b) => AxumWsMsg::Binary(b),
                TungWsMsg::Ping(p) => AxumWsMsg::Ping(p),
                TungWsMsg::Pong(p) => AxumWsMsg::Pong(p),
                TungWsMsg::Close(_) => {
                    let _ = cl_tx.close().await;
                    break;
                }
                _ => continue,
            };
            if cl_tx.send(mapped).await.is_err() {
                break;
            }
        }
    });

    tokio::select! {
        _ = c2u => {},
        _ = u2c => {},
    }
}

/// Spawns a bounded, non-blocking background collector that polls upstream Clash `/connections`
/// every 5s whenever the proxy service is active:
/// - computes accurate per-connection incremental upload/download deltas (preventing double counting)
/// - bounds in-memory cursor cache to `MAX_TRACKED_CONNS` (8192)
/// - aggregates dimensions (`outbound`, `host`, `rule`, `process`) before writing via `spawn_blocking`
/// - runs hourly 7-day retention pruning so `box.db` never grows unbounded
pub fn spawn_history_collector(state: Arc<BackendState>) {
    const MAX_TRACKED_CONNS: usize = 8192;
    const PRUNE_EVERY_TICKS: u64 = 720; // ~1 hour at 5s interval
    const RETENTION_MS: i64 = 7 * 24 * 3_600_000;

    tokio::spawn(async move {
        let mut last_up_total: Option<i64> = None;
        let mut last_down_total: Option<i64> = None;
        let mut conn_cursors: std::collections::HashMap<String, (i64, i64)> =
            std::collections::HashMap::new();
        let mut tick_count: u64 = 0;
        let mut interval = tokio::time::interval(std::time::Duration::from_secs(5));
        loop {
            interval.tick().await;
            tick_count = tick_count.wrapping_add(1);

            if tick_count.is_multiple_of(PRUNE_EVERY_TICKS) {
                let db = state.db_path();
                let _ = tokio::task::spawn_blocking(move || {
                    let _ = boxctl::clashapi_history::prune_older_than(&db, RETENTION_MS);
                })
                .await;
            }

            let Some(up) = discover_upstream_clash(&state).await else {
                last_up_total = None;
                last_down_total = None;
                conn_cursors.clear();
                continue;
            };
            let url = format!("http://{}:{}/connections", up.host, up.port);
            let mut req = state.http_client.request(Method::GET, &url);
            if let Some(sec) = &up.secret {
                req = req.header(header::AUTHORIZATION, format!("Bearer {sec}"));
            }
            let Ok(resp) = req.send().await else {
                continue;
            };
            let Ok(json) = resp.json::<Value>().await else {
                continue;
            };
            let cur_up = json.get("uploadTotal").and_then(|v| v.as_i64()).unwrap_or(0);
            let cur_down = json.get("downloadTotal").and_then(|v| v.as_i64()).unwrap_or(0);
            let delta_up = last_up_total.map(|p| (cur_up - p).max(0)).unwrap_or(0);
            let delta_down = last_down_total.map(|p| (cur_down - p).max(0)).unwrap_or(0);
            last_up_total = Some(cur_up);
            last_down_total = Some(cur_down);

            let conns = json
                .get("connections")
                .and_then(|v| v.as_array())
                .cloned()
                .unwrap_or_default();

            let mut next_cursors =
                std::collections::HashMap::with_capacity(conns.len().min(MAX_TRACKED_CONNS));
            let mut dim_agg: std::collections::HashMap<(String, String), (i64, i64, i64)> =
                std::collections::HashMap::new();

            for c in conns.iter().take(MAX_TRACKED_CONNS) {
                let c_up = c.get("upload").and_then(|v| v.as_i64()).unwrap_or(0);
                let c_down = c.get("download").and_then(|v| v.as_i64()).unwrap_or(0);
                let (du, dd) = if let Some(cid) = c.get("id").and_then(|v| v.as_str()) {
                    let (pu, pd) = conn_cursors.get(cid).copied().unwrap_or((0, 0));
                    next_cursors.insert(cid.to_string(), (c_up, c_down));
                    ((c_up - pu).max(0), (c_down - pd).max(0))
                } else {
                    (0, 0)
                };

                let mut add_dim = |dim: &str, val: &str| {
                    let entry = dim_agg
                        .entry((dim.to_string(), val.to_string()))
                        .or_insert((0, 0, 0));
                    entry.0 = entry.0.saturating_add(du);
                    entry.1 = entry.1.saturating_add(dd);
                    entry.2 = entry.2.saturating_add(1);
                };

                if let Some(chain) = c
                    .get("chains")
                    .and_then(|v| v.as_array())
                    .and_then(|a| a.first())
                    .and_then(|v| v.as_str())
                    .filter(|s| !s.is_empty())
                {
                    add_dim("outbound", chain);
                }
                if let Some(host) = c
                    .get("metadata")
                    .and_then(|m| m.get("host"))
                    .and_then(|v| v.as_str())
                    .filter(|s| !s.is_empty())
                {
                    add_dim("host", host);
                }
                if let Some(rule) = c.get("rule").and_then(|v| v.as_str()).filter(|s| !s.is_empty()) {
                    add_dim("rule", rule);
                }
                if let Some(proc_name) = c
                    .get("metadata")
                    .and_then(|m| m.get("process"))
                    .and_then(|v| v.as_str())
                    .filter(|s| !s.is_empty())
                {
                    add_dim("process", proc_name);
                }
            }
            conn_cursors = next_cursors;

            let dims: Vec<(String, String, i64, i64, i64)> = dim_agg
                .into_iter()
                .map(|((d, v), (u, dn, n))| (d, v, u, dn, n))
                .collect();
            let db = state.db_path();
            let active_len = conns.len() as i64;
            let ts = boxctl::clashapi_history::now_ms();
            let _ = tokio::task::spawn_blocking(move || {
                let dim_refs: Vec<(&str, &str, i64, i64, i64)> = dims
                    .iter()
                    .map(|(a, b, u, d, n)| (a.as_str(), b.as_str(), *u, *d, *n))
                    .collect();
                let _ = boxctl::clashapi_history::record_sample(
                    &db, ts, delta_up, delta_down, active_len, &dim_refs,
                );
            })
            .await;
        }
    });
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_honk_dae_clash_api_without_leaking_other_block_secrets() {
        let dae = r#"
experimental {
  clash_api {
    external_controller: '127.0.0.1:9090'
    external_ui: '/data/user/0/com.boxproxy.honk/files/box/mihomo/Web/Zash'
    default_mode: Rule
  }
  native_api {
    enabled: true
    listen: '127.0.0.1:9527'
    secret: 'decoy-native-secret'
  }
}
"#;
        let parsed = parse_honk_dae_controller(dae).expect("must parse clash_api");
        assert_eq!(parsed.0, "127.0.0.1");
        assert_eq!(parsed.1, 9090);
        assert_eq!(parsed.2, None);

        let dae_multiline = r#"
experimental {
  clash_api
  {
    external_controller: '0.0.0.0:9091'
    secret: 'clash-only'
  }
}
"#;
        let parsed2 = parse_honk_dae_controller(dae_multiline).expect("must parse multiline");
        assert_eq!(parsed2.0, "127.0.0.1");
        assert_eq!(parsed2.1, 9091);
        assert_eq!(parsed2.2.as_deref(), Some("clash-only"));
    }
}
