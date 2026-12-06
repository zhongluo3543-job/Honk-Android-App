#!/usr/bin/env bash
# Rebuild the Wcoom BoxProxy Honk APK with current boxctl, Honk core and embedded Doona.
# Preserves its existing 9 backend Smali hooks and injects the build-matched Honk core asset.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")" && pwd)"
BP="$ROOT/boxproxy"
TOOL="$ROOT/toolchain"

BASE_URL="https://github.com/Wcoom/honk-android/releases/download/v1.0.13/BoxProxy-honk-arm64.apk"
BASE_APK="${BASE_APK:-$BP/upstream-apk/wcoom-v1.0.13.apk}"
APKTOOL_JAR="${APKTOOL_JAR:-$HOME/.config/craft-anything/engines/apktool/apktool.jar}"
R8_JAR="$BP/build/tools/r8.jar"
R8_URL="https://dl.google.com/dl/android/maven2/com/android/tools/r8/8.7.18/r8-8.7.18.jar"
UBER_SIGNER_JAR="$BP/build/tools/uber-apk-signer.jar"
UBER_SIGNER_URL="https://github.com/patrickfav/uber-apk-signer/releases/download/v1.3.0/uber-apk-signer-1.3.0.jar"

export JAVA_HOME="${JAVA_HOME:-/usr/lib/jvm/java-21-openjdk-amd64}"
export PATH="$JAVA_HOME/bin:$TOOL:$HOME/.cargo/bin:$PATH"

if [ ! -f "$BASE_APK" ]; then
    mkdir -p "$(dirname "$BASE_APK")"
    echo "[base] Downloading published Wcoom v1.0.13 BoxProxy Honk APK"
    curl -fL --retry 3 "$BASE_URL" -o "$BASE_APK"
fi
if [ ! -f "$APKTOOL_JAR" ]; then
    echo "ERROR: Apktool JAR not found: $APKTOOL_JAR" >&2
    exit 1
fi
if [ ! -x "$TOOL/zig-link" ]; then
    echo "ERROR: ARM64 musl toolchain wrapper missing: $TOOL/zig-link" >&2
    exit 1
fi

echo "=== [1/7] Build current ARM64 Rust backend ==="
export CC_aarch64_unknown_linux_musl="$TOOL/aarch64-linux-musl-gcc"
export CXX_aarch64_unknown_linux_musl="$TOOL/aarch64-linux-musl-g++"
export AR_aarch64_unknown_linux_musl="${AR_aarch64_unknown_linux_musl:-/usr/bin/llvm-ar-18}"
export CARGO_TARGET_AARCH64_UNKNOWN_LINUX_MUSL_LINKER="$TOOL/zig-link"
export RUSTFLAGS="--remap-path-prefix=$HOME=/build --remap-path-prefix=$ROOT=/src"
(
    cd "$BP"
    cargo +1.99.1 build --release --target aarch64-unknown-linux-musl -p boxbpf-rs -p boxctl -p boxproxyd
)
REL_DIR="$BP/target/aarch64-unknown-linux-musl/release"
for bin in boxbpf boxctl boxproxyd; do
    test -s "$REL_DIR/$bin" || { echo "ERROR: missing $bin" >&2; exit 1; }
    file "$REL_DIR/$bin"
done

