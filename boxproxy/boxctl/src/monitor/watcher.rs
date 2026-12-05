use super::*;

pub(super) fn monitor_worker_requested() -> bool {
    env::var_os(MONITOR_WORKER_ENV).is_some()
}

pub(super) fn monitor_worker(config: &Config, runner: &Runner) -> Result<()> {
    let Some(_lock) = acquire_monitor_lock(config)? else {
        return Ok(());
    };

    if !monitor_required(config, runner) {
        return Ok(());
    }

    let stop_scheduler = Arc::new(AtomicBool::new(false));
    let scheduler_config = config.clone();
    let scheduler_runner = runner.clone();
    let scheduler_stop = Arc::clone(&stop_scheduler);
    let scheduler_handle = thread::spawn(move || {
        run_schedule_supervisor(scheduler_config, scheduler_runner, scheduler_stop)
    });

    loop {
        match run_ip_monitor_once(config, runner) {
            Ok(()) => {}
            Err(err) => {
                let live_config = load_live_config(config);
                logger::warn_key(
                    &live_config,
                    LogKey::NetworkMonitorRetrying,
                    &[arg("error", err)],
                )
            }
        }
        let live_config = load_live_config(config);
        if !monitor_required(&live_config, runner) {
            break;
        }
        thread::sleep(Duration::from_secs(2));
    }

    stop_scheduler.store(true, Ordering::Release);
    let _ = scheduler_handle.join();
    Ok(())
}

fn run_schedule_supervisor(config: Config, runner: Runner, stop: Arc<AtomicBool>) {
    let mut last_schedule_minute = None;
    let mut last_keyguard_state = None;
    let mut next_keyguard_poll = Instant::now();

    while !stop.load(Ordering::Acquire) {
        if crate::service_control::is_enabled(&config) {
            if let Some((minute, event)) =
                crate::service_control::scheduled_event_for_minute(&config)
            {
                if last_schedule_minute != Some(minute) {
                    match crate::service_control::dispatch_event(&config, &runner, event) {
                        Ok(_) => last_schedule_minute = Some(minute),
                        Err(err) => logger::warn_key(
                            &config,
                            LogKey::NetworkRecalcFailed,
                            &[arg("error", err)],
                        ),
                    }
                }
            }

            if Instant::now() >= next_keyguard_poll {
                next_keyguard_poll = Instant::now() + Duration::from_secs(3);
                if crate::service_control::keyguard_events_enabled(&config) {
                    if let Some(locked) = detect_keyguard_locked(&runner) {
                        if last_keyguard_state.is_some_and(|previous| previous != locked) {
                            let event = if locked {
                                crate::service_control::ServiceControlEvent::DeviceLocked
                            } else {
                                crate::service_control::ServiceControlEvent::DeviceUnlocked
                            };
                            if let Err(err) =
                                crate::service_control::dispatch_event(&config, &runner, event)
                            {
                                logger::warn_key(
                                    &config,
                                    LogKey::NetworkRecalcFailed,
                                    &[arg("error", err)],
                                );
                            }
                        }
                        last_keyguard_state = Some(locked);
                    }
                } else {
                    last_keyguard_state = None;
                }
            }
        } else {
            last_keyguard_state = None;
        }
        thread::sleep(Duration::from_secs(1));
    }
}

fn detect_keyguard_locked(runner: &Runner) -> Option<bool> {
    let output = runner
        .run("/system/bin/dumpsys", &["window", "policy"])
        .ok()
        .filter(|result| result.ok)
        .and_then(|result| parse_keyguard_state(&result.stdout));
    output.or_else(|| {
        runner
            .run("/system/bin/dumpsys", &["trust"])
            .ok()
            .filter(|result| result.ok)
            .and_then(|result| parse_keyguard_state(&result.stdout))
    })
}

fn parse_keyguard_state(output: &str) -> Option<bool> {
    for marker in ["mShowingLockscreen=", "mKeyguardShowing=", "mDeviceLocked="] {
        if let Some(value) = output.split_once(marker).map(|(_, value)| value.trim_start()) {
            if value.starts_with("true") {
                return Some(true);
            }
            if value.starts_with("false") {
                return Some(false);
            }
        }
    }
    for marker in ["Device locked:", "deviceLocked="] {
        if let Some(value) = output.split_once(marker).map(|(_, value)| value.trim_start()) {
            if value.starts_with("true") {
                return Some(true);
            }
            if value.starts_with("false") {
                return Some(false);
            }
        }
    }
    None
}



pub(super) fn monitor_required(config: &Config, runner: &Runner) -> bool {
    // The monitor is the independent Service Control supervisor. It must not
    // exit merely because the proxy core is stopped.
    crate::service_control::is_enabled(config)
        || (service::is_running(config, runner)
            && config.network_mode != crate::config::NetworkMode::Tun)
}

pub(super) fn monitor_worker_running(config: &Config) -> bool {
    let path = monitor_lock_path(config);
    if let Some(identity) = read_monitor_identity(&path) {
        if monitor_identity_matches(&identity) {
            return true;
        }
    }

    if monitor_lock_is_held(&path) {
        return true;
    }
    let _ = fs::remove_file(path);
    false
}

