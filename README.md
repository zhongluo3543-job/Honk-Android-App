# Honk Color Android

- Application ID: `com.honk.color`
- Bundled runtime: Honk Android ARM64 `v1.0.13` and matching `boxctl`
- Runtime home: `/data/adb/honk-only`
- Embedded Doona panel: `http://127.0.0.1:9527/ui/`
- Build output: `app/build/outputs/apk/debug/app-debug.apk`

## Build

Run the workflow manually from GitHub Actions using **Run workflow**. The workflow downloads the pinned upstream ARM64 runtime, verifies SHA-256, embeds both executables and the sanitized sample config into the APK, and builds the installable debug APK. Pushes and commits do not trigger a build. No separate core APK or manual core installation is required.

## First launch

1. Grant Root access to Honk.
2. The app installs the bundled `honk-core` and `boxctl` into `/data/adb/honk-only/bin`.
3. Existing `/data/adb/honk-only/config.dae` is preserved. If absent, the sanitized example is installed; replace example nodes/subscriptions before starting.
4. Start/stop uses the bundled `boxctl` lifecycle commands. The Doona tab opens the core's embedded native UI.

The app does not implement an independent Wi-Fi matching UI. Network/service policy remains in the Honk runtime and Doona management plane.
