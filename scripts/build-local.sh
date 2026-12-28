#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"

python3 scripts/apply-android17-ui.py
bash scripts/check-project.sh
gradle --no-daemon --stacktrace :app:assembleDebug

APK="app/build/outputs/apk/debug/app-debug.apk"
ALLOW_DEBUG_APK=1 bash scripts/verify-apk.sh "$APK"
mkdir -p dist
cp "$APK" dist/Honk-Color-1.0.0-api37-debug.apk
sha256sum dist/Honk-Color-1.0.0-api37-debug.apk | tee dist/SHA256SUMS.txt
printf 'runtime_mode=post_install_import\ncore_repository=Wcoom/honk-android\nservice_control_repository=zhongluo3543-job/honk-android\n' > dist/RUNTIME-IMPORT.txt
echo "Build complete: $ROOT/dist/Honk-Color-1.0.0-api37-debug.apk"
