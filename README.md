# Honk Color

Android Honk client rebuilt from a clean repository.

- Application ID: `com.honk.color`
- UI: Kotlin + Jetpack Compose + Material 3
- Runtime target: Honk ARM64 core and companion service supervisor
- Service-control architecture: inspired by AsteriskBOX asteriskd lifecycle design; implementation is being developed specifically for Honk.

## Build

Requires JDK 17 and Gradle 8.13+.

```bash
gradle :app:assembleDebug
```

The first milestone establishes the Material 3 app shell. Core deployment, privileged service lifecycle, network monitoring, and live traffic telemetry are subsequent integration milestones. UI controls remain disabled until the real runtime adapter is connected.
