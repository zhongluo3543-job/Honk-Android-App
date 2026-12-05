use crate::config::{Config, ConfigOverrides};
use crate::exec::{Runner, SIGKILL, SIGTERM};
use crate::logger;
use crate::service;
use crate::Result;
use logger::{arg, LogKey};
use std::env;
use std::fs::{self, OpenOptions};
use std::io::Write;
use std::path::PathBuf;
use std::process::{self, Command, Stdio};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{mpsc, Arc};
use std::thread;
use std::time::{Duration, Instant};
mod events;
mod lock;
mod observe;
mod policy;
mod state;
mod watcher;
use events::*;
use lock::*;
use observe::*;
use policy::*;
use state::*;
use watcher::*;

#[cfg(unix)]
use std::os::unix::process::CommandExt;

const WIFI_EVENT_DEBOUNCE_MS: u64 = 600;
const WIFI_EVENT_MAX_DEBOUNCE_MS: u64 = 2000;
const MONITOR_WORKER_ENV: &str = "BOXCTL_MONITOR_WORKER";
const MONITOR_TOKEN_ENV: &str = "BOXCTL_MONITOR_TOKEN";

#[derive(Clone, Debug)]
struct WifiObservation {
    connected: bool,
    ssid: String,
    bssid: String,
    iface: String,
    ip: Option<String>,
}

pub fn apply_wifi_policy(config: &Config, runner: &Runner) -> Result<()> {
    let observation = current_observation(runner);
    if crate::service_control::wifi_events_enabled(config) {
        let event = if observation.connected {
            crate::service_control::ServiceControlEvent::WifiConnected {
                ssid: Some(observation.ssid.clone()),
                bssid: Some(observation.bssid.clone()),
            }
        } else {
            crate::service_control::ServiceControlEvent::WifiDisconnected
        };
        crate::service_control::dispatch_event(config, runner, event)?;
    }
    save_wifi_state(config, &observation)
}

pub fn run(config: &Config, runner: &Runner) -> Result<()> {
    if monitor_worker_requested() {
        return if monitor_required(config, runner) {
            monitor_worker(config, runner)
        } else {
            Ok(())
        };
    }

    if !monitor_required(config, runner) {
        return stop_monitor_worker(config, runner);
    }

    if monitor_worker_running(config) {
        return Ok(());
    }

    spawn_monitor_worker(config)?;
    Ok(())
}

pub fn stop(config: &Config, runner: &Runner) -> Result<()> {
    if monitor_required(config, runner) || monitor_worker_requested() {
        return Ok(());
    }

    stop_monitor_worker(config, runner)
}

pub fn restart(config: &Config, runner: &Runner) -> Result<()> {
    if monitor_worker_requested() {
        return Ok(());
    }
    let _ = stop_monitor_worker(config, runner);
    run(config, runner)
}

pub fn status(config: &Config) -> Result<()> {
    let running = monitor_worker_running(config);
    println!("network monitor: {}", if running { "running" } else { "stopped" });
    Ok(())
}
