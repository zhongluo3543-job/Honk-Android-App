from pathlib import Path

root = Path(__file__).resolve().parent.parent
ui = root / "app/src/main/java/com/honk/color/ui"
files = [
    root / "app/src/main/java/com/honk/color/MainActivity.kt",
    root / "app/src/main/java/com/honk/color/StatusParser.kt",
    ui / "HonkTheme.kt",
    ui / "Components.kt",
    ui / "HomeScreen.kt",
    ui / "ServiceScreen.kt",
    ui / "ConfigScreen.kt",
    ui / "LogsScreen.kt",
]

missing_files = [str(path.relative_to(root)) for path in files if not path.is_file()]
if missing_files:
    raise SystemExit("Android 17 UI files missing: " + ", ".join(missing_files))

text = "\n".join(path.read_text() for path in files)
required = (
    "enableEdgeToEdge()",
    "WindowInsets.safeDrawing",
    "SnackbarHost(snackbarHostState)",
    "showStopConfirmation",
    "imePadding()",
    'if (configDirty) {\n                            discardAction = "restore"',
    '"restore" -> importBackupLauncher.launch',
    '"online_runtime" -> importLatestRuntime()',
    '"local_runtime" -> runtimeBundleLauncher.launch',
    "fun reloadConfig()",
    "StatusParser.parse(statusRaw)",
    "savedWifiSettings",
)
missing = [marker for marker in required if marker not in text]
if missing:
    raise SystemExit("Android 17 UI patch precondition missing: " + ", ".join(missing))

print("Android 17 UI guards are applied")
