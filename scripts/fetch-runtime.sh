#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
DEST="$ROOT/app/src/main/assets/runtime"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

VERSION="v1.0.13"
BASE="https://github.com/Wcoom/honk-android/releases/download/$VERSION"
CORE_SHA="59dec2d278614082d5fd58ca99a4a68f03d93741b9c0f404e6b8c37a923b0b48"
BOXCTL_SHA="563e7246a11973dcd8e918bcac89822504c716e8b7defc7b645fdf0e60a9002c"
CONFIG_SHA="bf1fd2b03d35b74efc5cc02a87d3aa5732aa7fd0a748e6bd73869d06de1dfc15"

curl --fail --location --show-error --silent --retry 3 --retry-delay 2 --connect-timeout 20 --max-time 300 "$BASE/honk-android-arm64" -o "$TMP/honk-core"
curl --fail --location --show-error --silent --retry 3 --retry-delay 2 --connect-timeout 20 --max-time 180 "$BASE/boxctl-android-arm64" -o "$TMP/boxctl"
curl --fail --location --show-error --silent --retry 3 --retry-delay 2 --connect-timeout 20 --max-time 60 "$BASE/config.example.dae" -o "$TMP/config.example.dae"

printf '%s  %s\n' "$CORE_SHA" "$TMP/honk-core" | sha256sum --check -
printf '%s  %s\n' "$BOXCTL_SHA" "$TMP/boxctl" | sha256sum --check -
printf '%s  %s\n' "$CONFIG_SHA" "$TMP/config.example.dae" | sha256sum --check -

READELF="${READELF:-readelf}"
command -v "$READELF" >/dev/null 2>&1 || { echo "readelf is required to verify the downloaded ARM64 binaries" >&2; exit 1; }
check_arm64_elf() {
  local binary="$1" header
  header="$("$READELF" -h "$binary")"
  grep -Eq 'Class:[[:space:]]+ELF64' <<<"$header"
  grep -Eq 'Machine:[[:space:]]+AArch64' <<<"$header"
}
check_arm64_elf "$TMP/honk-core" || { echo "honk-core is not an ELF64 AArch64 binary" >&2; exit 1; }
check_arm64_elf "$TMP/boxctl" || { echo "boxctl is not an ELF64 AArch64 binary" >&2; exit 1; }
test -s "$TMP/config.example.dae"

mkdir -p "$DEST"
install -m 0644 "$TMP/honk-core" "$DEST/honk-core.new"
install -m 0644 "$TMP/boxctl" "$DEST/boxctl.new"
install -m 0644 "$TMP/config.example.dae" "$DEST/config.example.dae.new"
mv -f "$DEST/honk-core.new" "$DEST/honk-core"
mv -f "$DEST/boxctl.new" "$DEST/boxctl"
mv -f "$DEST/config.example.dae.new" "$DEST/config.example.dae"

echo "Pinned Honk Android $VERSION runtime verified and staged"
