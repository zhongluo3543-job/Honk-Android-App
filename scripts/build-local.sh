#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"
git submodule update --init --recursive
mkdir -p app/src/main/assets/runtime
curl -fL --retry 3 --retry-delay 2 \
  https://github.com/Wcoom/honk-android/releases/download/v1.0.13/honk-android-arm64 \
  -o app/src/main/assets/runtime/honk-core
curl -fL --retry 3 --retry-delay 2 \
  https://github.com/Wcoom/honk-android/releases/download/v1.0.13/boxctl-android-arm64 \
  -o app/src/main/assets/runtime/boxctl
curl -fL --retry 3 --retry-delay 2 \
  https://github.com/Wcoom/honk-android/releases/download/v1.0.13/config.example.dae \
  -o app/src/main/assets/runtime/config.example.dae
echo "59dec2d278614082d5fd58ca99a4a68f03d93741b9c0f404e6b8c37a923b0b48  app/src/main/assets/runtime/honk-core" | sha256sum -c -
echo "563e7246a11973dcd8e918bcac89822504c716e8b7defc7b645fdf0e60a9002c  app/src/main/assets/runtime/boxctl" | sha256sum -c -
echo "bf1fd2b03d35b74efc5cc02a87d3aa5732aa7fd0a748e6bd73869d06de1dfc15  app/src/main/assets/runtime/config.example.dae" | sha256sum -c -
bash scripts/check-project.sh
gradle :app:assembleDebug --no-daemon
APK="app/build/outputs/apk/debug/app-debug.apk"
test -s "$APK"
mkdir -p dist
cp "$APK" dist/Honk-Color-1.0.0-arm64-debug.apk
sha256sum dist/Honk-Color-1.0.0-arm64-debug.apk | tee dist/SHA256SUMS.txt