echo "=== [2/7] Build official Honk core with the patched Doona UI embedded ==="
command -v node >/dev/null 2>&1 || { echo "ERROR: Node.js is required to build Doona" >&2; exit 1; }
command -v pnpm >/dev/null 2>&1 || { echo "ERROR: pnpm is required to build Doona" >&2; exit 1; }
ZIG_LIB="${ZIG_LIB:-/usr/lib/zig0.16/lib}"
test -d "$ZIG_LIB" || { echo "ERROR: Zig 0.16 libc headers not found: $ZIG_LIB" >&2; exit 1; }
test -x "$TOOL/aarch64-linux-musl-gcc" || { echo "ERROR: ARM64 musl C compiler wrapper missing" >&2; exit 1; }
test -x "$TOOL/aarch64-linux-musl-g++" || { echo "ERROR: ARM64 musl C++ compiler wrapper missing" >&2; exit 1; }
test -x /usr/bin/llvm-ar-18 || { echo "ERROR: llvm-ar-18 is required" >&2; exit 1; }
# The linker wrapper resolves static runtime archives from the repository root lib/.
for lib in libc++.a libc++abi.a libubsan_rt.a libcompiler_rt.a; do
    test -s "$ROOT/lib/$lib" || { echo "ERROR: missing $ROOT/lib/$lib" >&2; exit 1; }
done
rustup target add --toolchain 1.100.0 aarch64-unknown-linux-musl
env -u RUSTFLAGS RUSTUP_TOOLCHAIN=1.100.0 REBUILD_WEBUI=1 ZIG_LIB="$ZIG_LIB" bash "$ROOT/build.sh"
HONK_CORE="$ROOT/src/target/aarch64-unknown-linux-musl/release/honk-core"
test -s "$HONK_CORE" || { echo "ERROR: Honk core build did not produce $HONK_CORE" >&2; exit 1; }
file "$HONK_CORE"

