use super::*;

pub(super) fn run_ip_monitor_once(config: &Config, runner: &Runner) -> Result<()> {
    let mut socket = open_route_event_socket()?;
    let (tx, rx) = mpsc::channel::<Result<()>>();
    let reader_handle = thread::spawn(move || loop {
        match wait_for_route_event(&mut socket) {
            Ok(()) => {
                if tx.send(Ok(())).is_err() {
                    break;
                }
            }
            Err(err) => {
                let _ = tx.send(Err(err));
                break;
            }
        }
    });

    let mut live = LiveConfigCache::new();
    let mut iface_cache: Option<String> = None;

    reconcile_network_state(config, runner, &mut live, &mut iface_cache);
    let mut last_schedule_minute = None;

    loop {
        match rx.recv_timeout(Duration::from_secs(1)) {
            Ok(event) => {
                event?;
                wait_for_network_event_quiet(&rx)?;
                reconcile_network_state(config, runner, &mut live, &mut iface_cache);
            }
            Err(mpsc::RecvTimeoutError::Timeout) => {}
            Err(mpsc::RecvTimeoutError::Disconnected) => break,
        }

        let live_config = live.get(config);
        if let Some((minute, event)) =
            crate::service_control::scheduled_event_for_minute(live_config)
        {
            if last_schedule_minute != Some(minute) {
                last_schedule_minute = Some(minute);
                if let Err(err) =
                    crate::service_control::dispatch_event(live_config, runner, event)
                {
                    logger::warn_key(
                        live_config,
                        LogKey::NetworkRecalcFailed,
                        &[arg("error", err)],
                    );
                }
            }
        }
    }

    let _ = reader_handle.join();
    Err("route netlink event stream ended".to_string())
}

fn reconcile_network_state(
    config: &Config,
    runner: &Runner,
    live: &mut LiveConfigCache,
    iface_cache: &mut Option<String>,
) {
    let live_config = live.get(config);
    if let Err(err) = handle_network_change(live_config, runner, iface_cache) {
        logger::warn_key(
            live_config,
            LogKey::NetworkRecalcFailed,
            &[arg("error", err)],
        );
    }
}

const LIVE_CONFIG_RECHECK_INTERVAL: Duration = Duration::from_secs(1);

struct LiveConfigCache {
    cached: Option<Config>,
    revision: Option<RuntimeConfigRevision>,
    checked_at: Option<Instant>,
}

impl LiveConfigCache {
    fn new() -> Self {
        Self {
            cached: None,
            revision: None,
            checked_at: None,
        }
    }

    fn get(&mut self, base: &Config) -> &Config {
        let should_check = self.cached.is_none()
            || self
                .checked_at
                .map(|at| at.elapsed() >= LIVE_CONFIG_RECHECK_INTERVAL)
                .unwrap_or(true);
        if should_check {
            let revision = runtime_config_revision(&base.paths.db);
            if self.cached.is_none() {
                self.cached = Some(base.clone());
            } else if self.revision.as_ref() != Some(&revision) {
                self.cached = Some(load_live_config(base));
            }
            self.revision = Some(revision);
            self.checked_at = Some(Instant::now());
        }
        self.cached.as_ref().unwrap()
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
struct RuntimeConfigRevision {
    database: FileRevision,
    wal: FileRevision,
}

#[derive(Clone, Debug, PartialEq, Eq)]
struct FileRevision {
    modified: Option<std::time::SystemTime>,
    len: Option<u64>,
}

fn runtime_config_revision(path: &std::path::Path) -> RuntimeConfigRevision {
    RuntimeConfigRevision {
        database: file_revision(path),
        wal: file_revision(&sqlite_sidecar_path(path, "-wal")),
    }
}

fn file_revision(path: &std::path::Path) -> FileRevision {
    let metadata = fs::metadata(path).ok();
    FileRevision {
        modified: metadata
            .as_ref()
            .and_then(|metadata| metadata.modified().ok()),
        len: metadata.as_ref().map(|metadata| metadata.len()),
    }
}

fn sqlite_sidecar_path(path: &std::path::Path, suffix: &str) -> std::path::PathBuf {
    let mut value = path.as_os_str().to_os_string();
    value.push(suffix);
    value.into()
}

pub(super) fn wait_for_network_event_quiet(rx: &mpsc::Receiver<Result<()>>) -> Result<()> {
    let started = Instant::now();
    let quiet = Duration::from_millis(WIFI_EVENT_DEBOUNCE_MS);
    let max_wait = Duration::from_millis(WIFI_EVENT_MAX_DEBOUNCE_MS);
    loop {
        match rx.recv_timeout(quiet) {
            Ok(Ok(())) if started.elapsed() < max_wait => continue,
            Ok(Ok(())) => break,
            Ok(Err(err)) => return Err(err),
            Err(mpsc::RecvTimeoutError::Timeout) => break,
            Err(mpsc::RecvTimeoutError::Disconnected) => break,
        }
    }
    Ok(())
}

pub(super) fn refresh_local_ip_rules_if_running(config: &Config, runner: &Runner) -> Result<()> {
    crate::control::with_operation_lock(config, || {
        if !service::is_running(config, runner) {
            return Ok(());
        }
        crate::rules::refresh_local_ip_rules(config, runner)
    })
}
