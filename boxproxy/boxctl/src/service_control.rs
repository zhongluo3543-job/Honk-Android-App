//! Declarative Service Control policy model ported from AsteriskBOX.
//!
//! This module deliberately contains policy only. Android event collection and
//! process supervision are separate concerns; a network observation must never
//! directly own the Honk process lifecycle.
use serde::{Deserialize, Serialize};
use std::fs;
use std::path::PathBuf;

const MAX_MATCH_ENTRIES: usize = 64;

#[derive(Clone, Debug, Default, Serialize, Deserialize, PartialEq, Eq)]
#[serde(default, rename_all = "camelCase")]
pub struct ServiceControlSettings {
    pub enabled: bool,
    pub schedule: ScheduleSettings,
    pub wifi: WifiSettings,
    pub keyguard: KeyguardSettings,
}

#[derive(Clone, Debug, Default, Serialize, Deserialize, PartialEq, Eq)]
#[serde(default, rename_all = "camelCase")]
pub struct ScheduleSettings {
    pub enabled: bool,
    pub start_cron: String,
    pub stop_cron: String,
}

#[derive(Clone, Debug, Default, Serialize, Deserialize, PartialEq, Eq)]
#[serde(default, rename_all = "camelCase")]
pub struct WifiSettings {
    pub enabled: bool,
    pub connect_start: WifiRule,
    pub connect_stop: WifiRule,
    pub disconnect_start: WifiRule,
    pub disconnect_stop: WifiRule,
}

#[derive(Clone, Debug, Default, Serialize, Deserialize, PartialEq, Eq)]
#[serde(default, rename_all = "camelCase")]
pub struct WifiRule {
    pub enabled: bool,
    pub ssids: Vec<String>,
    pub bssids: Vec<String>,
}

