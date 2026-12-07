//! Doona-facing bridge to the root-owned BoxProxy Service Control supervisor.
use super::{ApiError, ErrorCode};
use axum::Json;
use serde::Deserialize;
use serde_json::{json, Value};
use std::path::PathBuf;
use std::process::{Command, Output};
use std::time::{SystemTime, UNIX_EPOCH};

#[derive(Debug, Deserialize)]
#[serde(deny_unknown_fields)]
struct EventRequest {
    event: String,
    #[serde(default)]
    ssid: Option<String>,
    #[serde(default)]
    bssid: Option<String>,
}

fn failure(reason: impl std::fmt::Display) -> ApiError {
    ApiError::new(
        axum::http::StatusCode::SERVICE_UNAVAILABLE,
        ErrorCode::TemporarilyUnavailable,
        "Service Control operation failed",
        None,
    )
    .with_details(json!({ "reason": reason.to_string() }))
}

fn invalid(message: &'static str) -> ApiError {
    ApiError::new(
        axum::http::StatusCode::BAD_REQUEST,
        ErrorCode::InvalidRequest,
        message,
        None,
    )
}

fn runtime_paths() -> Result<(PathBuf, PathBuf), ApiError> {
    let executable = std::env::current_exe().map_err(failure)?;
    let bin_dir = executable
        .parent()
        .ok_or_else(|| failure("cannot resolve Honk binary directory"))?;
    let home = bin_dir
        .parent()
        .ok_or_else(|| failure("cannot resolve BoxProxy home directory"))?;
    let boxctl = bin_dir.join("boxctl");
    if !boxctl.is_file() {
        return Err(failure(format!("boxctl not found at {}", boxctl.display())));
    }
    Ok((boxctl, home.to_path_buf()))
}

fn run_boxctl(args: &[String]) -> Result<Output, ApiError> {
    let (boxctl, home) = runtime_paths()?;
    let output = Command::new(&boxctl)
        .arg("--home")
        .arg(&home)
        .arg("--db")
        .arg(home.join("box.db"))
        .arg("--core")
        .arg("honk")
        .arg("--bin-path")
        .arg(home.join("bin/honk-core"))
        .arg("--config")
        .arg(home.join("config.dae"))
        .args(args)
        .output()
        .map_err(failure)?;
    if !output.status.success() {
        let stderr = String::from_utf8_lossy(&output.stderr);
        return Err(failure(if stderr.trim().is_empty() {
            format!("boxctl exited with {}", output.status)
        } else {
            stderr.trim().to_owned()
        }));
    }
    Ok(output)
}

fn default_settings() -> Value {
    json!({
        "enabled": false,
        "schedule": {
            "enabled": false,
            "startCron": "",
            "stopCron": ""
        },
        "wifi": {
            "enabled": false,
            "connectStart": {"enabled": false, "ssids": [], "bssids": []},
            "connectStop": {"enabled": false, "ssids": [], "bssids": []},
            "disconnectStart": {"enabled": false, "ssids": [], "bssids": []},
            "disconnectStop": {"enabled": false, "ssids": [], "bssids": []}
        },
        "keyguard": {
            "enabled": false,
            "lockStart": false,
            "lockStop": false,
            "unlockStart": false,
            "unlockStop": false
        }
    })
}

pub(super) async fn get_settings() -> Result<Json<Value>, ApiError> {
    let (_, home) = runtime_paths()?;
    let path = home.join("run/state/service_control.json");
    let settings = match tokio::fs::read(&path).await {
        Ok(bytes) => serde_json::from_slice::<Value>(&bytes)
            .map_err(|error| failure(format!("invalid persisted settings: {error}")))?,
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => default_settings(),
        Err(error) => return Err(failure(error)),
    };
    Ok(Json(json!({ "ok": true, "settings": settings })))
}

