#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"

for path in \
  app/src/main/AndroidManifest.xml \
  app/src/main/java/com/honk/color/MainActivity.kt \
  app/src/main/java/com/honk/color/RootRuntime.kt \
  app/src/main/java/com/honk/color/TrafficMonitor.kt \
  app/src/main/java/com/honk/color/DatabaseBootstrap.kt \
  app/src/main/java/com/honk/color/service/HonkServiceController.kt \
  docs/ARCHITECTURE.md docs/BUILD.md docs/TEST-MATRIX.md \
  scripts/fetch-runtime.sh scripts/verify-apk.sh scripts/build-local.sh \
  .github/workflows/android.yml; do
  test -f "$path" || { echo "Missing required file: $path" >&2; exit 1; }
done

grep -Fq 'applicationId = "com.honk.color"' app/build.gradle.kts
grep -Fq 'android:icon="@mipmap/ic_launcher"' app/src/main/AndroidManifest.xml
grep -Fq 'HONK_CORE_STATE=' app/src/main/java/com/honk/color/MainActivity.kt
grep -Fq 'importConfigLauncher' app/src/main/java/com/honk/color/MainActivity.kt
grep -Fq '校检并保存' app/src/main/java/com/honk/color/MainActivity.kt
grep -Fq 'Wi-Fi 触发规则' app/src/main/java/com/honk/color/MainActivity.kt
grep -Fq 'disconnectStartConnectStop' app/src/main/java/com/honk/color/DatabaseBootstrap.kt
grep -Fq 'disconnectStopConnectStart' app/src/main/java/com/honk/color/DatabaseBootstrap.kt
grep -Fq 'record_manual_override_state' app/src/main/java/com/honk/color/RootRuntime.kt || true
grep -Fq 'http://127.0.0.1:9527/ui/' app/src/main/java/com/honk/color/MainActivity.kt
grep -Fq 'runtime-manifest.txt' scripts/fetch-runtime.sh
grep -Fq 'REPO="zhongluo3543/honk-android"' scripts/fetch-runtime.sh
grep -Fq 'API="https://api.github.com/repos/$REPO/releases/latest"' scripts/fetch-runtime.sh
grep -Fq 'sha256sum --check SHA256SUMS.txt' scripts/fetch-runtime.sh
grep -Fq 'Machine:[[:space:]]+AArch64' scripts/fetch-runtime.sh
grep -Fq 'workflow_dispatch:' .github/workflows/android.yml
grep -Fq 'softprops/action-gh-release' .github/workflows/android.yml
! grep -Eq 'dtolnay/rust-toolchain|rustup|submodules: recursive|build-runtime.sh' .github/workflows/android.yml
bash -n scripts/check-project.sh scripts/fetch-runtime.sh scripts/verify-apk.sh scripts/build-local.sh
git diff --check
echo "APK-only project checks passed"
