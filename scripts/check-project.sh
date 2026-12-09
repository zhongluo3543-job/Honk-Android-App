#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"

EXPECTED_UPSTREAM="02743802e1f11b477cdc80e59452c4239914fc98"
[[ "$EXPECTED_UPSTREAM" =~ ^[0-9a-f]{40}$ ]] || { echo "Invalid EXPECTED_UPSTREAM SHA" >&2; exit 1; }
for path in \
  app/src/main/AndroidManifest.xml \
  app/src/main/res/mipmap-anydpi-v26/ic_launcher.xml \
  app/src/main/res/mipmap-anydpi-v26/ic_launcher_round.xml \
  app/src/main/res/drawable/ic_launcher_foreground.xml \
  app/src/main/res/drawable/ic_launcher_background.xml \
  app/src/main/java/com/honk/color/MainActivity.kt \
  app/src/main/java/com/honk/color/RootRuntime.kt \
  app/src/main/java/com/honk/color/TrafficMonitor.kt \
  app/src/main/java/com/honk/color/DatabaseBootstrap.kt \
  app/src/main/java/com/honk/color/service/HonkServiceController.kt \
  docs/ARCHITECTURE.md docs/BUILD.md docs/TEST-MATRIX.md \
  scripts/fetch-runtime.sh scripts/build-runtime.sh scripts/verify-apk.sh \
  upstream/honk-android/skill/honk-android/SKILL.md \
  upstream/honk-android/config/config.example.dae \
  .github/workflows/android.yml .gitmodules; do
  test -f "$path" || { echo "Missing required file: $path" >&2; exit 1; }
done

UPSTREAM_URL="$(git -C upstream/honk-android remote get-url origin)"
case "$UPSTREAM_URL" in *zhongluo3543/honk-android.git) ;; *) echo "Unexpected Honk source remote: $UPSTREAM_URL" >&2; exit 1 ;; esac
ACTUAL_UPSTREAM="$(git -C upstream/honk-android rev-parse HEAD)"
test "$ACTUAL_UPSTREAM" = "$EXPECTED_UPSTREAM" || {
  echo "Unexpected upstream Honk source: $ACTUAL_UPSTREAM (expected $EXPECTED_UPSTREAM)" >&2
  exit 1
}

WORKFLOW=".github/workflows/android.yml"
grep -Fq 'workflow_dispatch:' "$WORKFLOW"
grep -Fq -- '--component llvm-tools' "$WORKFLOW"
grep -Fq 'input_fingerprint' upstream/honk-android/src/crates/honk-core/build.rs
grep -Fq 'Cargo.lock' upstream/honk-android/src/crates/honk-core/build.rs
if grep -Eq '^[[:space:]]+(push|pull_request):' "$WORKFLOW"; then
  echo "Automatic build trigger found; only workflow_dispatch is allowed" >&2
  exit 1
fi

grep -Fq 'applicationId = "com.honk.color"' app/build.gradle.kts
grep -Fq 'android:icon="@mipmap/ic_launcher"' app/src/main/AndroidManifest.xml
grep -Fq 'android:roundIcon="@mipmap/ic_launcher_round"' app/src/main/AndroidManifest.xml
grep -Fq 'mihomo_dns_forward" to "disable"' app/src/main/java/com/honk/color/DatabaseBootstrap.kt
grep -Fq 'network_control_enabled' app/src/main/java/com/honk/color/DatabaseBootstrap.kt
grep -Fq '90-honk-only.sh' app/src/main/java/com/honk/color/RootRuntime.kt
grep -Fq 'monitor status' app/src/main/java/com/honk/color/RootRuntime.kt
grep -Fq 'service status' app/src/main/java/com/honk/color/RootRuntime.kt
grep -Fq 'HONK_CORE_STATE=' app/src/main/java/com/honk/color/MainActivity.kt
! grep -Fq ' --config '\''$HOME/config.dae'\'' boot' app/src/main/java/com/honk/color/RootRuntime.kt
grep -Fq ' boot' app/src/main/java/com/honk/color/RootRuntime.kt
grep -Fq -- '--core honk --bin-path' app/src/main/java/com/honk/color/RootRuntime.kt
grep -Fq -- "--bin-path '\$BIN/honk'" app/src/main/java/com/honk/color/RootRuntime.kt
grep -Fq -- "--bin-path /data/adb/honk-only/bin/honk" app/src/main/java/com/honk/color/RootRuntime.kt
grep -Fq -- "--bin-path '\$bin/honk'" app/src/main/java/com/honk/color/DatabaseBootstrap.kt
if grep -R -n -E -- '--bin-path.*honk-core' app/src/main/java; then
  echo "boxctl must execute Honk through bin/honk so /proc identity checks match" >&2
  exit 1
fi
grep -Fq 'private fun q(value: String)' app/src/main/java/com/honk/color/RootRuntime.kt
grep -Fq 'DatabaseBootstrap.ensure(context, HOME, BIN)' app/src/main/java/com/honk/color/RootRuntime.kt
grep -Fq 'private const val DATA_DIR = HOME + "/honk/data"' app/src/main/java/com/honk/color/RootRuntime.kt
grep -Fq "normalizeDataDir()" app/src/main/java/com/honk/color/RootRuntime.kt
grep -Fq "ln -sfn honk-core '\$BIN/honk'" app/src/main/java/com/honk/color/RootRuntime.kt
grep -Fq "ln -sfn ../config.dae '\$HOME/honk/config.dae'" app/src/main/java/com/honk/color/RootRuntime.kt
grep -Fq "RUN_DIR='/data/adb/honk-only/run'" app/src/main/java/com/honk/color/RootRuntime.kt
grep -Fq 'config-check.XXXXXX' app/src/main/java/com/honk/color/RootRuntime.kt

