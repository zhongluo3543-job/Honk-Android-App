//! REST & WebSocket management endpoints for decoupled `boxproxy-backend`.
//! All SQLite and filesystem calls are offloaded to `tokio::task::spawn_blocking`.

use crate::error::ApiError;
use crate::exec_engine::{execute_shell, probe_root_available, ExecRequest, ExecResponse};
use crate::state::{BackendState, CustomClashOverride, RuntimeProfileDto};
use axum::{
    extract::{
        ws::{Message, WebSocket, WebSocketUpgrade},
        Path as AxumPath, Query, State,
    },
    http::StatusCode,
    response::IntoResponse,
    Json,
};
use boxctl::clashapi_history::{clear_tables, prune_older_than, query_snapshot, SnapshotRequest};
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::sync::Arc;

const ALL_7_CORES: [(&str, &str, &[&str]); 7] = [
    ("mihomo", "Mihomo", &[".yaml", ".yml"]),
    ("meow", "Meow", &[".yaml", ".yml"]),
    ("sing-box", "sing-box", &[".json", ".jsonc", ".yaml", ".yml"]),
    ("xray", "Xray", &[".json"]),
    ("v2fly", "V2Fly", &[".json"]),
    ("hysteria", "Hysteria", &[".yaml", ".yml"]),
    ("honk", "Honk", &[".dae"]),
];

#[derive(Serialize)]
pub struct HealthResponse {
    pub ok: bool,
    pub version: &'static str,
    pub mode: String,
    pub root_available: bool,
    pub box_home: String,
    pub active_core: String,
    pub running: bool,
    pub pid: Option<u32>,
}

pub async fn get_health(State(state): State<Arc<BackendState>>) -> Json<HealthResponse> {
    let st = state.clone();
    let (prof, pid) = tokio::task::spawn_blocking(move || (st.read_profile(), st.read_running_pid()))
        .await
        .unwrap_or_else(|_| (RuntimeProfileDto::default(), None));
    let root = probe_root_available().await;
    Json(HealthResponse {
        ok: true,
        version: "26.11.30-rust-split",
        mode: state.mode.clone(),
        root_available: root,
        box_home: state.home.to_string_lossy().to_string(),
        active_core: prof.core_name,
        running: pid.is_some(),
        pid,
    })
}

pub async fn post_exec(
    State(state): State<Arc<BackendState>>,
    Json(req): Json<ExecRequest>,
) -> Json<ExecResponse> {
    Json(execute_shell(&state, req).await)
}

#[derive(Debug, Deserialize)]
pub struct ServiceControlEventRequest {
    pub event: String,
    pub ssid: Option<String>,
    pub bssid: Option<String>,
}

fn shell_quote(value: &str) -> String {
    format!("'{}'", value.replace('\'', "'\\''"))
}

fn service_control_command(state: &BackendState, args: &str) -> String {
    format!(
        "{} --home {} {}",
        shell_quote(&state.home.join("bin/boxctl").to_string_lossy()),
        shell_quote(&state.home.to_string_lossy()),
        args
    )
}

pub async fn get_service_control_settings(
    State(state): State<Arc<BackendState>>,
) -> Result<Json<Value>, ApiError> {
    let path = state.home.join("run/state/service_control.json");
    let bytes = match tokio::task::spawn_blocking(move || std::fs::read(path))
        .await
        .map_err(|e| ApiError::internal(format!("Service Control settings read task failed: {e}")))?
    {
        Ok(bytes) => bytes,
        Err(err) if err.kind() == std::io::ErrorKind::NotFound => {
            return Ok(Json(json!({
                "ok": true,
                "settings": boxctl::service_control::ServiceControlSettings::default()
            })));
        }
        Err(err) => return Err(ApiError::storage(format!("read Service Control settings failed: {err}"))),
    };
    let settings = serde_json::from_slice::<boxctl::service_control::ServiceControlSettings>(&bytes)
        .map_err(|e| ApiError::parse_error(format!("parse Service Control settings failed: {e}")))?;
    Ok(Json(json!({ "ok": true, "settings": settings })))
}

