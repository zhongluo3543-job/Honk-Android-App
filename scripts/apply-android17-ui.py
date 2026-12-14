from pathlib import Path
p = Path('app/src/main/java/com/honk/color/MainActivity.kt')
s = p.read_text()
def once(old, new):
    global s
    n=s.count(old)
    if n != 1: raise SystemExit(f'expected 1 match, got {n}: {old[:100]!r}')
    s=s.replace(old,new,1)
if 'androidx.activity.enableEdgeToEdge' not in s:
    once('import androidx.activity.ComponentActivity\n','import androidx.activity.ComponentActivity\nimport androidx.activity.enableEdgeToEdge\n')
    once('        RootRuntime.attach(this)\n','        enableEdgeToEdge()\n        RootRuntime.attach(this)\n')
    once('    var backupBusy by remember { mutableStateOf(false) }\n    val scope = rememberCoroutineScope()\n','    var backupBusy by remember { mutableStateOf(false) }\n    var showStopConfirmation by rememberSaveable { mutableStateOf(false) }\n    var showDiscardConfirmation by rememberSaveable { mutableStateOf(false) }\n    var discardAction by rememberSaveable { mutableStateOf("load") }\n    val snackbarHostState = remember { SnackbarHostState() }\n    val scope = rememberCoroutineScope()\n')
    once('    LaunchedEffect(tab, runtimeReady) {\n','    LaunchedEffect(message) {\n        val summary = message.lineSequence().firstOrNull { it.isNotBlank() }?.take(180).orEmpty()\n        if (summary.isNotBlank()) snackbarHostState.showSnackbar(summary)\n    }\n\n    LaunchedEffect(tab, runtimeReady) {\n')
    once('        Scaffold(\n            containerColor = MaterialTheme.colorScheme.background,\n','        Scaffold(\n            containerColor = MaterialTheme.colorScheme.background,\n            contentWindowInsets = WindowInsets.safeDrawing,\n            snackbarHost = { SnackbarHost(snackbarHostState) },\n')
    old='''                    onStop = {
                        scope.launch {
                            busy = true
                            val result = withContext(Dispatchers.IO) { HonkServiceController.stop() }
                            message = result.output
                            status = withContext(Dispatchers.IO) { HonkServiceController.status().output }
                            busy = false
                        }
                    }'''
    if s.count(old)!=2: raise SystemExit('expected both stop actions')
    s=s.replace(old,'                    onStop = { showStopConfirmation = true }')
    once('                    onPostUpdateImport = { importConfigLauncher.launch(arrayOf("*/*")) },\n                    onConfigChange = { config = it; configDirty = true },\n                    onImport = { importConfigLauncher.launch(arrayOf("*/*")) },\n','                    onPostUpdateImport = { discardAction = "post_update_import"; showDiscardConfirmation = true },\n                    onConfigChange = { config = it; configDirty = true },\n                    onImport = { discardAction = "import"; showDiscardConfirmation = true },\n')
    once('''                    onLoad = {
                        scope.launch {
                            busy = true
                            val loaded = withContext(Dispatchers.IO) { HonkServiceController.readConfig() }
                            if (loaded.ok) {
                                config = loaded.output
                                trafficConfig = loaded.output
                                configDirty = false
                                validation = "已重新读取"
                            } else message = loaded.output
                            busy = false
                        }
                    },''','                    onLoad = { discardAction = "load"; showDiscardConfirmation = true },')
    once('''        pendingBackup?.let { backup ->
''','''        if (showStopConfirmation) {
            AlertDialog(
                onDismissRequest = { showStopConfirmation = false },
                title = { Text("停止 Honk 服务？") },
                text = { Text("停止透明代理后，设备流量将恢复直连。") },
                confirmButton = {
                    TextButton(enabled = !busy, onClick = {
                        showStopConfirmation = false
                        scope.launch {
                            busy = true
                            try {
                                val result = withContext(Dispatchers.IO) { HonkServiceController.stop() }
                                message = result.output
                                status = withContext(Dispatchers.IO) { HonkServiceController.status().output }
                            } finally { busy = false }
                        }
                    }) { Text("停止服务") }
                },
                dismissButton = { TextButton(onClick = { showStopConfirmation = false }) { Text("继续运行") } }
            )
        }
        if (showDiscardConfirmation) {
            AlertDialog(
                onDismissRequest = { showDiscardConfirmation = false },
                title = { Text("放弃未保存的修改？") },
                text = { Text("继续后将替换当前编辑区中的配置内容。") },
                confirmButton = {
                    TextButton(onClick = {
                        showDiscardConfirmation = false
                        configDirty = false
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
                        }
                    }) { Text("放弃修改") }
                },
                dismissButton = { TextButton(onClick = { showDiscardConfirmation = false }) { Text("继续编辑") } }
            )
        }
        pendingBackup?.let { backup ->
''')
    s=s.replace('enabled = !validating && config.isNotBlank(),','enabled = !runtimeBusy && !validating && config.isNotBlank(),')
    once('''            value = config,
            onValueChange = onConfigChange,
            modifier = Modifier.fillMaxWidth().height(280.dp),''','''            value = config,
            onValueChange = onConfigChange,
            modifier = Modifier.fillMaxWidth().height(280.dp),
            enabled = !runtimeBusy && !validating,''')
    once('''                    Modifier.fillMaxSize().padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)''','''                    Modifier.fillMaxSize().imePadding().padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)''')
    once('''                        modifier = Modifier.fillMaxWidth().weight(1f),
                        placeholder = { Text("在此编辑完整 config.dae") },''','''                        modifier = Modifier.fillMaxWidth().weight(1f),
                        enabled = !runtimeBusy && !validating,
                        placeholder = { Text("在此编辑完整 config.dae") },''')
    p.write_text(s)
else:
    print('Android 17 UI changes already applied')
