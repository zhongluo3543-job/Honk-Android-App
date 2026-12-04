# Honk Android App

Android Root App + daemon for the official [daeuniverse/honk](https://github.com/daeuniverse/honk) core.

> Engineering feasibility project. The first milestone is a reproducible ARM64 static-musl build and a working Root App/daemon control path. Traffic interception remains disabled until Android kernel/eBPF compatibility is validated.

## Architecture
- Android app: Kotlin + Jetpack Compose.
- Root daemon: Honk process lifecycle and network interface detection.
- Core: official upstream source, no source patches by default.
- Build provenance: exact upstream commit SHA and toolchain recorded by CI.

## Build
GitHub Actions → Build Android → Run workflow. CI builds upstream Honk for aarch64-unknown-linux-musl with eBPF support, the APK, and a root-payload ZIP. The static Linux binary is intended for Android's Linux kernel and avoids the Android/Bionic target-OS cfg mismatch.

A successful cross-build is not runtime validation.

## Safety defaults
- No iptables/nftables rules are installed.
- Android Private DNS is never modified.
- No traffic is intercepted in the initial milestone.
- Runtime data: /data/adb/honk-android-app.
- The sample config is a placeholder; install a valid upstream DAE config before starting the core.

## Upstream and license
Core source: https://github.com/daeuniverse/honk (GPL-3.0-only). See UPSTREAM.md.