pub async fn put_service_control_settings(
    State(state): State<Arc<BackendState>>,
    Json(settings): Json<boxctl::service_control::ServiceControlSettings>,
) -> (StatusCode, Json<ExecResponse>) {
    if let Err(err) = boxctl::service_control::validate_settings(&settings) {
        return (
            StatusCode::BAD_REQUEST,
            Json(ExecResponse {
                exit_code: 2,
                stdout: String::new(),
                stderr: err,
            }),
        );
    }
    let bytes = match serde_json::to_vec_pretty(&settings) {
        Ok(bytes) => bytes,
        Err(err) => {
            return (
                StatusCode::BAD_REQUEST,
                Json(ExecResponse {
                    exit_code: 2,
                    stdout: String::new(),
                    stderr: format!("encode Service Control settings failed: {err}"),
                }),
            );
        }
    };
    let nonce = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|duration| duration.as_nanos())
        .unwrap_or_default();
    let request_path = state
        .home
        .join("run/state")
        .join(format!("service-control-request-{}-{nonce}.json", std::process::id()));
    if let Err(err) = boxctl::atomic_file::write_atomic(&request_path, &bytes, None) {
        return (
            StatusCode::INTERNAL_SERVER_ERROR,
            Json(ExecResponse {
                exit_code: 1,
                stdout: String::new(),
                stderr: format!("write Service Control request failed: {err}"),
            }),
        );
    }
    let command = service_control_command(
        &state,
        &format!("service-control apply {}", shell_quote(&request_path.to_string_lossy())),
    );
    let response = execute_shell(
        &state,
        ExecRequest {
            commands: vec![command],
            cmd: None,
            timeout_ms: 30_000,
        },
    )
    .await;
    let _ = std::fs::remove_file(request_path);
    let status = if response.exit_code == 0 {
        StatusCode::OK
    } else {
        StatusCode::INTERNAL_SERVER_ERROR
    };
    (status, Json(response))
}

pub async fn post_service_control_event(
    State(state): State<Arc<BackendState>>,
    Json(request): Json<ServiceControlEventRequest>,
) -> (StatusCode, Json<ExecResponse>) {
    let args = match request.event.as_str() {
        "wifi-connected" => {
            let mut args = String::from("service-control event wifi-connected");
            if let Some(ssid) = request.ssid.as_deref() {
                args.push_str(&format!(" --ssid {}", shell_quote(ssid)));
            }
            if let Some(bssid) = request.bssid.as_deref() {
                args.push_str(&format!(" --bssid {}", shell_quote(bssid)));
            }
            args
        }
        "wifi-disconnected" | "device-locked" | "device-unlocked"
        | "schedule-start" | "schedule-stop" => {
            format!("service-control event {}", request.event)
        }
        other => {
            return (
                StatusCode::BAD_REQUEST,
                Json(ExecResponse {
                    exit_code: 2,
                    stdout: String::new(),
                    stderr: format!("unsupported Service Control event: {other}"),
                }),
            );
        }
    };
    // Keep the command string owned and quote all externally supplied values.
    let command = service_control_command(&state, &args);
    let response = execute_shell(
        &state,
        ExecRequest {
            commands: vec![command],
            cmd: None,
            timeout_ms: 15_000,
        },
    )
    .await;
    let status = if response.exit_code == 0 {
        StatusCode::OK
    } else {
        StatusCode::INTERNAL_SERVER_ERROR
    };
    (status, Json(response))
}

pub async fn get_service_control_status(
    State(state): State<Arc<BackendState>>,
) -> (StatusCode, Json<Value>) {
    let command = service_control_command(&state, "service-control status");
    let response = execute_shell(
        &state,
        ExecRequest {
            commands: vec![command],
            cmd: None,
            timeout_ms: 15_000,
        },
    )
    .await;
    if response.exit_code != 0 {
        return (
            StatusCode::INTERNAL_SERVER_ERROR,
            Json(json!({
                "ok": false,
                "exit_code": response.exit_code,
                "error": response.stderr,
            })),
        );
    }

    (StatusCode::OK, Json(service_control_status_payload(&response.stdout)))
}

fn service_control_status_payload(stdout: &str) -> Value {
    // Preserve the CLI output for diagnostics while exposing typed state to clients.
    let mut values = std::collections::BTreeMap::<String, bool>::new();
    for line in stdout.lines() {
        if let Some((label, value)) = line.split_once(':') {
            let enabled = match value.trim() {
                "enabled" | "running" => Some(true),
                "disabled" | "stopped" => Some(false),
                _ => None,
            };
            if let Some(enabled) = enabled {
                values.insert(label.trim().replace(' ', "_"), enabled);
            }
        }
    }
    json!({
        "ok": true,
        "service_control_enabled": values.get("service_control").copied().unwrap_or(false),
        "honk_core_running": values.get("honk_core").copied().unwrap_or(false),
        "wifi_rules_enabled": values.get("wifi_rules").copied().unwrap_or(false),
        "schedule_enabled": values.get("schedule").copied().unwrap_or(false),
        "keyguard_enabled": values.get("keyguard").copied().unwrap_or(false),
        "raw": stdout,
    })
}
}

