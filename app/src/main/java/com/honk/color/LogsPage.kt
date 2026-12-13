package com.honk.color

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun LogsPage(
    modifier: Modifier,
    logs: String,
    source: String,
    onSourceChange: (String) -> Unit,
    onRefresh: () -> Unit
) {
    var sourceMenu by remember { mutableStateOf(false) }
    var expanded by remember(source) { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current
    val sources = listOf("all" to "全部日志", "core" to "Core 日志", "service" to "服务日志", "monitor" to "监控日志", "boot" to "启动日志")
    val lines = remember(logs) { logs.lineSequence().toList() }
    Column(modifier.fillMaxSize().padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("运行日志", style = MaterialTheme.typography.titleLarge)
                Text(sources.firstOrNull { it.first == source }?.second ?: "全部日志", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
            }
            Box {
                TextButton(onClick = { sourceMenu = true }) { Text(sources.firstOrNull { it.first == source }?.second ?: "选择日志") }
                DropdownMenu(expanded = sourceMenu, onDismissRequest = { sourceMenu = false }) {
                    sources.forEach { (key, title) ->
                        DropdownMenuItem(text = { Text(title) }, onClick = { onSourceChange(key); sourceMenu = false })
                    }
                }
            }
            IconButton(onClick = onRefresh) { Icon(Icons.Rounded.Refresh, "刷新日志") }
        }
        Surface(
            shape = MaterialTheme.shapes.small,
            color = MaterialTheme.colorScheme.surfaceVariant,
            modifier = Modifier.fillMaxSize()
        ) {
            Column(Modifier.fillMaxSize().padding(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("${lines.size} 行", Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                    IconButton(
                        onClick = { clipboard.setText(AnnotatedString(logs)) },
                        enabled = logs.isNotBlank()
                    ) { Icon(Icons.Rounded.ContentCopy, "复制全部日志") }
                    TextButton(onClick = { expanded = !expanded }, enabled = logs.isNotBlank()) {
                        Text(if (expanded) "收起" else "展开")
                    }
                }
                Text(
                    text = if (expanded) logs else lines.take(8).joinToString("\n"),
                    modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    fontFamily = FontFamily.Monospace
                )
            }
        }
    }
}