#[derive(Clone, Debug, Default, Serialize, Deserialize, PartialEq, Eq)]
#[serde(default, rename_all = "camelCase")]
pub struct KeyguardSettings {
    pub enabled: bool,
    pub lock_start: bool,
    pub lock_stop: bool,
    pub unlock_start: bool,
    pub unlock_stop: bool,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum ServiceControlEvent {
    WifiConnected { ssid: Option<String>, bssid: Option<String> },
    WifiDisconnected,
    DeviceLocked,
    DeviceUnlocked,
    ScheduleStart,
    ScheduleStop,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum DesiredServiceState {
    Start,
    Stop,
    Unchanged,
}

const SETTINGS_FILE: &str = "service_control.json";

/// Load the atomically-published Service Control policy.
pub fn load_settings(config: &crate::config::Config) -> crate::Result<ServiceControlSettings> {
    let path = config.paths.state.join(SETTINGS_FILE);
    match fs::read(&path) {
        Ok(bytes) => serde_json::from_slice::<ServiceControlSettings>(&bytes)
            .map(ServiceControlSettings::normalized)
            .map_err(|err| format!("parse Service Control settings {} failed: {err}", path.display())),
        Err(err) if err.kind() == std::io::ErrorKind::NotFound => Ok(ServiceControlSettings::default()),
        Err(err) => Err(format!("read Service Control settings {} failed: {err}", path.display())),
    }
}

/// Validate and atomically publish settings under the lifecycle operation lock.
pub fn save_settings(
    config: &crate::config::Config,
    settings: &ServiceControlSettings,
) -> crate::Result<()> {
    crate::control::with_operation_lock(config, || {
        let path: PathBuf = config.paths.state.join(SETTINGS_FILE);
        fs::create_dir_all(&config.paths.state)
            .map_err(|err| format!("create Service Control state directory failed: {err}"))?;
        validate_settings(settings)?;
        let normalized = settings.clone().normalized();
        let bytes = serde_json::to_vec_pretty(&normalized)
            .map_err(|err| format!("encode Service Control settings failed: {err}"))?;
        crate::atomic_file::write_atomic(&path, &bytes, None)
            .map_err(|err| format!("save Service Control settings {} failed: {err}", path.display()))
    })
}

pub fn validate_settings(settings: &ServiceControlSettings) -> crate::Result<()> {
    if !settings.enabled {
        return Ok(());
    }
    if settings.schedule.enabled {
        validate_cron(&settings.schedule.start_cron)
            .map_err(|reason| format!("invalid schedule start expression: {reason}"))?;
        validate_cron(&settings.schedule.stop_cron)
            .map_err(|reason| format!("invalid schedule stop expression: {reason}"))?;
    }
    if !settings.wifi.enabled {
        return Ok(());
    }
    for (name, rule) in [
        ("connectStart", &settings.wifi.connect_start),
        ("connectStop", &settings.wifi.connect_stop),
        ("disconnectStart", &settings.wifi.disconnect_start),
        ("disconnectStop", &settings.wifi.disconnect_stop),
    ] {
        if !rule.enabled {
            continue;
        }
        if rule.ssids.len() > MAX_MATCH_ENTRIES || rule.bssids.len() > MAX_MATCH_ENTRIES {
            return Err(format!("{name} exceeds the {MAX_MATCH_ENTRIES}-entry limit"));
        }
        if rule.ssids.iter().any(|ssid| ssid.is_empty() || ssid.len() > 32) {
            return Err(format!("{name} contains an SSID outside the 1..=32 byte limit"));
        }
        if rule.bssids.iter().any(|bssid| normalize_bssid(bssid).is_none()) {
            return Err(format!("{name} contains an invalid BSSID"));
        }
    }
    Ok(())
}

fn validate_cron(value: &str) -> std::result::Result<(), &'static str> {
    let fields: Vec<&str> = value.split_whitespace().collect();
    if fields.len() != 5 {
        return Err("expected five cron fields");
    }
    let ranges = [(0, 59), (0, 23), (1, 31), (1, 12), (0, 7)];
    for (field, (minimum, maximum)) in fields.iter().zip(ranges) {
        for term in field.split(',') {
            if term.is_empty() {
                return Err("empty cron list item");
            }
            let mut step_parts = term.split('/');
            let base = step_parts.next().unwrap_or_default();
            if let Some(step) = step_parts.next() {
                if step.parse::<u32>().ok().filter(|value| *value > 0).is_none() {
                    return Err("step must be a positive integer");
                }
            }
            if step_parts.next().is_some() || base.is_empty() {
                return Err("invalid step syntax");
            }
            if base == "*" {
                continue;
            }
            let mut bounds = base.split('-');
            let start = bounds.next().unwrap_or_default().parse::<i32>().ok();
            let end = bounds.next().map(|value| value.parse::<i32>().ok()).unwrap_or(start);
            if bounds.next().is_some() || start.is_none() || end.is_none() {
                return Err("invalid range syntax");
            }
            let (start, end) = (start.unwrap(), end.unwrap());
            if start < minimum || start > maximum || end < minimum || end > maximum || start > end {
                return Err("cron value is out of range");
            }
        }
    }
    Ok(())
}

/// True when the independent Service Control supervisor should remain alive,
/// even if the Honk core itself is stopped.
pub fn is_enabled(config: &crate::config::Config) -> bool {
    load_settings(config).map(|settings| settings.enabled).unwrap_or(false)
}

/// True when Wi-Fi connection observations should be translated into policy
/// events. Legacy Network Match settings are intentionally not consulted.
pub fn wifi_events_enabled(config: &crate::config::Config) -> bool {
    load_settings(config)
        .map(|settings| settings.enabled && settings.wifi.enabled)
        .unwrap_or(false)
}

/// Enable root-side keyguard polling only when the policy actually uses it.
pub fn keyguard_events_enabled(config: &crate::config::Config) -> bool {
    load_settings(config)
        .map(|settings| settings.enabled && settings.keyguard.enabled)
        .unwrap_or(false)
}

/// Return at most one schedule event for the current local minute. Stop wins
/// if both expressions match the same minute, avoiding contradictory actions.
pub fn scheduled_event_for_minute(
    config: &crate::config::Config,
) -> Option<(u64, ServiceControlEvent)> {
    let settings = load_settings(config).ok()?;
    if !settings.enabled || !settings.schedule.enabled {
        return None;
    }

    let epoch = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .ok()?
        .as_secs();
    let minute_key = epoch / 60;
    let timestamp = epoch as libc::time_t;
    let mut local = std::mem::MaybeUninit::<libc::tm>::uninit();
    let local_ptr = unsafe { libc::localtime_r(&timestamp, local.as_mut_ptr()) };
    if local_ptr.is_null() {
        return None;
    }
    let local = unsafe { local.assume_init() };

    let minute = local.tm_min;
    let hour = local.tm_hour;
    let day = local.tm_mday;
    let month = local.tm_mon + 1;
    let weekday = local.tm_wday;

    let stop = cron_matches(
        &settings.schedule.stop_cron,
        [minute, hour, day, month, weekday],
    );
    let start = cron_matches(
        &settings.schedule.start_cron,
        [minute, hour, day, month, weekday],
    );

    if stop {
        Some((minute_key, ServiceControlEvent::ScheduleStop))
    } else if start {
        Some((minute_key, ServiceControlEvent::ScheduleStart))
    } else {
        None
    }
}

fn cron_matches(expression: &str, values: [i32; 5]) -> bool {
    let fields: Vec<&str> = expression.split_whitespace().collect();
    let minimums = [0, 0, 1, 1, 0];
    let maximums = [59, 23, 31, 12, 7];
    fields.len() == 5
        && fields.iter().enumerate().all(|(index, field)| {
            let value = values[index];
            cron_field_matches(field, value, minimums[index], maximums[index])
                || (index == 4
                    && value == 0
                    && cron_field_matches(field, 7, minimums[index], maximums[index]))
        })
}

fn cron_field_matches(field: &str, value: i32, minimum: i32, maximum: i32) -> bool {
    field.split(',').any(|term| {
        let mut parts = term.split('/');
        let base = parts.next().unwrap_or_default();
        let step = match parts.next() {
            Some(value) => match value.parse::<i32>() {
                Ok(step) if step > 0 => step,
                _ => return false,
            },
            None => 1,
        };
        if parts.next().is_some() {
            return false;
        }

        let (start, end) = if base == "*" {
            (minimum, maximum)
        } else if let Some((start, end)) = base.split_once('-') {
            let (Ok(start), Ok(end)) = (start.parse::<i32>(), end.parse::<i32>()) else {
                return false;
            };
            (start, end)
        } else {
            let Ok(start) = base.parse::<i32>() else {
                return false;
            };
            (start, if term.contains('/') { maximum } else { start })
        };

        value >= start
            && value <= end
            && start >= minimum
            && end <= maximum
            && start <= end
            && (value - start) % step == 0
    })
}

/// Evaluate one Android-originated event and reconcile the real Honk/BoxProxy
/// process state through the shared serialized lifecycle controller.
pub fn dispatch_event(
    config: &crate::config::Config,
    runner: &crate::exec::Runner,
    event: ServiceControlEvent,
) -> crate::Result<DesiredServiceState> {
    crate::control::dispatch_service_control_event(config, runner, event)
}

/// Report persisted policy and actual core state; the latter is never inferred
/// from the last requested action.
pub fn status(config: &crate::config::Config, runner: &crate::exec::Runner) -> crate::Result<()> {
    let settings = load_settings(config)?;
    let running = crate::service::is_running(config, runner);
    println!("service control: {}", if settings.enabled { "enabled" } else { "disabled" });
    println!("honk core: {}", if running { "running" } else { "stopped" });
    println!("wifi rules: {}", if settings.wifi.enabled { "enabled" } else { "disabled" });
    println!("schedule: {}", if settings.schedule.enabled { "enabled" } else { "disabled" });
    println!("keyguard: {}", if settings.keyguard.enabled { "enabled" } else { "disabled" });
    Ok(())
}

impl ServiceControlSettings {
    /// Normalize untrusted persisted settings before evaluation.
    pub fn normalized(mut self) -> Self {
        normalize_rule(&mut self.wifi.connect_start);
        normalize_rule(&mut self.wifi.connect_stop);
        normalize_rule(&mut self.wifi.disconnect_start);
        normalize_rule(&mut self.wifi.disconnect_stop);
        if self.wifi.connect_start.enabled && self.wifi.connect_stop.enabled {
            self.wifi.connect_start.enabled = false;
        }
        if self.wifi.disconnect_start.enabled && self.wifi.disconnect_stop.enabled {
            self.wifi.disconnect_start.enabled = false;
        }
        if self.keyguard.lock_start && self.keyguard.lock_stop {
            self.keyguard.lock_start = false;
        }
        if self.keyguard.unlock_start && self.keyguard.unlock_stop {
            self.keyguard.unlock_start = false;
        }
        self.schedule.start_cron = self.schedule.start_cron.trim().to_owned();
        self.schedule.stop_cron = self.schedule.stop_cron.trim().to_owned();
        self
    }

