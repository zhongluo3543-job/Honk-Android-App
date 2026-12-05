# Honk BoxProxy Service Control port

## Clean baseline
This branch is rebuilt from the current Wcoom/honk-android main branch.
Previous custom app skeletons, Honk4Magisk experiments, cellular-only
patches, and prior BoxProxy integration patches are intentionally not
carried forward.

## Target architecture
- Keep Wcoom BoxProxy Honk client, official honk-core, boxctl and Doona.
- Replace the old network-match-as-the-service-owner model with an
  AsteriskBOX-style Service Control manager.
- Keep network observation as an event source, not as the lifecycle
  owner.
- Keep the controller alive while honk-core is stopped.
- Route all start/stop/restart requests through one serialized
  lifecycle supervisor and query actual boxctl/core state before
  publishing UI state.
- Add independent Wi-Fi connect/disconnect, SSID/BSSID rules,
  schedule, screen lock/unlock, boot and recovery triggers where
  supported by Android and the BoxProxy host app.
- Do not import AsteriskBOX's sing-box/asteriskd runtime. Adapt its
  Service Control model to Wcoom's boxctl + official honk-core.

## Implemented in the current branch

- Persisted Service Control settings under `run/state/service_control.json`
  with atomic writes and save-time validation.
- The existing BoxProxy monitor worker now acts as the independent supervisor:
  it stays alive while Service Control is enabled even when honk-core is stopped.
- Wi-Fi observations are translated into Service Control events. The legacy
  Network Match start/stop policy has been removed from the monitor path.
- Schedule start/stop expressions are evaluated against local time by the
  supervisor, with one dispatch per matching minute and stop precedence if
  both expressions match simultaneously.
- Android screen-off and user-present broadcasts are bridged through the
  injected frontend SDK to `boxctl service-control event device-locked` and
  `device-unlocked`.
- A boot-completed receiver starts `boxctl monitor` without starting
  honk-core, so enabled Service Control policies can resume after reboot.
- The managed backend exposes authenticated settings, status and event APIs:
  `/api/v1/service-control/settings`, `/api/v1/service-control/status`,
  and `/api/v1/service-control/event`. These are ready for Doona UI wiring.
- Service Control event evaluation and settings writes share the same
  lifecycle operation lock; the core's actual process state is checked before
  start/stop operations.

## Remaining integration work

- Keyguard events also have a root-side fallback: the supervisor polls
  `dumpsys window policy` and `dumpsys trust` when keyguard rules are enabled.
  The parser recognizes common AOSP state fields; OEM-specific output still
  needs verification on the target device.
- Doona UI still needs native settings controls and state reconciliation.
- The current branch still needs a full ARM64 APK build and root-device
  verification. The build requires the matching original BoxProxy Honk v274
  base APK; a patched APK must not be used as the base.

## Porting constraints
AsteriskBOX's Kotlin/Compose implementation cannot be copied blindly
into Wcoom's obfuscated BoxProxy APK. First map its settings model,
validation, operation state and RootSupervisor lifecycle semantics;
then implement equivalent BoxProxy-facing controls and boxctl
operations with explicit tests. Do not claim a feature is ported
until both trigger handling and real core state have been verified.

## Validation gates
1. Upstream repository hygiene and Rust tests pass.
2. boxctl start/stop/status are serialized and idempotent.
3. Monitor/controller remains alive when honk-core is stopped.
4. Network, schedule and screen events do not race or cause duplicate
   starts/stops.
5. UI state is reconciled against actual honk-core PID and datapath.
6. ARM64 Android build succeeds and resulting APK is installable.
7. Root-device test verifies Wi-Fi direct/proxy behavior only as
   configured; Android Private DNS remains user-controlled.