pub(super) fn stop_monitor_worker(config: &Config, runner: &Runner) -> Result<()> {
    let path = monitor_lock_path(config);
    let Some(identity) = read_monitor_identity(&path) else {
        if monitor_lock_is_held(&path) {
            return Err("monitor lock identity is missing or invalid; refusing to signal an unverified process".to_string());
        }
        let _ = fs::remove_file(path);
        return Ok(());
    };

    if !monitor_identity_matches(&identity) {
        if monitor_lock_is_held(&path) {
            return Err(
                "monitor identity cannot be verified; refusing to signal an unverified process"
                    .to_string(),
            );
        }
        let _ = fs::remove_file(path);
        return Ok(());
    }

    logger::info_key(config, LogKey::NetworkMonitorStopped, &[]);
    signal_monitor_process_group(runner, identity.pid, SIGTERM);
    for _ in 0..20 {
        if !monitor_identity_matches(&identity) {
            if monitor_lock_is_held(&path) {
                return Err(
                    "monitor identity cannot be verified after SIGTERM; refusing SIGKILL"
                        .to_string(),
                );
            }
            let _ = fs::remove_file(&path);
            return Ok(());
        }
        thread::sleep(Duration::from_millis(100));
    }

    if !monitor_identity_matches(&identity) {
        return Err("monitor identity changed before SIGKILL; refusing to signal it".to_string());
    }
    signal_monitor_process_group(runner, identity.pid, SIGKILL);
    for _ in 0..10 {
        if !monitor_identity_matches(&identity) {
            if monitor_lock_is_held(&path) {
                return Err(
                    "monitor identity cannot be verified after SIGKILL; retaining lock".to_string(),
                );
            }
            let _ = fs::remove_file(&path);
            return Ok(());
        }
        thread::sleep(Duration::from_millis(100));
    }

    Err("monitor remains alive after SIGKILL; retaining lock".to_string())
}

fn signal_monitor_process_group(runner: &Runner, pid: u32, sig: i32) {
    #[cfg(unix)]
    {
        if let Ok(pid_num) = i32::try_from(pid) {
            runner.signal(-pid_num, sig);
            runner.signal(pid_num, sig);
        }
    }
    #[cfg(not(unix))]
    {
        if let Ok(pid_num) = i32::try_from(pid) {
            runner.signal(pid_num, sig);
        }
    }
}

pub(super) fn spawn_monitor_worker(config: &Config) -> Result<()> {
    let exe = env::current_exe().unwrap_or_else(|_| config.paths.bin.join("boxctl"));
    let token = generate_monitor_token()?;
    let mut command = Command::new(exe);
    command
        .arg("--db")
        .arg(config.paths.db.as_os_str())
        .arg("monitor")
        .env(MONITOR_WORKER_ENV, "1")
        .env(MONITOR_TOKEN_ENV, token)
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null());

    #[cfg(unix)]
    unsafe {
        command.pre_exec(|| {
            nix::unistd::setsid()
                .map(|_| ())
                .map_err(std::io::Error::from)
        });
    }

    command
        .spawn()
        .map_err(|err| format!("start network monitor failed: {err}"))?;
    Ok(())
}

pub(super) fn handle_network_change(
    live_config: &Config,
    runner: &Runner,
    iface_cache: &mut Option<String>,
) -> Result<()> {
    let observation = current_observation_cached(runner, iface_cache);
    let state_changed = !wifi_connection_state_matches(live_config, &observation);

    if state_changed {
        // Network observation is now only an event source. It never evaluates
        // the old Network Match policy or owns the core lifecycle.
        if crate::service_control::wifi_events_enabled(live_config) {
            let event = if observation.connected {
                crate::service_control::ServiceControlEvent::WifiConnected {
                    ssid: Some(observation.ssid.clone()),
                    bssid: Some(observation.bssid.clone()),
                }
            } else {
                crate::service_control::ServiceControlEvent::WifiDisconnected
            };
            crate::service_control::dispatch_event(live_config, runner, event)?;
        }
        save_wifi_state(live_config, &observation)?;
    }

    if let Err(err) = refresh_local_ip_rules_if_running(live_config, runner) {
        logger::warn_key(
            live_config,
            LogKey::LocalIpLoopUpdateFailed,
            &[arg("error", err)],
        );
    }
    Ok(())
}

pub(super) fn load_live_config(config: &Config) -> Config {
    Config::load(config.paths.clone(), ConfigOverrides::default()).unwrap_or_else(|err| {
        logger::warn_key(
            config,
            LogKey::RuntimeConfigReadFailed,
            &[arg("error", err)],
        );
        config.clone()
    })
}

#[cfg(test)]
mod keyguard_state_tests {
    use super::parse_keyguard_state;

    #[test]
    fn parses_window_manager_keyguard_state() {
        assert_eq!(parse_keyguard_state("mShowingLockscreen=true"), Some(true));
        assert_eq!(parse_keyguard_state("mKeyguardShowing=false"), Some(false));
    }

    #[test]
    fn parses_trust_service_device_lock_state() {
        assert_eq!(parse_keyguard_state("Device locked: true"), Some(true));
        assert_eq!(parse_keyguard_state("deviceLocked=false"), Some(false));
    }

    #[test]
    fn ignores_unknown_keyguard_output() {
        assert_eq!(parse_keyguard_state("nothing useful here"), None);
    }
}