echo "=== [3/7] Compile complete frontend SDK into replacement classes2.dex ==="
mkdir -p "$BP/build/tools" "$BP/build/sdk-stubs" "$BP/build/sdk-classes" "$BP/build/sdk-dex"
[ -f "$R8_JAR" ] || curl -fL --retry 3 "$R8_URL" -o "$R8_JAR"
rm -rf "$BP/build/sdk-stubs"/* "$BP/build/sdk-classes"/* "$BP/build/sdk-dex"/*
javac --release 8 -Xlint:-options -d "$BP/build/sdk-stubs" $(find "$BP/frontend-sdk/stubs" -name '*.java')
javac --release 8 -Xlint:-options -cp "$BP/build/sdk-stubs" -d "$BP/build/sdk-classes" "$BP"/frontend-sdk/src/com/box/rust/*.java
java -cp "$R8_JAR" com.android.tools.r8.D8 --min-api 29 --output "$BP/build/sdk-dex" "$BP"/build/sdk-classes/com/box/rust/*.class
SDK_DEX="$BP/build/sdk-dex/classes.dex"
test -s "$SDK_DEX" || { echo "ERROR: D8 did not produce SDK classes.dex" >&2; exit 1; }

echo "=== [4/7] Decode Wcoom APK and apply Service Control-only manifest patch ==="
WORK="$BP/build/incremental-apktool-work"
rm -rf "$WORK"
java -jar "$APKTOOL_JAR" d -f -o "$WORK" "$BASE_APK"
python3 "$BP/scripts/patch-boxproxy-honk.py" --service-control-only "$WORK"

echo "=== [5/7] Replace backend binaries and install the rebuilt Honk core asset ==="
mkdir -p "$WORK/assets/boxctl/arm64-v8a" "$WORK/lib/arm64-v8a"
cp -f "$REL_DIR/boxctl" "$WORK/assets/boxctl/arm64-v8a/boxctl"
cp -f "$REL_DIR/boxbpf" "$WORK/assets/boxctl/arm64-v8a/boxbpf"
cp -f "$HONK_CORE" "$WORK/assets/boxctl/arm64-v8a/honk"
sha256sum "$HONK_CORE" | awk '{print $1}' > "$WORK/assets/boxctl/arm64-v8a/honk.sha256"
rm -f "$WORK/assets/boxctl/arm64-v8a/boxproxyd"
cp -f "$REL_DIR/boxproxyd" "$WORK/lib/arm64-v8a/libboxproxyd.so"

echo "=== [6/7] Rebuild and replace only classes2.dex ==="
mkdir -p "$BP/dist"
UNSIGNED="$BP/build/incremental-unsigned.apk"
ALIGNED="$BP/build/incremental-aligned.apk"
FINAL_APK="${OUTPUT_APK:-$BP/dist/BoxProxy-honk-service-control-arm64.apk}"
rm -f "$UNSIGNED" "$ALIGNED" "$FINAL_APK" "${FINAL_APK}.idsig"
java -jar "$APKTOOL_JAR" b -o "$UNSIGNED" "$WORK"
python3 - "$UNSIGNED" "$SDK_DEX" <<'PYEOF'
import os, sys, zipfile
apk_path, dex_path = sys.argv[1:3]
tmp_path = apk_path + ".repacked"
with zipfile.ZipFile(apk_path, "r") as src:
    names = src.namelist()
    if "classes2.dex" not in names:
        raise SystemExit("ERROR: Wcoom base APK has no classes2.dex; refusing unsafe DEX layout")
    with zipfile.ZipFile(tmp_path, "w") as dst:
        for info in src.infolist():
            if info.filename == "classes2.dex":
                continue
            dst.writestr(info, src.read(info.filename))
        dst.write(dex_path, "classes2.dex", compress_type=zipfile.ZIP_STORED)
os.replace(tmp_path, apk_path)
print("[pack] Replaced existing classes2.dex with complete current RustBackendClient + Service Control SDK")
PYEOF
zipalign -f -p 4 "$UNSIGNED" "$ALIGNED"

if [ -n "${KEYSTORE_PATH:-}" ]; then
    apksigner sign --ks "$KEYSTORE_PATH" --ks-key-alias "${KEY_ALIAS:?KEY_ALIAS required}" \
        --ks-pass "pass:${KEY_PASS:?KEY_PASS required}" --key-pass "pass:$KEY_PASS" \
        --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true \
        --out "$FINAL_APK" "$ALIGNED"
else
    [ -f "$UBER_SIGNER_JAR" ] || curl -fL --retry 3 "$UBER_SIGNER_URL" -o "$UBER_SIGNER_JAR"
    cp -f "$ALIGNED" "$FINAL_APK"
    java -jar "$UBER_SIGNER_JAR" --apks "$FINAL_APK" --allowResign --overwrite --skipZipAlign
    rm -f "${FINAL_APK}.idsig"
fi

echo "=== [7/7] Verify APK ==="
apksigner verify --verbose --print-certs "$FINAL_APK"
BADGING="$(aapt dump badging "$FINAL_APK")"
grep -q "package: name=\x27com.boxproxy.honk.only\x27" <<< "$BADGING" || { echo "ERROR: final APK package ID is not com.boxproxy.honk.only" >&2; exit 1; }
python3 - "$FINAL_APK" <<'PYEOF'
import sys, zipfile
p = sys.argv[1]
with zipfile.ZipFile(p) as z:
    names = z.namelist()
    assert "classes2.dex" in names, "classes2.dex missing"
    assert "lib/arm64-v8a/libboxproxyd.so" in names, "managed backend missing"
    assert "assets/boxctl/arm64-v8a/boxctl" in names, "boxctl missing"
    assert "assets/boxctl/arm64-v8a/honk" in names, "rebuilt Honk core missing"
    assert "assets/boxctl/arm64-v8a/honk.sha256" in names, "Honk core digest marker missing"
    digest = z.read("assets/boxctl/arm64-v8a/honk.sha256").decode().strip()
    assert len(digest) == 64, "Honk core digest marker invalid"
    dex = z.read("classes2.dex")
    for marker in (b"ServiceControlBootReceiver", b"ServiceControlReceiver", b"ensureServiceControlSupervisor", b"installBundledHonkCore"):
        assert marker in dex, "SDK marker missing: " + marker.decode()
print("[verify] DEX, boxproxyd, bundled Honk core and Service Control SDK payloads present")
PYEOF
sha256sum "$FINAL_APK"
ls -lh "$FINAL_APK"
echo "BUILD SUCCESS: $FINAL_APK"
