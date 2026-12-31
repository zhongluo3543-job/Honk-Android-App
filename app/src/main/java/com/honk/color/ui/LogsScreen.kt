package com.honk.color.ui

import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

private val LOG_SOURCES = listOf(
    "all" to "全部日志",
    "core" to "Core 日志",
    "service" to "服务日志",
    "monitor" to "监控日志",
    "boot" to "启动日志"
)

private val LOG_LEVELS = listOf(
    "ALL" to "全部",
    "ERROR" to "ERROR",
    "WARN" to "WARN",
    "INFO" to "INFO",
    "DEBUG" to "DEBUG"
)

private const val COLLAPSED_LOG_LINES = 20

private data class LogLine(val text: String, val level: String)

private fun levelOf(line: String): String {
    val upper = line.uppercase()
    return when {
        upper.contains("ERROR") || upper.contains("FATAL") -> "ERROR"
        upper.contains("WARN") -> "WARN"
        upper.contains("DEBUG") -> "DEBUG"
        else -> "INFO"
    }
}

private fun parseLogs(logs: String): List<LogLine> {
    if (logs.isBlank()) return emptyList()
    return logs.split('\n').map { line ->
        if (line.startsWith("=====")) LogLine(line, "HEADER") else LogLine(line, levelOf(line))
    }
}

@Suppress("DEPRECATION")
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LogsScreen(
    modifier: Modifier = Modifier,
    logs: String,
    source: String,
    loading: Boolean,
    paused: Boolean,
    onPausedChange: (Boolean) -> Unit,
    onSourceChange: (String) -> Unit,
    onRefresh: () -> Unit,
    onCopied: () -> Unit,
    onExport: () -> Unit
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    var levelFilter by rememberSaveable { mutableStateOf("ALL") }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var autoFollow by rememberSaveable { mutableStateOf(true) }
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    val palette = LocalHonkPalette.current
    val logScroll = rememberScrollState()
    val parsed = remember(logs) { parseLogs(logs) }
    val filtered = remember(parsed, levelFilter, searchQuery) {
        val query = searchQuery.trim()
        val filterActive = levelFilter != "ALL" || query.isNotEmpty()
        if (!filterActive) {
            parsed
        } else {
            val out = mutableListOf<LogLine>()
            var pendingHeader: LogLine? = null
            for (line in parsed) {
                if (line.level == "HEADER") {
                    pendingHeader = line
                    continue
                }
                val levelOk = levelFilter == "ALL" || line.level == levelFilter
                val queryOk = query.isEmpty() || line.text.contains(query, ignoreCase = true)
                if (levelOk && queryOk) {
                    pendingHeader?.let { out.add(it); pendingHeader = null }
                    out.add(line)
                }
            }
            out
        }
    }
    val visible = if (expanded) filtered else filtered.takeLast(COLLAPSED_LOG_LINES)
    val visibleText = remember(visible) { visible.joinToString("\n") { it.text } }
    val totalLines = parsed.size
    val errorColor = MaterialTheme.colorScheme.error
    val warnColor = palette.warning
    val contentColor = MaterialTheme.colorScheme.onSurface
    val mutedColor = MaterialTheme.colorScheme.onSurfaceVariant
    val headerColor = MaterialTheme.colorScheme.primary

    val styledLogs = remember(visible, errorColor, warnColor, contentColor, mutedColor, headerColor) {
        buildAnnotatedString {
            visible.forEachIndexed { index, line ->
                val color = when (line.level) {
                    "ERROR" -> errorColor
                    "WARN" -> warnColor
                    "DEBUG" -> mutedColor
                    "HEADER" -> headerColor
                    else -> contentColor
                }
                withStyle(SpanStyle(color = color)) { append(line.text) }
                if (index != visible.lastIndex) append('\n')
            }
        }
    }

    LaunchedEffect(visibleText, expanded, autoFollow, logScroll.maxValue) {
        if (expanded && autoFollow) {
            delay(60)
            logScroll.scrollTo(logScroll.maxValue)
        }
    }

    Column(
        modifier.fillMaxSize().padding(horizontal = 18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Spacer(Modifier.height(6.dp))
        ScreenHeader(
            title = "运行日志",
            subtitle = "Honk Core 与 boxctl 运行输出",
            trailing = {
                if (loading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.primary
                    )
                } else {
                    IconButton(onClick = onRefresh) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "刷新日志")
                    }
                }
                IconButton(
                    onClick = {
                        clipboard.setText(AnnotatedString(visibleText))
                        onCopied()
                    },
                    enabled = visibleText.isNotBlank()
                ) {
                    Icon(Icons.Rounded.ContentCopy, contentDescription = "复制日志")
                }
                IconButton(onClick = onExport, enabled = logs.isNotBlank()) {
                    Icon(Icons.Rounded.FileDownload, contentDescription = "导出日志")
                }
                IconButton(
                    onClick = {
                        val intent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, visibleText)
                        }
                        context.startActivity(Intent.createChooser(intent, "分享日志"))
                    },
                    enabled = visibleText.isNotBlank()
                ) {
                    Icon(Icons.Rounded.Share, contentDescription = "分享日志")
                }
            }
        )

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            LOG_SOURCES.forEach { (key, title) ->
                FilterChip(
                    selected = source == key,
                    onClick = { onSourceChange(key) },
                    label = { Text(title, fontSize = 12.sp) }
                )
            }
        }

        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
            placeholder = { Text("搜索日志关键字", fontSize = 13.sp) },
            shape = RoundedCornerShape(14.dp),
            textStyle = MaterialTheme.typography.bodySmall
        )

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            LOG_LEVELS.forEach { (key, label) ->
                FilterChip(
                    selected = levelFilter == key,
                    onClick = { levelFilter = key },
                    label = { Text(label, fontSize = 11.sp) }
                )
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            FilterChip(
                selected = autoFollow,
                onClick = { autoFollow = !autoFollow; if (autoFollow) expanded = true },
                label = { Text("自动滚动", fontSize = 11.sp) }
            )
            Spacer(Modifier.size(8.dp))
            FilterChip(
                selected = paused,
                onClick = { onPausedChange(!paused) },
                label = { Text(if (paused) "已暂停刷新" else "暂停刷新", fontSize = 11.sp) }
            )
            Spacer(Modifier.size(8.dp))
            TextButton(
                onClick = { expanded = !expanded },
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 6.dp)
            ) {
                Text(if (expanded) "收起" else "展开全部", fontSize = 12.sp)
                Icon(
                    if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
            }
        }

        Text(
            "共 $totalLines 行 · ${"%.1f".format(logs.length / 1024.0)} KB · 当前显示 ${visible.size} 行" +
                if (paused) " · 自动刷新已暂停" else "",
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Surface(
            modifier = Modifier.fillMaxWidth().weight(1f),
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, palette.cardBorder)
        ) {
            if (logs.isBlank()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        if (loading) "正在读取日志…" else "所选日志暂不可用",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 12.sp
                    )
                }
            } else if (filtered.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        "当前筛选条件下没有匹配的日志",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 12.sp
                    )
                }
            } else if (expanded) {
                Box(
                    Modifier.fillMaxSize().verticalScroll(logScroll).padding(12.dp)
                ) {
                    Text(
                        styledLogs,
                        color = contentColor,
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
            } else {
                Box(Modifier.fillMaxSize().padding(12.dp), contentAlignment = Alignment.BottomStart) {
                    Text(
                        styledLogs,
                        color = contentColor,
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                        fontFamily = FontFamily.Monospace,
                        maxLines = COLLAPSED_LOG_LINES,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
        Spacer(Modifier.height(4.dp))
    }
}
