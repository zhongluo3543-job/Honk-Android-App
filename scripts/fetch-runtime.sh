#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
FORK="$ROOT/upstream/honk-android"
DEST="$ROOT/app/src/main/assets/runtime"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

CORE="$FORK/src/target/aarch64-unknown-linux-musl/release/honk-core"
BOXCTL="$FORK/boxproxy/target/aarch64-unknown-linux-musl/release/boxctl"
BOXBPF="$FORK/boxproxy/target/aarch64-unknown-linux-musl/release/boxbpf"
CONFIG="$FORK/config/config.example.dae"

for file in "$CORE" "$BOXCTL" "$BOXBPF" "$CONFIG"; do
  test -s "$file" || { echo "Missing source-built runtime: $file (run scripts/build-runtime.sh first)" >&2; exit 1; }
done

for binary in "$CORE" "$BOXCTL" "$BOXBPF"; do
  header="$(readelf -h "$binary")"
  grep -Eq 'Class:[[:space:]]+ELF64' <<<"$header"
  grep -Eq 'Machine:[[:space:]]+AArch64' <<<"$header"
done

install -m 0755 "$CORE" "$TMP/honk-core"
install -m 0755 "$BOXCTL" "$TMP/boxctl"
install -m 0755 "$BOXBPF" "$TMP/boxbpf"
install -m 0644 "$CONFIG" "$TMP/config.example.dae"
(cd "$TMP" && sha256sum honk-core boxctl boxbpf config.example.dae > SHA256SUMS)

mkdir -p "$(dirname "$DEST")"
NEXT="$DEST.new"
rm -rf "$NEXT"
mkdir -p "$NEXT"
cp -a "$TMP/." "$NEXT/"
rm -rf "$DEST.old"
if [ -d "$DEST" ]; then mv "$DEST" "$DEST.old"; fi
mv "$NEXT" "$DEST"
rm -rf "$DEST.old"

echo "Source-built Honk Core + boxctl + boxbpf staged from $(git -C "$FORK" rev-parse --short HEAD)"