pub async fn get_service_status(State(state): State<Arc<BackendState>>) -> Json<Value> {
    let st = state.clone();
    let res = tokio::task::spawn_blocking(move || {
        let prof = st.read_profile();
        let pid = st.read_running_pid();
        json!({
            "running": pid.is_some(),
            "pid": pid,
            "core_name": prof.core_name,
            "mode": prof.mode,
            "config_name": prof.config_name,
            "boxctl_present": st.home.join("bin/boxctl").is_file(),
            "boxbpf_present": st.home.join("bin/boxbpf").is_file(),
            "backend_mode": st.mode,
        })
    })
    .await
    .unwrap_or_else(|_| json!({ "running": false }));
    Json(res)
}

pub async fn post_service_action(
    State(state): State<Arc<BackendState>>,
    AxumPath(action): AxumPath<String>,
) -> (StatusCode, Json<ExecResponse>) {
    let sub = match action.as_str() {
        "up" | "start" => "up",
        "down" | "stop" => "down",
        "restart" => "restart",
        "reload" | "renew" => "mode renew",
        "monitor" => "monitor",
        "config-sync" => "config sync",
        "status" => "status",
        _ => {
            return (
                StatusCode::BAD_REQUEST,
                Json(ExecResponse {
                    exit_code: 2,
                    stdout: String::new(),
                    stderr: format!("unsupported service action: {action}"),
                }),
            );
        }
    };
    let boxctl = state.home.join("bin/boxctl");
    let db = state.db_path();
    let cmd = format!("'{}' --db '{}' {}", boxctl.display(), db.display(), sub);
    let res = execute_shell(
        &state,
        ExecRequest {
            commands: vec![cmd],
            cmd: None,
            timeout_ms: 60_000,
        },
    )
    .await;
    let code = if res.exit_code == 0 {
        StatusCode::OK
    } else {
        StatusCode::INTERNAL_SERVER_ERROR
    };
    (code, Json(res))
}

pub async fn list_cores(State(state): State<Arc<BackendState>>) -> Json<Value> {
    let st = state.clone();
    let res = tokio::task::spawn_blocking(move || {
        let prof = st.read_profile();
        let cores: Vec<Value> = ALL_7_CORES
            .iter()
            .map(|(name, display, exts)| {
                let bin = st.home.join("bin").join(name);
                let meta = std::fs::metadata(&bin).ok();
                json!({
                    "name": name,
                    "display_name": display,
                    "extensions": exts,
                    "installed": meta.as_ref().map(|m| m.is_file() && m.len() > 0).unwrap_or(false),
                    "size_bytes": meta.map(|m| m.len()).unwrap_or(0),
                    "active": prof.core_name == *name,
                    "binary_path": bin.to_string_lossy(),
                })
            })
            .collect();
        json!({ "cores": cores })
    })
    .await
    .unwrap_or_else(|_| json!({ "cores": [] }));
    Json(res)
}

pub async fn get_profile(State(state): State<Arc<BackendState>>) -> Json<RuntimeProfileDto> {
    let st = state.clone();
    let prof = tokio::task::spawn_blocking(move || st.read_profile())
        .await
        .unwrap_or_default();
    Json(prof)
}

pub async fn put_clash_override(
    State(state): State<Arc<BackendState>>,
    Json(ov): Json<CustomClashOverride>,
) -> Json<Value> {
    let mut guard = state.custom_clash.write().await;
    *guard = if ov.enabled { Some(ov) } else { None };
    Json(json!({ "ok": true }))
}

#[derive(Debug, Deserialize)]
pub struct HistoryQuery {
    pub dimension: Option<String>,
    pub window: Option<String>,
    pub limit: Option<usize>,
    pub sort: Option<String>,
    pub descending: Option<bool>,
}

fn to_snapshot_req(q: HistoryQuery) -> SnapshotRequest {
    SnapshotRequest {
        dimension: q.dimension.unwrap_or_else(|| "outbound".into()),
        window: q.window.unwrap_or_else(|| "30m".into()),
        limit: q.limit.unwrap_or(10),
        sort: q.sort.unwrap_or_else(|| "download".into()),
        descending: q.descending.unwrap_or(true),
    }
}

pub async fn get_history_snapshot(
    State(state): State<Arc<BackendState>>,
    Query(q): Query<HistoryQuery>,
) -> Result<Json<Value>, ApiError> {
    let db = state.db_path();
    let req = to_snapshot_req(q);
    let snap = tokio::task::spawn_blocking(move || query_snapshot(&db, &req))
        .await
        .map_err(|e| ApiError::internal(format!("history query task failed: {e}")))?
        .map_err(ApiError::storage)?;
    Ok(Json(serde_json::to_value(snap).unwrap_or_else(|_| json!({}))))
}

