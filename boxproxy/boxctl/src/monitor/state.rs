use super::*;

pub(super) fn save_wifi_state(config: &Config, observation: &WifiObservation) -> Result<()> {
    let path = config.paths.state.join("last_wifi_state");
    crate::atomic_file::write_atomic(&path, wifi_state_key(observation).as_bytes(), None)
        .map_err(|err| format!("save Wi-Fi state {} failed: {err}", path.display()))
}

pub(super) fn wifi_connection_state_matches(config: &Config, observation: &WifiObservation) -> bool {
    fs::read_to_string(config.paths.state.join("last_wifi_state"))
        .ok()
        .map(|value| {
            let previous = value.trim().split("|ip=").next().unwrap_or_default();
            let current = wifi_state_key(observation).split("|ip=").next().unwrap_or_default().to_owned();
            previous == current
        })
        .unwrap_or(false)
}

pub(super) fn wifi_state_key(observation: &WifiObservation) -> String {
    format!(
        "connected={}|ssid={}|bssid={}|iface={}|ip={}",
        observation.connected,
        observation.ssid,
        observation.bssid,
        observation.iface,
        observation.ip.as_deref().unwrap_or("")
    )
}

