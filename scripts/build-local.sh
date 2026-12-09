#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"

bash scripts/check-project.sh
bash scripts/fetch-runtime.sh
gradle --no-daemon --stacktrace :app:assembleDebug

APK="app/build/outputs/apk/debug/app-debug.apk"
bash scripts/verify-apk.sh "$APK"
mkdir -p dist
cp "$APK" dist/Honk-Color-1.0.0-arm64-debug.apk
sha256sum dist/Honk-Color-1.0.0-arm64-debug.apk | tee dist/SHA256SUMS.txt
cp app/src/main/assets/runtime/runtime-manifest.txt dist/CORE-RUNTIME.txt
echo "Build complete: $ROOT/dist/Honk-Color-1.0.0-arm64-debug.apk"
