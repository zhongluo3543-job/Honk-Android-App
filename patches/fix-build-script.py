#!/usr/bin/env python3
"""Make the pinned upstream APK build script safe for the verified pre-patched base."""
from pathlib import Path
import re

root = Path(__file__).resolve().parents[1]
build = root / "boxproxy-upstream/build-boxproxy-apk.sh"
s = build.read_text(encoding="utf-8")

def once(old: str, new: str, label: str) -> None:
    global s
    n = s.count(old)
    if n != 1:
        raise SystemExit(f"{label}: expected one anchor, found {n}")
    s = s.replace(old, new, 1)

once(
    'python3 "$BP/scripts/patch-boxproxy-honk.py" "$WORK"\n',
    'if [ "\${BASE_APK_PREPATCHED:-0}" = "1" ]; then\n'
    '    echo "[patch] Using verified pre-patched Honk APK; skipping duplicate Smali hooks"\n'
    'else\n'
    '    python3 "$BP/scripts/patch-boxproxy-honk.py" "$WORK"\n'
    'fi\n'
    'python3 "$ROOT/../scripts/rename-package.py" "$WORK"\n',
    "pre-patched Smali hooks and independent package identity",
)

sdk_pattern = re.compile(
    r'mkdir -p "\$BP/build/tools" "\$BP/build/sdk-stubs" "\$BP/build/sdk-classes" "\$BP/build/sdk-dex"\n'
    r'.*?ls -lh "\$BP/build/sdk-dex/classes\.dex"',
    re.S,
)
sdk_replacement = '''if [ "\${BASE_APK_PREPATCHED:-0}" != "1" ]; then
    mkdir -p "$BP/build/tools" "$BP/build/sdk-stubs" "$BP/build/sdk-classes" "$BP/build/sdk-dex"
    if [ ! -f "$R8_JAR" ]; then
        curl -fsSL "$R8_URL" -o "$R8_JAR"
    fi
    rm -rf "$BP/build/sdk-stubs"/* "$BP/build/sdk-classes"/* "$BP/build/sdk-dex"/*
    javac --release 8 -Xlint:-options -d "$BP/build/sdk-stubs" $(find "$BP/frontend-sdk/stubs" -name "*.java")
    javac --release 8 -Xlint:-options -cp "$BP/build/sdk-stubs" -d "$BP/build/sdk-classes" "$BP"/frontend-sdk/src/com/box/rust/*.java
    java -cp "$R8_JAR" com.android.tools.r8.D8 \\
        --min-api 29 \\
        --output "$BP/build/sdk-dex" \\
        "$BP"/build/sdk-classes/com/box/rust/*.class
    ls -lh "$BP/build/sdk-dex/classes.dex"
else
    echo "[sdk] Keeping RustBackendClient classes2.dex from verified pre-patched base APK"
fi'''
s, n = sdk_pattern.subn(sdk_replacement, s, count=1)
if n != 1:
    raise SystemExit(f"SDK dex block: expected one block, found {n}")

inject_old = '''# Inject classes2.dex uncompressed into APK zip cleanly
python3 - "$UNSIGNED" "$BP/build/sdk-dex/classes.dex" <<'PYEOF'
import sys, zipfile
apk_path, dex_path = sys.argv[1], sys.argv[2]
with zipfile.ZipFile(apk_path, "a", compression=zipfile.ZIP_STORED) as zf:
    zf.write(dex_path, "classes2.dex")
print("[pack] Injected classes2.dex (ZIP_STORED) into", apk_path)
PYEOF'''
inject_new = '''# The verified pre-patched APK already has classes2.dex; never append a duplicate.
if [ "\${BASE_APK_PREPATCHED:-0}" != "1" ]; then
    python3 - "$UNSIGNED" "$BP/build/sdk-dex/classes.dex" <<'PYEOF'
import sys, zipfile
apk_path, dex_path = sys.argv[1], sys.argv[2]
with zipfile.ZipFile(apk_path, "a", compression=zipfile.ZIP_STORED) as zf:
    zf.write(dex_path, "classes2.dex")
print("[pack] Injected classes2.dex (ZIP_STORED) into", apk_path)
PYEOF
else
    python3 - "$UNSIGNED" <<'PYEOF'
import sys, zipfile
with zipfile.ZipFile(sys.argv[1]) as zf:
    count = zf.namelist().count("classes2.dex")
if count != 1:
    raise SystemExit(f"expected exactly one classes2.dex, found {count}")
print("[pack] Verified exactly one existing classes2.dex")
PYEOF
fi'''
once(inject_old, inject_new, "conditional classes2.dex injection")

once(
    'zipalign -f -p 4 "$UNSIGNED" "$ALIGNED"',
    '"\${ANDROID_HOME:?ANDROID_HOME must be set}/build-tools/35.0.0/zipalign" -f -p 4 "$UNSIGNED" "$ALIGNED"',
    "Android zipalign executable",
)
once(
    'apksigner verify --verbose --print-certs "$FINAL_APK"',
    '"\${ANDROID_HOME:?ANDROID_HOME must be set}/build-tools/35.0.0/apksigner" verify --verbose --print-certs "$FINAL_APK"',
    "Android apksigner verification executable",
)
once(
    '    apksigner sign \\\n',
    '    "\${ANDROID_HOME:?ANDROID_HOME must be set}/build-tools/35.0.0/apksigner" sign \\\n',
    "Android apksigner signing executable",
)
once(
    'FINAL_APK="\${OUTPUT_APK:-$BP/dist/BoxProxy-honk-arm64.apk}"',
    'FINAL_APK="\${OUTPUT_APK:-$BP/dist/BoxProxy-Honk-only-arm64.apk}"',
    "Honk-only APK output name",
)

build.write_text(s, encoding="utf-8")
print("Patched upstream build script: no duplicate SDK dex; Android build-tools paths explicit.")
