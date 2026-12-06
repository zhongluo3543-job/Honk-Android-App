# Honk Wi-Fi Supervisor

This small ARM64 Android helper reuses the main branch Wi-Fi observation strategy for the standalone Honk Only runtime.

- Reads `cmd wifi status` first.
- Resolves the Wi-Fi interface from the status output, `getprop wifi.interface`, `ip link`, and the default route.
- Falls back to `iw dev <iface> link`, `iwconfig`, and (when Android's Wi-Fi command is unavailable) interface IP state.
- Subscribes to the same route-netlink groups as main (link, IPv4/IPv6 address and route events), applies main-style event debounce, and falls back to two-second polling if netlink is unavailable.
- Runs independently of Honk Core, so it can start the Core when the matching Wi-Fi policy requests it.

## Settings

The helper reads the same JSON layout used by main's `boxctl service-control` at:

`/data/adb/honk-only/run/state/service_control.json`

Example:

```json
{
  "enabled": true,
  "wifi": {
    "enabled": true,
    "connectStart": {
      "enabled": true,
      "ssids": ["Home-WiFi"],
      "bssids": []
    },
    "connectStop": {
      "enabled": false,
      "ssids": [],
      "bssids": []
    },
    "disconnectStart": {
      "enabled": false,
      "ssids": [],
      "bssids": []
    },
    "disconnectStop": {
      "enabled": true,
      "ssids": [],
      "bssids": []
    }
  }
}
```

SSID and BSSID matching follows main's OR semantics. If both start and stop are enabled for the same event direction, stop takes priority. The helper manages only the Core at `/data/adb/honk-only/bin/honk-core`; it does not touch the legacy Honk4Magisk installation.