    /// Return an intent only. The supervisor must serialize it, check actual
    /// process/datapath state, and then invoke the existing control layer.
    pub fn evaluate(&self, event: &ServiceControlEvent) -> DesiredServiceState {
        if !self.enabled {
            return DesiredServiceState::Unchanged;
        }
        match event {
            ServiceControlEvent::ScheduleStart => {
                if self.schedule.enabled { DesiredServiceState::Start } else { DesiredServiceState::Unchanged }
            }
            ServiceControlEvent::ScheduleStop => {
                if self.schedule.enabled { DesiredServiceState::Stop } else { DesiredServiceState::Unchanged }
            }
            ServiceControlEvent::DeviceLocked => keyguard_intent(&self.keyguard, self.keyguard.enabled, true),
            ServiceControlEvent::DeviceUnlocked => keyguard_intent(&self.keyguard, self.keyguard.enabled, false),
            ServiceControlEvent::WifiDisconnected => {
                if !self.wifi.enabled { return DesiredServiceState::Unchanged; }
                if self.wifi.disconnect_start.enabled { DesiredServiceState::Start }
                else if self.wifi.disconnect_stop.enabled { DesiredServiceState::Stop }
                else { DesiredServiceState::Unchanged }
            }
            ServiceControlEvent::WifiConnected { ssid, bssid } => {
                if !self.wifi.enabled { return DesiredServiceState::Unchanged; }
                let start = rule_matches(&self.wifi.connect_start, ssid.as_deref(), bssid.as_deref());
                let stop = rule_matches(&self.wifi.connect_stop, ssid.as_deref(), bssid.as_deref());
                match (start, stop) {
                    (true, false) => DesiredServiceState::Start,
                    (false, true) => DesiredServiceState::Stop,
                    _ => DesiredServiceState::Unchanged,
                }
            }
        }
    }
}

fn keyguard_intent(settings: &KeyguardSettings, enabled: bool, locked: bool) -> DesiredServiceState {
    if !enabled { return DesiredServiceState::Unchanged; }
    let start = if locked { settings.lock_start } else { settings.unlock_start };
    let stop = if locked { settings.lock_stop } else { settings.unlock_stop };
    match (start, stop) {
        (true, false) => DesiredServiceState::Start,
        (false, true) => DesiredServiceState::Stop,
        _ => DesiredServiceState::Unchanged,
    }
}

fn normalize_rule(rule: &mut WifiRule) {
    rule.ssids = rule.ssids.drain(..)
        .filter(|v| !v.is_empty() && v.len() <= 32)
        .collect::<Vec<_>>();
    rule.ssids.sort();
    rule.ssids.dedup();
    rule.ssids.truncate(MAX_MATCH_ENTRIES);

    rule.bssids = rule.bssids.drain(..)
        .filter_map(|v| normalize_bssid(&v))
        .collect::<Vec<_>>();
    rule.bssids.sort();
    rule.bssids.dedup();
    rule.bssids.truncate(MAX_MATCH_ENTRIES);
}

fn normalize_bssid(value: &str) -> Option<String> {
    let compact: String = value.chars().filter(|c| *c != ':' && *c != '-').collect();
    if compact.len() != 12 || !compact.bytes().all(|b| b.is_ascii_hexdigit()) {
        return None;
    }
    Some(compact.as_bytes().chunks(2)
        .map(|pair| String::from_utf8_lossy(pair).to_ascii_lowercase())
        .collect::<Vec<_>>().join(":"))
}

fn rule_matches(rule: &WifiRule, ssid: Option<&str>, bssid: Option<&str>) -> bool {
    if !rule.enabled { return false; }
    let has_filter = !rule.ssids.is_empty() || !rule.bssids.is_empty();
    if !has_filter { return true; }
    let ssid_match = ssid.map(|v| rule.ssids.iter().any(|x| x == v)).unwrap_or(false);
    let bssid_match = bssid.and_then(normalize_bssid)
        .map(|value| rule.bssids.iter().filter_map(|entry| normalize_bssid(entry)).any(|entry| entry == value))
        .unwrap_or(false);
    ssid_match || bssid_match
}

#[cfg(test)]
#[allow(clippy::field_reassign_with_default)]
mod tests {
    use super::*;