pub async fn get_history_summary(
    State(state): State<Arc<BackendState>>,
    Query(q): Query<HistoryQuery>,
) -> Result<Json<Value>, ApiError> {
    let db = state.db_path();
    let req = to_snapshot_req(q);
    let snap = tokio::task::spawn_blocking(move || query_snapshot(&db, &req))
        .await
        .map_err(|e| ApiError::internal(format!("history summary task failed: {e}")))?
        .map_err(ApiError::storage)?;
    Ok(Json(json!({ "ok": true, "summary": snap.summary })))
}

pub async fn get_history_series(
    State(state): State<Arc<BackendState>>,
    Query(q): Query<HistoryQuery>,
) -> Result<Json<Value>, ApiError> {
    let db = state.db_path();
    let req = to_snapshot_req(q);
    let snap = tokio::task::spawn_blocking(move || query_snapshot(&db, &req))
        .await
        .map_err(|e| ApiError::internal(format!("history series task failed: {e}")))?
        .map_err(ApiError::storage)?;
    Ok(Json(json!({ "ok": true, "traffic": snap.traffic })))
}

pub async fn get_history_top(
    State(state): State<Arc<BackendState>>,
    Query(q): Query<HistoryQuery>,
) -> Result<Json<Value>, ApiError> {
    let db = state.db_path();
    let req = to_snapshot_req(q);
    let snap = tokio::task::spawn_blocking(move || query_snapshot(&db, &req))
        .await
        .map_err(|e| ApiError::internal(format!("history top task failed: {e}")))?
        .map_err(ApiError::storage)?;
    Ok(Json(json!({ "ok": true, "top": snap.top })))
}

#[derive(Debug, Deserialize, Default)]
pub struct HistoryPruneRequest {
    #[serde(default = "default_prune_hours")]
    pub max_age_hours: i64,
}

fn default_prune_hours() -> i64 {
    168 // 7 days
}

pub async fn post_history_prune(
    State(state): State<Arc<BackendState>>,
    Json(req): Json<HistoryPruneRequest>,
) -> Result<Json<Value>, ApiError> {
    let db = state.db_path();
    let age_ms = req.max_age_hours.clamp(1, 24 * 365) * 3_600_000;
    let stats = tokio::task::spawn_blocking(move || prune_older_than(&db, age_ms))
        .await
        .map_err(|e| ApiError::internal(format!("history prune task failed: {e}")))?
        .map_err(ApiError::storage)?;
    Ok(Json(json!({ "ok": true, "pruned": stats })))
}

pub async fn post_history_clear(
    State(state): State<Arc<BackendState>>,
) -> Result<Json<Value>, ApiError> {
    let db = state.db_path();
    tokio::task::spawn_blocking(move || clear_tables(&db))
        .await
        .map_err(|e| ApiError::internal(format!("history clear task failed: {e}")))?
        .map_err(ApiError::storage)?;
    Ok(Json(json!({ "ok": true })))
}

pub async fn ws_telemetry(
    State(state): State<Arc<BackendState>>,
    ws: WebSocketUpgrade,
) -> impl IntoResponse {
    ws.on_upgrade(move |socket| serve_telemetry(socket, state))
}

async fn serve_telemetry(mut socket: WebSocket, state: Arc<BackendState>) {
    let mut interval = tokio::time::interval(std::time::Duration::from_secs(1));
    loop {
        interval.tick().await;
        let st = state.clone();
        let (prof, pid) =
            tokio::task::spawn_blocking(move || (st.read_profile(), st.read_running_pid()))
                .await
                .unwrap_or_else(|_| (RuntimeProfileDto::default(), None));
        let msg = json!({
            "ts_ms": boxctl::clashapi_history::now_ms(),
            "running": pid.is_some(),
            "pid": pid,
            "core_name": prof.core_name,
            "mode": prof.mode,
        })
        .to_string();
        if socket.send(Message::Text(msg.into())).await.is_err() {
            break;
        }
    }
}

#[cfg(test)]
mod service_control_api_tests {
    use super::{service_control_status_payload, shell_quote};

    #[test]
    fn service_control_status_is_exposed_as_typed_json() {
        let status = service_control_status_payload(
            "service control: enabled\\nhonk core: running\\nwifi rules: disabled\\nschedule: enabled\\nkeyguard: disabled\\n",
        );
        assert_eq!(status["ok"], true);
        assert_eq!(status["service_control_enabled"], true);
        assert_eq!(status["honk_core_running"], true);
        assert_eq!(status["wifi_rules_enabled"], false);
        assert_eq!(status["schedule_enabled"], true);
        assert_eq!(status["keyguard_enabled"], false);
    }

    #[test]
    fn shell_quote_escapes_single_quotes_without_breaking_arguments() {
        assert_eq!(shell_quote("Home's Wi-Fi"), "'Home'\\''s Wi-Fi'");
        assert_eq!(shell_quote("/data/user/0/com.boxproxy.honk/files/box"), "'/data/user/0/com.boxproxy.honk/files/box'");
    }
}
