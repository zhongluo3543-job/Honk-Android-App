#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"

for path in \
  app/src/main/AndroidManifest.xml \
  app/src/main/java/com/honk/color/MainActivity.kt \
  app/src/main/java/com/honk/color/RuntimeImportManager.kt \
  app/src/main/java/com/honk/color/RootRuntime.kt \
  app/src/main/java/com/honk/color/TrafficMonitor.kt \
  app/src/main/java/com/honk/color/DatabaseBootstrap.kt \
  app/src/main/java/com/honk/color/service/HonkServiceController.kt \
  docs/ARCHITECTURE.md docs/BUILD.md docs/TEST-MATRIX.md \
  scripts/verify-apk.sh scripts/build-local.sh \
  .github/workflows/android.yml; do
  test -f "$path" || { echo "Missing required file: $path" >&2; exit 1; }
done

grep -Fq 'compileSdk = 37' app/build.gradle.kts
grep -Fq 'targetSdk = 37' app/build.gradle.kts
grep -Fq 'applicationId = "com.honk.color"' app/build.gradle.kts
grep -Fq 'getByName("release")' app/build.gradle.kts
grep -Fq 'platforms;android-37' .github/workflows/android.yml
grep -Fq 'build-tools;37.0.0' .github/workflows/android.yml
grep -Fq 'assembleRelease' .github/workflows/android.yml
grep -Fq 'application-debuggable' scripts/verify-apk.sh
grep -Fq 'android:icon="@mipmap/ic_launcher"' app/src/main/AndroidManifest.xml
grep -Fq 'HONK_CORE_STATE=' app/src/main/java/com/honk/color/MainActivity.kt
grep -Fq 'importConfigLauncher' app/src/main/java/com/honk/color/MainActivity.kt
grep -Fq '校检并保存' app/src/main/java/com/honk/color/MainActivity.kt
grep -Fq 'Wi-Fi 触发规则' app/src/main/java/com/honk/color/MainActivity.kt
grep -Fq 'disconnectStartConnectStop' app/src/main/java/com/honk/color/DatabaseBootstrap.kt
grep -Fq 'disconnectStopConnectStart' app/src/main/java/com/honk/color/DatabaseBootstrap.kt
grep -Fq 'onSourceChange(key); menuExpanded = false' app/src/main/java/com/honk/color/MainActivity.kt
grep -Fq 'RuntimeImportManager.importLatest' app/src/main/java/com/honk/color/MainActivity.kt
grep -Fq 'RuntimeImportManager.importLocalZip' app/src/main/java/com/honk/color/MainActivity.kt
grep -Fq 'SHA256SUMS.txt' app/src/main/java/com/honk/color/RuntimeImportManager.kt
grep -Fq 'machine == 183' app/src/main/java/com/honk/color/RuntimeImportManager.kt
grep -Fq 'workflow_dispatch:' .github/workflows/android.yml
grep -Fq 'softprops/action-gh-release' .github/workflows/android.yml
! grep -Eq 'fetch-runtime.sh|Core Release runtime|submodules: recursive|build-runtime.sh' .github/workflows/android.yml
! grep -Eq 'fetch-runtime.sh|runtime/honk-core|runtime/boxctl|runtime/boxbpf' scripts/verify-apk.sh
bash -n scripts/check-project.sh scripts/verify-apk.sh scripts/build-local.sh
git diff --check
echo "APK shell project checks passed"
