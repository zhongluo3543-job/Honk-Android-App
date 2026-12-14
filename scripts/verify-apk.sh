#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
APK="${1:-$ROOT/app/build/outputs/apk/release/app-release.apk}"
SDK_ROOT="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
BUILD_TOOLS="${ANDROID_BUILD_TOOLS_VERSION:-37.0.0}"

test -s "$APK" || { echo "APK not found or empty: $APK" >&2; exit 1; }
test -n "$SDK_ROOT" || { echo "ANDROID_HOME / ANDROID_SDK_ROOT is not set" >&2; exit 1; }
TOOLS="$SDK_ROOT/build-tools/$BUILD_TOOLS"
AAPT="$TOOLS/aapt"
ZIPALIGN="$TOOLS/zipalign"
APKSIGNER="$TOOLS/apksigner"
for tool in "$AAPT" "$ZIPALIGN" "$APKSIGNER"; do
  test -x "$tool" || { echo "Required APK verification tool is missing: $tool" >&2; exit 1; }
done

BADGING="$("$AAPT" dump badging "$APK")"
grep -Fq "package: name='com.honk.color'" <<<"$BADGING" || {
  echo "APK applicationId is not com.honk.color" >&2; exit 1;
}
if grep -Fq "application-debuggable" <<<"$BADGING" && [ "${ALLOW_DEBUG_APK:-0}" != "1" ]; then
  echo "Refusing to publish a debuggable APK; CI must build the release variant" >&2
  exit 1
fi
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
unzip -l "$APK" > "$TMP/entries.txt"
if grep -Eq 'assets/runtime/(honk-core|boxctl|boxbpf)$' "$TMP/entries.txt"; then
  echo "Shell APK unexpectedly contains Core runtime binaries" >&2
  exit 1
fi
"$ZIPALIGN" -c -v 4 "$APK"
"$APKSIGNER" verify --verbose "$APK"
echo "Shell APK verification passed (no embedded Core runtime): $APK"
