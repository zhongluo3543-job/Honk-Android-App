#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"

for path in \
  app/src/main/AndroidManifest.xml \
  app/src/main/res/xml/network_security_config.xml \
  app/src/main/java/com/honk/color/ConfigText.kt \
  app/src/main/java/com/honk/color/MainActivity.kt \
  app/src/main/java/com/honk/color/StatusParser.kt \
  app/src/main/java/com/honk/color/ui/HonkTheme.kt \
  app/src/main/java/com/honk/color/ui/Components.kt \
  app/src/main/java/com/honk/color/ui/HomeScreen.kt \
  app/src/main/java/com/honk/color/ui/ServiceScreen.kt \
  app/src/main/java/com/honk/color/ui/ConfigScreen.kt \
  app/src/main/java/com/honk/color/ui/LogsScreen.kt \
  app/src/main/java/com/honk/color/ui/DiagnosticsScreen.kt \
  app/src/main/java/com/honk/color/ClashApi.kt \
  app/src/main/java/com/honk/color/Ipv6Guard.kt \
  app/src/main/java/com/honk/color/EnvironmentDoctor.kt \
  app/src/main/java/com/honk/color/ConfigHistory.kt \
  app/src/main/java/com/honk/color/WifiRules.kt \
  app/src/main/java/com/honk/color/HonkTileService.kt \
  app/src/main/java/com/honk/color/StatusNotificationService.kt \
  app/src/main/res/xml/shortcuts.xml \
  app/src/main/res/drawable/ic_honk_status.xml \
  app/src/main/java/com/honk/color/RuntimeImportManager.kt \
  app/src/main/java/com/honk/color/RootRuntime.kt \
  app/src/main/java/com/honk/color/TrafficMonitor.kt \
  app/src/main/java/com/honk/color/DatabaseBootstrap.kt \
  app/src/main/java/com/honk/color/service/HonkServiceController.kt \
  docs/ARCHITECTURE.md docs/BUILD.md docs/TEST-MATRIX.md \
  scripts/apply-android17-ui.py scripts/verify-apk.sh scripts/build-local.sh \
  .github/workflows/android.yml; do
  test -f "$path" || { echo "Missing required file: $path" >&2; exit 1; }
done

