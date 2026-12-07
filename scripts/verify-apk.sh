#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
APK="${1:-$ROOT/app/build/outputs/apk/debug/app-debug.apk}"
SDK_ROOT="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
BUILD_TOOLS="36.0.0"

test -s "$APK" || { echo "APK not found or empty: $APK" >&2; exit 1; }
test -n "$SDK_ROOT" || { echo "ANDROID_HOME / ANDROID_SDK_ROOT is not set" >&2; exit 1; }
TOOLS="$SDK_ROOT/build-tools/$BUILD_TOOLS"
AAPT="$TOOLS/aapt"
ZIPALIGN="$TOOLS/zipalign"
APKSIGNER="$TOOLS/apksigner"
for tool in "$AAPT" "$ZIPALIGN" "$APKSIGNER" unzip sha256sum readelf; do
  command -v "$tool" >/dev/null 2>&1 || test -x "$tool" || {
    echo "Required APK verification tool is missing: $tool" >&2
    exit 1
  }
done

"$AAPT" dump badging "$APK" | grep -Fq "package: name='com.honk.color'" || {
  echo "APK applicationId is not com.honk.color" >&2; exit 1;
}

TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
unzip -p "$APK" assets/runtime/honk-core > "$TMP/honk-core"
unzip -p "$APK" assets/runtime/boxctl > "$TMP/boxctl"
unzip -p "$APK" assets/runtime/config.example.dae > "$TMP/config.example.dae"

printf '%s  %s\n' \
  "59dec2d278614082d5fd58ca99a4a68f03d93741b9c0f404e6b8c37a923b0b48" "$TMP/honk-core" | sha256sum --check -
printf '%s  %s\n' \
  "563e7246a11973dcd8e918bcac89822504c716e8b7defc7b645fdf0e60a9002c" "$TMP/boxctl" | sha256sum --check -
printf '%s  %s\n' \
  "bf1fd2b03d35b74efc5cc02a87d3aa5732aa7fd0a748e6bd73869d06de1dfc15" "$TMP/config.example.dae" | sha256sum --check -

check_arm64_elf() {
  local binary="$1" header
  header="$(readelf -h "$binary")"
  grep -Eq 'Class:[[:space:]]+ELF64' <<<"$header"
  grep -Eq 'Machine:[[:space:]]+AArch64' <<<"$header"
}
check_arm64_elf "$TMP/honk-core"
check_arm64_elf "$TMP/boxctl"

"$ZIPALIGN" -c -v 4 "$APK"
"$APKSIGNER" verify --verbose "$APK"
echo "APK verification passed: $APK"