grep -Fq 'Fake-IP IPv' app/src/main/java/com/honk/color/RootRuntime.kt
grep -Fq 'runtime_profile' app/src/main/java/com/honk/color/DatabaseBootstrap.kt
grep -Fq 'box.db.profile-init.bak' app/src/main/java/com/honk/color/DatabaseBootstrap.kt
grep -Fq ' down' app/src/main/java/com/honk/color/RootRuntime.kt
grep -Fq 'settings.javaScriptEnabled = true' app/src/main/java/com/honk/color/MainActivity.kt
grep -Fq 'http://127.0.0.1:9527/ui/' app/src/main/java/com/honk/color/MainActivity.kt
grep -Fq 'validateConfig(content: String)' app/src/main/java/com/honk/color/RootRuntime.kt
grep -Fq 'importConfigLauncher' app/src/main/java/com/honk/color/MainActivity.kt
grep -Fq '校检并保存' app/src/main/java/com/honk/color/MainActivity.kt
grep -Fq 'TrafficMonitor.stream(trafficConfig)' app/src/main/java/com/honk/color/MainActivity.kt
grep -Fq 'external_controller' app/src/main/java/com/honk/color/TrafficMonitor.kt

grep -Fq 'Wi-Fi 触发规则' app/src/main/java/com/honk/color/MainActivity.kt
grep -Fq '匹配的 Wi-Fi 断开时启动 · 连接时停止' app/src/main/java/com/honk/color/MainActivity.kt
grep -Fq '匹配的 Wi-Fi 断开时停止 · 连接时启动' app/src/main/java/com/honk/color/MainActivity.kt
grep -Fq 'disconnectStartConnectStop' app/src/main/java/com/honk/color/DatabaseBootstrap.kt
grep -Fq 'disconnectStopConnectStart' app/src/main/java/com/honk/color/DatabaseBootstrap.kt
grep -Fq 'previous_connected_wifi_snapshot' upstream/honk-android/boxproxy/boxctl/src/monitor/state.rs
grep -Fq 'switched_directly' upstream/honk-android/boxproxy/boxctl/src/monitor/watcher.rs
grep -Fq 'readLogs(source' app/src/main/java/com/honk/color/RootRuntime.kt
grep -Fq '在浏览器中打开 Doona' app/src/main/java/com/honk/color/MainActivity.kt
grep -Fq '手动启动' app/src/main/java/com/honk/color/MainActivity.kt
grep -Fq '手动停止' app/src/main/java/com/honk/color/MainActivity.kt
grep -Fq 'WifiTriggerRuleSettings' app/src/main/java/com/honk/color/DatabaseBootstrap.kt
grep -Fq 'wifi_rule_' app/src/main/java/com/honk/color/DatabaseBootstrap.kt
grep -Fq 'wifi_trigger_rules' upstream/honk-android/boxproxy/boxctl/src/config.rs
grep -Fq 'Stop always wins' upstream/honk-android/boxproxy/boxctl/src/monitor/policy.rs
grep -Fq 'restore_previous_wifi_identity' upstream/honk-android/boxproxy/boxctl/src/monitor/watcher.rs
grep -Fq 'previous_connected_wifi_snapshot' upstream/honk-android/boxproxy/boxctl/src/monitor/state.rs
grep -Fq 'wifi_identity_changed' upstream/honk-android/boxproxy/boxctl/src/monitor/watcher.rs
grep -Fq 'config.source_config_path.as_os_str()' upstream/honk-android/boxproxy/boxctl/src/monitor/watcher.rs
grep -Fq 'Honk start operation returned without a running core' upstream/honk-android/boxproxy/boxctl/src/monitor/policy.rs
grep -Fq 'monitor restart' app/src/main/java/com/honk/color/RootRuntime.kt
grep -Fq "raw.split(',', '\n', '\r')" app/src/main/java/com/honk/color/DatabaseBootstrap.kt
grep -Fq 'return values.joinToString("\n")' app/src/main/java/com/honk/color/DatabaseBootstrap.kt
grep -Fq 'joinToString("\n")' app/src/main/java/com/honk/color/RootRuntime.kt
if grep -R -n --exclude=check-project.sh 'honk-wifid' app/src/main/java .github/workflows scripts; then
  echo "Legacy honk-wifid binary reference found in the active app/build pipeline" >&2
  exit 1
fi

grep -Fq 'up ebpf' app/src/main/java/com/honk/color/RootRuntime.kt
grep -Fq 'record_manual_override_state' upstream/honk-android/boxproxy/boxctl/src/control.rs
grep -Fq 'record_manual_override_state' upstream/honk-android/boxproxy/boxctl/src/monitor.rs
bash -n scripts/check-project.sh scripts/fetch-runtime.sh scripts/build-runtime.sh scripts/verify-apk.sh scripts/build-local.sh
git diff --check
echo "Project structure and integration checks passed"