grep -Fq 'compileSdk = 37' app/build.gradle.kts
grep -Fq 'targetSdk = 37' app/build.gradle.kts
grep -Fq 'applicationId = "com.honk.color"' app/build.gradle.kts
grep -Fq 'getByName("release")' app/build.gradle.kts
grep -Fq 'id("com.android.application") version "9.1.1"' build.gradle.kts
grep -Fq 'org.jetbrains.kotlin.android") version "2.4.20"' build.gradle.kts
grep -Fq 'gradle-version: "9.3.1"' .github/workflows/android.yml
grep -Fq 'platforms;android-37' .github/workflows/android.yml
grep -Fq 'build-tools;37.0.0' .github/workflows/android.yml
grep -Fq 'assembleRelease' .github/workflows/android.yml
grep -Fq 'application-debuggable' scripts/verify-apk.sh
grep -Fq 'android:icon="@mipmap/ic_launcher"' app/src/main/AndroidManifest.xml
grep -Fq 'android:usesCleartextTraffic="false"' app/src/main/AndroidManifest.xml
grep -Fq 'networkSecurityConfig' app/src/main/AndroidManifest.xml
grep -Fq 'fun stripLegacyWebRtcGuard' app/src/main/java/com/honk/color/ConfigText.kt
grep -Fq 'topLevelOnly = true' app/src/main/java/com/honk/color/ConfigText.kt
grep -Fq 'ConfigText.stripLegacyWebRtcGuard' app/src/main/java/com/honk/color/RootRuntime.kt
grep -Fq '"config_write" to "false"' app/src/main/java/com/honk/color/RootRuntime.kt
grep -Fq 'config_write: false' app/src/main/java/com/honk/color/RootRuntime.kt
grep -Fq 'AUTO_WAN_RUNTIME_EXTRA' app/src/main/java/com/honk/color/ConfigText.kt
grep -Fq 'startup-config.dae' app/src/main/java/com/honk/color/RootRuntime.kt
! grep -Fq 'enforceWebRtcProtection' app/src/main/java/com/honk/color/RootRuntime.kt app/src/main/java/com/honk/color/ConfigText.kt
! grep -Fq 'isProtected' app/src/main/java/com/honk/color/RootRuntime.kt app/src/main/java/com/honk/color/ConfigText.kt
! grep -Fq 'l4proto(udp) && dport(3478' app/src/main/java/com/honk/color/ConfigText.kt app/src/main/java/com/honk/color/RootRuntime.kt
! grep -Fq 'WebRTC 守卫=' app/src/main/java/com/honk/color/RootRuntime.kt
grep -Fq 'for name in honk honk-core' app/src/main/java/com/honk/color/RootRuntime.kt
grep -Fq 'Proxy.NO_PROXY' app/src/main/java/com/honk/color/TrafficMonitor.kt
grep -Fq 'HONK_CORE_STATE=RUNNING' app/src/main/java/com/honk/color/RootRuntime.kt
grep -Fq 'HONK_CORE_STATE=' app/src/main/java/com/honk/color/StatusParser.kt
grep -Fq 'StatusParser.parse' app/src/main/java/com/honk/color/MainActivity.kt
grep -Fq 'fun parse(raw: String)' app/src/main/java/com/honk/color/StatusParser.kt
grep -Fq 'WIFI_COMPACT' app/src/main/java/com/honk/color/StatusParser.kt
grep -Fq 'importConfigLauncher' app/src/main/java/com/honk/color/MainActivity.kt
grep -Fq '校检并保存' app/src/main/java/com/honk/color/ui/ConfigScreen.kt
grep -Fq 'Wi-Fi 触发规则' app/src/main/java/com/honk/color/ui/ServiceScreen.kt
grep -Fq 'WindowInsets.safeDrawing' app/src/main/java/com/honk/color/MainActivity.kt
grep -Fq 'SnackbarHost(snackbarHostState)' app/src/main/java/com/honk/color/MainActivity.kt
grep -Fq 'showStopConfirmation' app/src/main/java/com/honk/color/MainActivity.kt
grep -Fq 'imePadding()' app/src/main/java/com/honk/color/ui/ConfigScreen.kt
grep -Fq '"restore" -> importBackupLauncher.launch' app/src/main/java/com/honk/color/MainActivity.kt
grep -Fq '"online_runtime" -> importLatestRuntime()' app/src/main/java/com/honk/color/MainActivity.kt
grep -Fq 'disconnectStartConnectStop' app/src/main/java/com/honk/color/DatabaseBootstrap.kt
grep -Fq 'disconnectStopConnectStart' app/src/main/java/com/honk/color/DatabaseBootstrap.kt
grep -Fq 'FilterChip(' app/src/main/java/com/honk/color/ui/LogsScreen.kt
grep -Fq 'onSourceChange(key)' app/src/main/java/com/honk/color/ui/LogsScreen.kt
grep -Fq 'savedWifiSettings' app/src/main/java/com/honk/color/MainActivity.kt
grep -Fq 'onDiscard' app/src/main/java/com/honk/color/ui/ServiceScreen.kt
grep -Fq 'RuntimeImportManager.importLatest' app/src/main/java/com/honk/color/MainActivity.kt
grep -Fq 'RuntimeImportManager.importLocalZip' app/src/main/java/com/honk/color/MainActivity.kt
grep -Fq 'SHA256SUMS.txt' app/src/main/java/com/honk/color/RuntimeImportManager.kt
grep -Fq 'machine == 183' app/src/main/java/com/honk/color/RuntimeImportManager.kt
grep -Fq 'private const val CORE_REPO = "Wcoom/honk-android"' app/src/main/java/com/honk/color/RuntimeImportManager.kt
grep -Fq 'private const val CONTROL_REPO = "zhongluo3543-job/honk-android"' app/src/main/java/com/honk/color/RuntimeImportManager.kt
grep -Fq 'mergeChecksums(' app/src/main/java/com/honk/color/RuntimeImportManager.kt
grep -Fq 'wifi_service_control=app_integrated_boxctl' app/src/main/java/com/honk/color/RuntimeImportManager.kt
grep -Fq 'python3 scripts/apply-android17-ui.py' .github/workflows/android.yml
grep -Fq 'workflow_dispatch:' .github/workflows/android.yml
grep -Fq "if: github.ref == 'refs/heads/apk-release-pipeline'" .github/workflows/android.yml
grep -Fq 'softprops/action-gh-release' .github/workflows/android.yml
! grep -Eq 'git push|git commit|ref: apk-release-pipeline' .github/workflows/android.yml
! grep -Eq 'fetch-runtime.sh|Core Release runtime|submodules: recursive|build-runtime.sh' .github/workflows/android.yml
! grep -Eq 'fetch-runtime.sh|runtime/honk-core|runtime/boxctl|runtime/boxbpf' scripts/verify-apk.sh
grep -Fq 'runs-on: ubuntu-latest' .github/workflows/android.yml
! grep -Fq 'runs-on: self-hosted' .github/workflows/android.yml
grep -Fq 'fun latestTags' app/src/main/java/com/honk/color/RuntimeImportManager.kt
grep -Fq 'fun select(' app/src/main/java/com/honk/color/ClashApi.kt
grep -Fq 'fun delayTest(' app/src/main/java/com/honk/color/ClashApi.kt
grep -Fq 'fun statusSelectedChain' app/src/main/java/com/honk/color/EnvironmentDoctor.kt
grep -Fq 'fun setEnabled(' app/src/main/java/com/honk/color/Ipv6Guard.kt
grep -Fq 'object ConfigHistory' app/src/main/java/com/honk/color/ConfigHistory.kt
grep -Fq 'object ConfigDiff' app/src/main/java/com/honk/color/ConfigHistory.kt
grep -Fq 'object WifiRuleMatcher' app/src/main/java/com/honk/color/WifiRules.kt
grep -Fq 'class HonkTileService' app/src/main/java/com/honk/color/HonkTileService.kt
grep -Fq 'class StatusNotificationService' app/src/main/java/com/honk/color/StatusNotificationService.kt
grep -Fq 'BIND_QUICK_SETTINGS_TILE' app/src/main/AndroidManifest.xml
grep -Fq 'android.app.shortcuts' app/src/main/AndroidManifest.xml
grep -Fq 'POST_NOTIFICATIONS' app/src/main/AndroidManifest.xml
grep -Fq 'private fun CodeEditor' app/src/main/java/com/honk/color/ui/ConfigScreen.kt
grep -Fq 'LOG_LEVELS' app/src/main/java/com/honk/color/ui/LogsScreen.kt
grep -Fq 'WifiRuleMatcher.evaluate' app/src/main/java/com/honk/color/ui/ServiceScreen.kt
grep -Fq 'DiagnosticsScreen(' app/src/main/java/com/honk/color/MainActivity.kt
grep -Fq 'CodeEditor(' app/src/main/java/com/honk/color/ui/ConfigScreen.kt
grep -Fq 'ConfigHistory.record' app/src/main/java/com/honk/color/MainActivity.kt
bash -n scripts/check-project.sh scripts/verify-apk.sh scripts/build-local.sh
python3 -m py_compile scripts/apply-android17-ui.py
git diff --check
echo "APK shell project checks passed"