    #[test]
    fn disabled_master_switch_never_emits_actions() {
        let mut settings = ServiceControlSettings::default();
        settings.wifi.enabled = true;
        settings.wifi.disconnect_start.enabled = true;
        assert_eq!(settings.evaluate(&ServiceControlEvent::WifiDisconnected), DesiredServiceState::Unchanged);
    }

    #[test]
    fn wifi_rules_match_ssid_or_normalized_bssid() {
        let mut settings = ServiceControlSettings::default();
        settings.enabled = true;
        settings.wifi.enabled = true;
        settings.wifi.connect_start.enabled = true;
        settings.wifi.connect_start.ssids = vec!["HomeNet".into()];
        settings.wifi.connect_start.bssids = vec!["AABBCCDDEEFF".into()];
        let event = ServiceControlEvent::WifiConnected {
            ssid: Some("Guest".into()),
            bssid: Some("aa:bb:cc:dd:ee:ff".into()),
        };
        assert_eq!(settings.evaluate(&event), DesiredServiceState::Start);
    }

    #[test]
    fn opposite_wifi_actions_are_exclusive_after_normalization() {
        let mut settings = ServiceControlSettings::default();
        settings.wifi.connect_start.enabled = true;
        settings.wifi.connect_stop.enabled = true;
        let normalized = settings.normalized();
        assert!(!normalized.wifi.connect_start.enabled);
        assert!(normalized.wifi.connect_stop.enabled);
    }

