#!/bin/bash
# build-boxctl.sh - 交叉编译适配 honk 核心的 boxproxy 原生组件（boxctl / boxbpf / boxproxyd）到 Android (aarch64, musl 静态)
set -e
ROOT="$(cd "$(dirname "$0")" && pwd)"
TOOL="$ROOT/toolchain"

export PATH="$TOOL:$HOME/.cargo/bin:$PATH"
export CC_aarch64_unknown_linux_musl="$TOOL/aarch64-linux-musl-gcc"
export CXX_aarch64_unknown_linux_musl="$TOOL/aarch64-linux-musl-g++"
export AR_aarch64_unknown_linux_musl="${AR_aarch64_unknown_linux_musl:-/usr/bin/llvm-ar-18}"
export CARGO_TARGET_AARCH64_UNKNOWN_LINUX_MUSL_LINKER="$TOOL/zig-link"
export RUSTFLAGS="${RUSTFLAGS:-} --remap-path-prefix=$HOME=/build --remap-path-prefix=$ROOT=/src"

cd "$ROOT/boxproxy"
if [ "$#" -gt 0 ]; then
    cargo +1.99.1 build --release --target aarch64-unknown-linux-musl "$@"
else
    cargo +1.99.1 build --release --target aarch64-unknown-linux-musl -p boxctl -p boxbpf-rs -p boxproxyd
fi

REL_DIR="$ROOT/boxproxy/target/aarch64-unknown-linux-musl/release"
echo
echo "================ boxproxy Rust 组件构建完成 ================"
for bin in boxctl boxbpf boxproxyd; do
    if [ -f "$REL_DIR/$bin" ]; then
        ls -lh "$REL_DIR/$bin"
        file "$REL_DIR/$bin" 2>/dev/null || true
    fi
done
