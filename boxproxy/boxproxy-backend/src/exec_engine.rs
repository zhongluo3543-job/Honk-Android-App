//! Decoupled Rust command execution & root shell engine replacing Android `x76` / `libsu`.

use crate::state::BackendState;
use serde::{Deserialize, Serialize};
use std::path::Path;
use std::process::Stdio;
use std::time::Duration;
use tokio::process::Command;

#[derive(Debug, Clone, Deserialize)]
pub struct ExecRequest {
    #[serde(default)]
    pub commands: Vec<String>,
    #[serde(default)]
    pub cmd: Option<String>,
    #[serde(default = "default_timeout_ms")]
    pub timeout_ms: u64,
}

fn default_timeout_ms() -> u64 {
    60_000
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ExecResponse {
    pub exit_code: i32,
    pub stdout: String,
    pub stderr: String,
}

pub fn is_root_uid() -> bool {
    unsafe { libc::geteuid() == 0 }
}

pub fn find_su_binary() -> Option<&'static str> {
    const CANDIDATES: &[&str] = &[
        "/system/bin/su",
        "/system/xbin/su",
        "/sbin/su",
        "/su/bin/su",
        "/data/adb/ksu/bin/su",
        "/data/adb/ap/bin/su",
        "/data/adb/magisk/su",
        "/usr/bin/su",
    ];
    CANDIDATES.iter().copied().find(|c| Path::new(c).exists())
}

pub async fn probe_root_available() -> bool {
    if is_root_uid() {
        return true;
    }
    let Some(su) = find_su_binary() else {
        return false;
    };
    let fut = Command::new(su)
        .args(["-c", "id -u"])
        .stdout(Stdio::piped())
        .stderr(Stdio::null())
        .output();
    match tokio::time::timeout(Duration::from_secs(4), fut).await {
        Ok(Ok(out)) => out.status.success() && String::from_utf8_lossy(&out.stdout).trim() == "0",
        _ => false,
    }
}

/// Fast-path intercept for commands that our Rust backend can satisfy natively in-process
/// without spawning a shell (e.g. `boxctl ... clashapi init|clear`).
fn try_handle_native(state: &BackendState, script: &str) -> Option<ExecResponse> {
    let trimmed = script.trim();
    if trimmed.contains("boxctl") && trimmed.ends_with(" clashapi init") {
        return Some(match boxctl::clashapi_history::init_tables(&state.db_path()) {
            Ok(()) => ExecResponse {
                exit_code: 0,
                stdout: String::new(),
                stderr: String::new(),
            },
            Err(e) => ExecResponse {
                exit_code: 1,
                stdout: String::new(),
                stderr: e,
            },
        });
    }
    if trimmed.contains("boxctl") && trimmed.ends_with(" clashapi clear") {
        return Some(match boxctl::clashapi_history::clear_tables(&state.db_path()) {
            Ok(()) => ExecResponse {
                exit_code: 0,
                stdout: String::new(),
                stderr: String::new(),
            },
            Err(e) => ExecResponse {
                exit_code: 1,
                stdout: String::new(),
                stderr: e,
            },
        });
    }
    None
}

pub async fn execute_shell(state: &BackendState, req: ExecRequest) -> ExecResponse {
    let mut lines = req.commands;
    if let Some(single) = req.cmd {
        if !single.trim().is_empty() {
            lines.push(single);
        }
    }
    if lines.is_empty() {
        return ExecResponse {
            exit_code: 0,
            stdout: String::new(),
            stderr: String::new(),
        };
    }

    let script = lines.join("\n");
    if let Some(native) = try_handle_native(state, &script) {
        return native;
    }

    let timeout = Duration::from_millis(req.timeout_ms.clamp(1_000, 300_000));
    let mut cmd = if is_root_uid() {
        let sh = if Path::new("/system/bin/sh").exists() {
            "/system/bin/sh"
        } else {
            "/bin/sh"
        };
        let mut c = Command::new(sh);
        c.args(["-c", &script]);
        c
    } else if let Some(su) = find_su_binary() {
        let mut c = Command::new(su);
        c.args(["-c", &script]);
        c
    } else {
        let sh = if Path::new("/system/bin/sh").exists() {
            "/system/bin/sh"
        } else {
            "/bin/sh"
        };
        let mut c = Command::new(sh);
        c.args(["-c", &script]);
        c
    };

    cmd.env("BOX_HOME", &state.home)
        .stdout(Stdio::piped())
        .stderr(Stdio::piped());

    match tokio::time::timeout(timeout, cmd.output()).await {
        Ok(Ok(out)) => ExecResponse {
            exit_code: out.status.code().unwrap_or(1),
            stdout: String::from_utf8_lossy(&out.stdout).to_string(),
            stderr: String::from_utf8_lossy(&out.stderr).to_string(),
        },
        Ok(Err(e)) => ExecResponse {
            exit_code: 127,
            stdout: String::new(),
            stderr: format!("spawn failed: {e}"),
        },
        Err(_) => ExecResponse {
            exit_code: 124,
            stdout: String::new(),
            stderr: format!("command timed out after {}ms", req.timeout_ms),
        },
    }
}
