#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
FORK="$ROOT/upstream/honk-android"

test -x "$FORK/build-boxctl.sh"
test -x "$FORK/build.sh"

echo "=== Build boxctl and boxbpf from maintained Fork ==="
(cd "$FORK" && bash build-boxctl.sh)

echo "=== Build Honk Core with embedded Doona UI ==="
(cd "$FORK" && env -u RUSTFLAGS RUSTUP_TOOLCHAIN=1.100.0 REBUILD_WEBUI=1 bash build.sh)

echo "=== Stage and verify runtime assets ==="
bash "$ROOT/scripts/fetch-runtime.sh"