pub(super) async fn put_settings(settings: Value) -> Result<Json<Value>, ApiError> {
    if !settings.is_object() {
        return Err(invalid("Service Control settings must be a JSON object"));
    }
    tokio::task::spawn_blocking(move || {
        let (_, home) = runtime_paths()?;
        let state_dir = home.join("run/state");
        std::fs::create_dir_all(&state_dir).map_err(failure)?;
        let nonce = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .map_err(failure)?
            .as_nanos();
        let request_path = state_dir.join(format!(
            "service-control-ui-{}-{nonce}.json",
            std::process::id()
        ));
        let bytes = serde_json::to_vec(&settings).map_err(failure)?;
        let mut file = std::fs::OpenOptions::new()
            .write(true)
            .create_new(true)
            .open(&request_path)
            .map_err(failure)?;
        use std::io::Write;
        file.write_all(&bytes).map_err(failure)?;
        file.sync_all().map_err(failure)?;
        drop(file);
        let result = run_boxctl(&[
            "service-control".into(),
            "apply".into(),
            request_path.to_string_lossy().into_owned(),
        ]);
        let _ = std::fs::remove_file(&request_path);
        result?;
        Ok(Json(json!({ "ok": true })))
    })
    .await
    .map_err(failure)?
}

pub(super) async fn get_status() -> Result<Json<Value>, ApiError> {
    let output = tokio::task::spawn_blocking(|| {
        run_boxctl(&["service-control".into(), "status".into()])
    })
    .await
    .map_err(failure)??;
    let stdout = String::from_utf8_lossy(&output.stdout);
    Ok(Json(status_payload(&stdout)))
}

fn status_payload(stdout: &str) -> Value {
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
        "serviceControlEnabled": values.get("service_control").copied().unwrap_or(false),
        "honkCoreRunning": values.get("honk_core").copied().unwrap_or(false),
        "wifiRulesEnabled": values.get("wifi_rules").copied().unwrap_or(false),
        "scheduleEnabled": values.get("schedule").copied().unwrap_or(false),
        "keyguardEnabled": values.get("keyguard").copied().unwrap_or(false),
        "raw": stdout,
    })
}

pub(super) async fn post_event(event: Value) -> Result<Json<Value>, ApiError> {
    let request: EventRequest = serde_json::from_value(event)
        .map_err(|_| invalid("Invalid Service Control event request"))?;
    let mut args = vec!["service-control".to_owned(), "event".to_owned()];
    match request.event.as_str() {
        "wifi-connected" => {
            args.push(request.event);
            if let Some(ssid) = request.ssid {
                if ssid.len() > 32 {
                    return Err(invalid("SSID must be at most 32 bytes"));
                }
                args.extend(["--ssid".into(), ssid]);
            }
            if let Some(bssid) = request.bssid {
                args.extend(["--bssid".into(), bssid]);
            }
        }
        "wifi-disconnected" | "device-locked" | "device-unlocked"
        | "schedule-start" | "schedule-stop" => args.push(request.event),
        _ => return Err(invalid("Unsupported Service Control event")),
    }
    tokio::task::spawn_blocking(move || {
        run_boxctl(&args)?;
        Ok(Json(json!({ "ok": true })))
    })
    .await
    .map_err(failure)?
}

#[cfg(test)]
mod tests {
    use super::{default_settings, status_payload};

    #[test]
    fn default_settings_match_boxctl_wire_shape() {
        let value = default_settings();
        assert_eq!(value["enabled"], false);
        assert_eq!(value["schedule"]["startCron"], "");
        assert_eq!(value["wifi"]["connectStart"]["ssids"].as_array().unwrap().len(), 0);
        assert_eq!(value["keyguard"]["unlockStop"], false);
    }

    #[test]
    fn status_is_parsed_into_typed_fields() {
        let value = status_payload(
            "service control: enabled\nhonk core: running\nwifi rules: disabled\nschedule: enabled\nkeyguard: disabled\n",
        );
        assert_eq!(value["serviceControlEnabled"], true);
        assert_eq!(value["honkCoreRunning"], true);
        assert_eq!(value["wifiRulesEnabled"], false);
        assert_eq!(value["scheduleEnabled"], true);
        assert_eq!(value["keyguardEnabled"], false);
    }
}