    #[test]
    fn cron_matcher_handles_steps_ranges_lists_and_sunday_alias() {
        assert!(cron_matches("*/5 8-18 * * 1-5", [15, 9, 12, 6, 1]));
        assert!(!cron_matches("*/5 8-18 * * 1-5", [16, 9, 12, 6, 1]));
        assert!(cron_matches("0 0 1,15 * 0", [0, 0, 15, 4, 0]));
        assert!(cron_matches("0 0 * * 7", [0, 0, 8, 4, 0]));
    }

    #[test]
    fn cron_validation_accepts_five_numeric_fields() {
        assert!(validate_cron("*/5 8-18 * * 1-5").is_ok());
        assert!(validate_cron("0 0 1 1 0").is_ok());
    }

    #[test]
    fn cron_validation_rejects_invalid_field_count_and_ranges() {
        assert!(validate_cron("0 0 * *").is_err());
        assert!(validate_cron("60 0 * * *").is_err());
        assert!(validate_cron("*/0 * * * *").is_err());
    }

    #[test]
    fn save_validation_checks_enabled_wifi_rules() {
        let mut settings = ServiceControlSettings::default();
        settings.enabled = true;
        settings.wifi.enabled = true;
        settings.wifi.connect_start.enabled = true;
        settings.wifi.connect_start.bssids = vec!["not-a-mac".into()];
        assert!(validate_settings(&settings).is_err());
    }

    #[test]
    fn keyguard_stop_takes_priority_when_both_actions_are_enabled() {
        let mut settings = ServiceControlSettings::default();
        settings.keyguard.lock_start = true;
        settings.keyguard.lock_stop = true;
        let normalized = settings.normalized();
        assert!(!normalized.keyguard.lock_start);
        assert!(normalized.keyguard.lock_stop);
    }

    #[test]
    fn keyguard_start_and_stop_are_exclusive() {
        let mut settings = ServiceControlSettings::default();
        settings.enabled = true;
        settings.keyguard.enabled = true;
        settings.keyguard.lock_start = true;
        assert_eq!(settings.evaluate(&ServiceControlEvent::DeviceLocked), DesiredServiceState::Start);
        assert_eq!(settings.evaluate(&ServiceControlEvent::DeviceUnlocked), DesiredServiceState::Unchanged);
    }
}
