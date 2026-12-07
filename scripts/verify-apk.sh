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
for asset in honk-core boxctl boxbpf config.example.dae SHA256SUMS; do
  unzip -p "$APK" "assets/runtime/$asset" > "$TMP/$asset"
  test -s "$TMP/$asset" || { echo "APK runtime asset missing: $asset" >&2; exit 1; }
done
(cd "$TMP" && sha256sum --check SHA256SUMS)

check_arm64_elf() {
  local binary="$1" header
  header="$(readelf -h "$binary")"
  grep -Eq 'Class:[[:space:]]+ELF64' <<<"$header"
  grep -Eq 'Machine:[[:space:]]+AArch64' <<<"$header"
}
check_arm64_elf "$TMP/honk-core"
check_arm64_elf "$TMP/boxctl"
check_arm64_elf "$TMP/boxbpf"

"$ZIPALIGN" -c -v 4 "$APK"
"$APKSIGNER" verify --verbose "$APK"
echo "APK verification passed: $APK"
