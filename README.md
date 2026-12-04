# Honk Android App

Android Root App + daemon for the official [daeuniverse/honk](https://github.com/daeuniverse/honk) core.

> Early engineering scaffold. First milestone: reproducible ARM64 Android build and working Root App/daemon control path. Traffic interception remains disabled until Android kernel/eBPF compatibility is validated.

## Architecture
- Android app: Kotlin + Jetpack Compose.
- Root daemon: Honk process lifecycle and network interface detection.
- Core: official upstream source, no source patches by default.
- Build provenance: upstream commit SHA and toolchain recorded by CI.

## Build
GitHub Actions → Build Android → Run workflow. CI builds honk-core for aarch64-linux-android with eBPF support, the APK, and a daemon/core bundle.

A successful cross-build is not runtime validation.

## Safety defaults
- No iptables/nftables rules are installed.
- Android Private DNS is never modified.
- No traffic is intercepted in the initial milestone.
- Runtime data: /data/adb/honk-android-app.

## Upstream and license
Core source: https://github.com/daeuniverse/honk (GPL-3.0-only). See UPSTREAM.md.
