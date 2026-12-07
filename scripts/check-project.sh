#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"

EXPECTED_UPSTREAM="90a790a7c333708e168ac4e5c4b48628ee4f6317"
for path in \
  app/src/main/AndroidManifest.xml \
  app/src/main/java/com/honk/color/MainActivity.kt \
  app/src/main/java/com/honk/color/RootRuntime.kt \
  app/src/main/java/com/honk/color/service/HonkServiceController.kt \
  docs/ARCHITECTURE.md docs/BUILD.md docs/TEST-MATRIX.md \
  scripts/fetch-runtime.sh scripts/verify-apk.sh \
  upstream/honk-android/skill/honk-android/SKILL.md \
  upstream/honk-android/config/config.example.dae \
  .github/workflows/android.yml .gitmodules; do
  test -f "$path" || { echo "Missing required file: $path" >&2; exit 1; }
done

ACTUAL_UPSTREAM="$(git -C upstream/honk-android rev-parse HEAD)"
test "$ACTUAL_UPSTREAM" = "$EXPECTED_UPSTREAM" || {
  echo "Unexpected upstream Honk source: $ACTUAL_UPSTREAM (expected $EXPECTED_UPSTREAM)" >&2
  exit 1
}

WORKFLOW=".github/workflows/android.yml"
grep -Fq 'workflow_dispatch:' "$WORKFLOW"
if grep -Eq '^[[:space:]]+(push|pull_request):' "$WORKFLOW"; then
  echo "Automatic build trigger found; only workflow_dispatch is allowed" >&2
  exit 1
fi

grep -Fq 'applicationId = "com.honk.color"' app/build.gradle.kts
grep -Fq 'up ebpf' app/src/main/java/com/honk/color/RootRuntime.kt
grep -Fq -- '--core honk --bin-path' app/src/main/java/com/honk/color/RootRuntime.kt
grep -Fq 'private fun q(value: String)' app/src/main/java/com/honk/color/RootRuntime.kt
grep -Fq 'DatabaseBootstrap.ensure(context, HOME, BIN)' app/src/main/java/com/honk/color/RootRuntime.kt
grep -Fq 'runtime_profile' app/src/main/java/com/honk/color/DatabaseBootstrap.kt
grep -Fq 'box.db.profile-init.bak' app/src/main/java/com/honk/color/DatabaseBootstrap.kt
grep -Fq ' down' app/src/main/java/com/honk/color/RootRuntime.kt
grep -Fq 'settings.javaScriptEnabled = true' app/src/main/java/com/honk/color/MainActivity.kt
grep -Fq 'http://127.0.0.1:9527/ui/' app/src/main/java/com/honk/color/MainActivity.kt

if grep -Eiq 'SSID|BSSID|Wi.?Fi[[:space:]_-]*match|network.match' app/src/main/java; then
  echo "Removed Wi-Fi matching UI/logic has reappeared" >&2
  exit 1
fi
if grep -R -n --exclude=check-project.sh 'honk-wifid' app/src/main/java .github/workflows scripts; then
  echo "Legacy honk-wifid binary reference found in the active app/build pipeline" >&2
  exit 1
fi

bash -n scripts/check-project.sh scripts/fetch-runtime.sh scripts/verify-apk.sh scripts/build-local.sh
git diff --check
echo "Project structure and integration checks passed"
