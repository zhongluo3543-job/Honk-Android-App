#!/usr/bin/env bash
set -euo pipefail
test -f app/src/main/AndroidManifest.xml
test -f app/src/main/java/com/honk/color/MainActivity.kt
test -f app/src/main/java/com/honk/color/RootRuntime.kt
test -f app/src/main/java/com/honk/color/service/HonkServiceController.kt
test -f docs/ARCHITECTURE.md
test -f docs/BUILD.md
test -f docs/TEST-MATRIX.md
test -f upstream/honk-android/skill/honk-android/SKILL.md
test -f .github/workflows/android.yml
test -f .gitmodules
grep -q 'workflow_dispatch:' .github/workflows/android.yml
if grep -Eq '^  push:|^  pull_request:' .github/workflows/android.yml; then
  echo "Automatic build trigger found; only workflow_dispatch is allowed" >&2
  exit 1
fi
grep -q 'applicationId = "com.honk.color"' app/build.gradle.kts
grep -q 'up ebpf' app/src/main/java/com/honk/color/RootRuntime.kt
grep -q ' down' app/src/main/java/com/honk/color/RootRuntime.kt
if grep -Eqi 'SSID matching|BSSID matching|Wi.?Fi match' app/src/main/java/com/honk/color/MainActivity.kt; then
  echo "Wi-Fi matching UI text found" >&2
  exit 1
fi
echo "Project structure checks passed"
