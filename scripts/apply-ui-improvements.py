from pathlib import Path

path = Path("app/src/main/java/com/honk/color/MainActivity.kt")
text = path.read_text()

# The workflow commits transformed Kotlin back to this branch, so a rerun must be a no-op.
if "val visibleLogs = if (expanded) logs else logs.lineSequence().takeLast(28).joinToString(\"\\n\")" in text:
    text = text.replace("logs.lineSequence().takeLast(28)", "logs.lines().takeLast(28)")
    text = text.replace(
        'Box {\n                TextButton(onClick = { expanded = true })',
        'Box {\n                TextButton(onClick = { menuExpanded = true })'
    )
    text = text.replace(
        'DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false })',
        'DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false })'
    )
    text = text.replace('onChange(key); expanded = false', 'onChange(key); menuExpanded = false')
    text = text.replace('onSourceChange(key); expanded = false', 'onSourceChange(key); menuExpanded = false')
    if "var menuExpanded by rememberSaveable { mutableStateOf(false) }" not in text:
        text = text.replace(
            'var expanded by rememberSaveable { mutableStateOf(false) }\n    val clipboard = LocalClipboardManager.current',
            'var expanded by rememberSaveable { mutableStateOf(false) }\n    var menuExpanded by rememberSaveable { mutableStateOf(false) }\n    val clipboard = LocalClipboardManager.current'
        )
    path.write_text(text)
    print("UI changes already applied; normalized Kotlin compatibility and menu state")
    raise SystemExit(0)

def replace_once(old: str, new: str) -> None:
    global text
    count = text.count(old)
    if count != 1:
        raise SystemExit(f"expected one match in MainActivity.kt, got {count}: {old[:90]!r}")
    text = text.replace(old, new, 1)

replace_once(
    "import androidx.compose.ui.platform.LocalContext\n",
    "import androidx.compose.ui.platform.LocalContext\nimport androidx.compose.ui.platform.LocalClipboardManager\nimport androidx.compose.ui.text.AnnotatedString\n",
)
replace_once(
'''                            val result = withContext(Dispatchers.IO) { HonkServiceController.saveConfig(config) }
                            message = result.output
                            if (result.ok) {
                                configDirty = false
                                trafficConfig = config
                                validation = "校检通过 · 已保存"
                            } else {
                                validation = "校检失败，未保存：" + result.output.lineSequence().firstOrNull().orEmpty().take(120)
                            }
                            busy = false''',
'''                            try {
                                val result = withContext(Dispatchers.IO) { HonkServiceController.saveConfig(config) }
                                message = result.output
                                val fileSaved = result.output.contains("配置文件已保存") || result.output.contains("配置已保存")
                                if (result.ok) {
                                    configDirty = false
                                    trafficConfig = config
                                    validation = if (result.output.contains("Core 当前未运行")) {
                                        "校检通过 · 配置已保存；Core 未运行"
                                    } else "校检通过 · 已保存"
                                } else if (fileSaved) {
                                    configDirty = false
                                    trafficConfig = config
                                    validation = "配置文件已保存；Core 数据库同步失败"
                                } else {
                                    validation = if (result.output.contains("校检失败")) {
                                        "校检失败，未保存：" + result.output.lineSequence().firstOrNull().orEmpty().take(120)
                                    } else "保存失败：" + result.output.lineSequence().firstOrNull().orEmpty().take(120)
                                }
                            } finally {
                                busy = false
                            }'''
)
replace_once(
'''    var expanded by remember { mutableStateOf(false) }
    val sources = listOf("all" to "全部日志", "core" to "Core 日志", "service" to "服务日志", "monitor" to "监控日志", "boot" to "启动日志")''',
'''    var expanded by rememberSaveable { mutableStateOf(false) }
    var menuExpanded by rememberSaveable { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current
    val sources = listOf("all" to "全部日志", "core" to "Core 日志", "service" to "服务日志", "monitor" to "监控日志", "boot" to "启动日志")'''
)
replace_once(
'''            IconButton(onClick = onRefresh) { Icon(Icons.Rounded.Refresh, "刷新日志") }
        }
        Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.fillMaxSize()) {
            Text(
                logs,
                modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(14.dp),
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 11.sp,
                lineHeight = 16.sp,
                fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace
            )
        }''',
'''            IconButton(onClick = onRefresh) { Icon(Icons.Rounded.Refresh, "刷新日志") }
            IconButton(onClick = { clipboard.setText(AnnotatedString(logs)) }, enabled = logs.isNotBlank()) {
                Icon(Icons.Rounded.ContentCopy, "复制日志")
            }
            IconButton(onClick = { expanded = !expanded }) {
                Icon(if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, if (expanded) "收起日志" else "展开日志")
            }
        }
        val visibleLogs = if (expanded) logs else logs.lines().takeLast(28).joinToString("\\n")
        Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.fillMaxSize()) {
            Text(
                visibleLogs,
                modifier = if (expanded) Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(14.dp)
                    else Modifier.fillMaxSize().padding(14.dp),
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 11.sp,
                lineHeight = 16.sp,
                maxLines = if (expanded) Int.MAX_VALUE else 28,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace
            )
        }'''
)
replace_once(
'''            Box {
                TextButton(onClick = { expanded = true }) { Text(sources.firstOrNull { it.first == source }?.second ?: "选择日志") }
                DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                    sources.forEach { (key, title) -> DropdownMenuItem(text = { Text(title) }, onClick = { onSourceChange(key); expanded = false }) }
                }
            }''',
'''            Box {
                TextButton(onClick = { menuExpanded = true }) { Text(sources.firstOrNull { it.first == source }?.second ?: "选择日志") }
                DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
                    sources.forEach { (key, title) -> DropdownMenuItem(text = { Text(title) }, onClick = { onSourceChange(key); menuExpanded = false }) }
                }
            }'''
)
path.write_text(text)
print("Applied config-save status and compact/copy log changes")
