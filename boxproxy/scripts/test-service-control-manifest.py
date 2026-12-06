#!/usr/bin/env python3
"""Regression test for the injected Service Control boot receiver manifest patch."""

import importlib.util
import tempfile
import subprocess
import sys
from pathlib import Path


ROOT = Path(__file__).resolve().parents[2]
PATCHER = ROOT / "boxproxy/scripts/patch-boxproxy-honk.py"
SPEC = importlib.util.spec_from_file_location("boxproxy_honk_patcher", PATCHER)
assert SPEC is not None and SPEC.loader is not None
PATCHER_MODULE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(PATCHER_MODULE)


def main() -> None:
    with tempfile.TemporaryDirectory(prefix="boxproxy-manifest-test-") as temp:
        root = Path(temp)
        manifest = root / "AndroidManifest.xml"
        manifest.write_text(
            '<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="com.boxproxy.honk">\n'
            '    <application android:label="BoxProxy">\n'
            '    </application>\n'
            '</manifest>\n',
            encoding="utf-8",
        )

        PATCHER_MODULE.patch_application_id(root)
        PATCHER_MODULE.patch_service_control_boot_receiver(root)
        PATCHER_MODULE.patch_service_control_boot_receiver(root)
        result = manifest.read_text(encoding="utf-8")

        assert 'package="com.boxproxy.honk.only"' in result
        assert 'package="com.boxproxy.honk"' not in result
        assert result.count("android.permission.RECEIVE_BOOT_COMPLETED") == 1
        assert result.count("com.box.rust.ServiceControlBootReceiver") == 1
        assert "android.intent.action.BOOT_COMPLETED" in result
        assert result.index("android.permission.RECEIVE_BOOT_COMPLETED") < result.index("<application")
        assert result.index("com.box.rust.ServiceControlBootReceiver") < result.index("</application>")

    # Exercise the real incremental CLI path against a minimal decoded Wcoom APK.
    with tempfile.TemporaryDirectory(prefix="boxproxy-incremental-test-") as temp:
        root = Path(temp)
        (root / "smali/com/box/app").mkdir(parents=True)
        (root / "smali/lf0.smali").write_text(
            '.class public Llf0;\\n.const-string v0, "boxproxy-honk.sh"\\n',
            encoding="utf-8",
        )
        (root / "smali/com/box/app/AppApplication.smali").write_text(
            '.class public Lcom/box/app/AppApplication;\\n'
            'invoke-static {v0}, Lcom/box/rust/RustBackendClient;->ensureStarted(Landroid/content/Context;)V\\n',
            encoding="utf-8",
        )
        (root / "apktool.yml").write_text("version: 2.9.3\\n", encoding="utf-8")
        (root / "AndroidManifest.xml").write_text(
            '<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="com.boxproxy.honk">\\n'
            '    <application android:label="BoxProxy"><!-- keep -->\\n'
            '    </application>\\n'
            '</manifest>\\n',
            encoding="utf-8",
        )
        command = [sys.executable, str(PATCHER), "--service-control-only", str(root)]
        first = subprocess.run(command, check=False, capture_output=True, text=True)
        assert first.returncode == 0, first.stdout + first.stderr
        second = subprocess.run(command, check=False, capture_output=True, text=True)
        assert second.returncode == 0, second.stdout + second.stderr
        result = (root / "AndroidManifest.xml").read_text(encoding="utf-8")
        assert 'package="com.boxproxy.honk.only"' in result
        assert result.count("com.box.rust.ServiceControlBootReceiver") == 1
        assert "Incremental mode: preserving all 9 existing Wcoom backend hooks" in second.stdout


if __name__ == "__main__":
    main()
