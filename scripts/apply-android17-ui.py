from pathlib import Path

root = Path(__file__).resolve().parent.parent
path = root / "app/src/main/java/com/honk/color/MainActivity.kt"
text = path.read_text()


def replace_once(old: str, new: str) -> None:
    global text
    if new in text:
        return
    count = text.count(old)
    if count != 1:
        raise SystemExit(f"expected one match in MainActivity.kt, got {count}: {old[:100]!r}")
    text = text.replace(old, new, 1)


# Keep a single reload implementation; only clear dirty state after a successful read.
replace_once(
    "    val context = LocalContext.current\n\n    val importConfigLauncher =",
    '''    val context = LocalContext.current

    fun reloadConfig() {
        scope.launch {
            busy = true
            try {
                val loaded = withContext(Dispatchers.IO) { HonkServiceController.readConfig() }
                if (loaded.ok) {
                    config = loaded.output
                    trafficConfig = loaded.output
                    configDirty = false
                    validation = "已重新读取"
                } else message = loaded.output
            } finally {
                busy = false
            }
        }
    }

    val importConfigLauncher ='''
)

# Only ask before destructive actions when editor content is actually dirty.
replace_once(
    'onRestore = { importBackupLauncher.launch(arrayOf("application/zip", "application/octet-stream")) },',
    '''onRestore = {
                        if (configDirty) {
                            discardAction = "restore"
                            showDiscardConfirmation = true
                        } else importBackupLauncher.launch(arrayOf("application/zip", "application/octet-stream"))
                    },'''
)
replace_once(
    'onOnlineRuntimeImport = { importLatestRuntime() },',
    '''onOnlineRuntimeImport = {
                        if (configDirty) {
                            discardAction = "online_runtime"
                            showDiscardConfirmation = true
                        } else importLatestRuntime()
                    },'''
)
replace_once(
    'onLocalRuntimeImport = { runtimeBundleLauncher.launch(arrayOf("application/zip", "application/octet-stream")) },',
    '''onLocalRuntimeImport = {
                        if (configDirty) {
                            discardAction = "local_runtime"
                            showDiscardConfirmation = true
                        } else runtimeBundleLauncher.launch(arrayOf("application/zip", "application/octet-stream"))
                    },'''
)
replace_once(
    'onPostUpdateImport = { discardAction = "post_update_import"; showDiscardConfirmation = true },',
    '''onPostUpdateImport = {
                        if (configDirty) {
                            discardAction = "post_update_import"
                            showDiscardConfirmation = true
                        } else importConfigLauncher.launch(arrayOf("*/*"))
                    },'''
)
replace_once(
    'onImport = { discardAction = "import"; showDiscardConfirmation = true },',
    '''onImport = {
                        if (configDirty) {
                            discardAction = "import"
                            showDiscardConfirmation = true
                        } else importConfigLauncher.launch(arrayOf("*/*"))
                    },'''
)
replace_once(
    'onLoad = { discardAction = "load"; showDiscardConfirmation = true },',
    '''onLoad = {
                        if (configDirty) {
                            discardAction = "load"
                            showDiscardConfirmation = true
                        } else reloadConfig()
                    },'''
)

# Keep edits if a picker is cancelled or a restore/reload fails.
replace_once(
    'text = { Text("继续后将替换当前编辑区中的配置内容。") },',
    '''text = {
                    Text(
                        if (discardAction == "restore") {
                            "将放弃编辑区未保存的修改。选择并确认备份后，会覆盖已保存配置和 Wi-Fi 规则。"
                        } else "继续后将替换当前编辑区中的配置内容。"
                    )
                },'''
)
replace_once(
    '''                        configDirty = false
                        when (discardAction) {
                            "import", "post_update_import" -> importConfigLauncher.launch(arrayOf("*/*"))
                            else -> scope.launch {
                                busy = true
                                try {
                                    val loaded = withContext(Dispatchers.IO) { HonkServiceController.readConfig() }
                                    if (loaded.ok) {
                                        config = loaded.output
                                        trafficConfig = loaded.output
                                        validation = "已重新读取"
                                    } else message = loaded.output
                                } finally { busy = false }
                            }
                        }''',
    '''                        when (discardAction) {
                            "import", "post_update_import" -> importConfigLauncher.launch(arrayOf("*/*"))
                            "restore" -> importBackupLauncher.launch(arrayOf("application/zip", "application/octet-stream"))
                            "online_runtime" -> importLatestRuntime()
                            "local_runtime" -> runtimeBundleLauncher.launch(arrayOf("application/zip", "application/octet-stream"))
                            else -> reloadConfig()
                        }'''
)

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
)
missing = [marker for marker in required if marker not in text]
if missing:
    raise SystemExit("Android 17 UI patch precondition missing: " + ", ".join(missing))

path.write_text(text)
print("Android 17 UI guards are applied")
