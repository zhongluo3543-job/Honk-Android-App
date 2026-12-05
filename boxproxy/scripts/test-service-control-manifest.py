#!/usr/bin/env python3
"""Regression test for the injected Service Control boot receiver manifest patch."""

import importlib.util
import tempfile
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
            '<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="com.boxproxy.honk">\\n'
            '    <application android:label="BoxProxy">\\n'
            '    </application>\\n'
            '</manifest>\\n',
            encoding="utf-8",
        )

        PATCHER_MODULE.patch_service_control_boot_receiver(root)
        PATCHER_MODULE.patch_service_control_boot_receiver(root)
        result = manifest.read_text(encoding="utf-8")

        assert result.count("android.permission.RECEIVE_BOOT_COMPLETED") == 1
        assert result.count("com.box.rust.ServiceControlBootReceiver") == 1
        assert "android.intent.action.BOOT_COMPLETED" in result
        assert result.index("android.permission.RECEIVE_BOOT_COMPLETED") < result.index("<application")
        assert result.index("com.box.rust.ServiceControlBootReceiver") < result.index("</application>")


if __name__ == "__main__":
    main()
