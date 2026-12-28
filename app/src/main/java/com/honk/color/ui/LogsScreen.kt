package com.honk.color.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.platform.LocalClipboardManager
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

private const val COLLAPSED_LOG_LINES = 20

@Suppress("DEPRECATION")
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LogsScreen(
    modifier: Modifier = Modifier,
    logs: String,
    source: String,
    loading: Boolean,
    onSourceChange: (String) -> Unit,
    onRefresh: () -> Unit,
    onCopied: () -> Unit
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current
    val palette = LocalHonkPalette.current
    val logScroll = rememberScrollState()
    val lineCount = if (logs.isEmpty()) 0 else logs.count { it == '\n' } + 1
    val visibleLogs = if (expanded) logs else logs.lines().takeLast(COLLAPSED_LOG_LINES).joinToString("\n")
    val errorColor = MaterialTheme.colorScheme.error
    val warnColor = palette.warning
    val contentColor = MaterialTheme.colorScheme.onSurface
    val mutedColor = MaterialTheme.colorScheme.onSurfaceVariant
    val styledLogs = remember(visibleLogs, errorColor, warnColor, contentColor, mutedColor) {
        buildAnnotatedString {
            val lines = visibleLogs.split('\n')
            lines.forEachIndexed { index, line ->
                val color = when {
                    line.contains("ERROR", ignoreCase = true) ||
                        line.contains("FATAL", ignoreCase = true) -> errorColor
                    line.contains("WARN", ignoreCase = true) -> warnColor
                    line.contains("DEBUG", ignoreCase = true) -> mutedColor
                    else -> contentColor
                }
                withStyle(SpanStyle(color = color)) { append(line) }
                if (index != lines.lastIndex) append('\n')
            }
        }
    }

    LaunchedEffect(expanded, logs) {
        if (expanded) {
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
            subtitle = "Honk Core 与 boxctl 运行输出"
        ) {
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
                    clipboard.setText(AnnotatedString(logs))
                    onCopied()
                },
                enabled = logs.isNotBlank()
            ) {
                Icon(Icons.Rounded.ContentCopy, contentDescription = "复制日志")
            }
        }

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            LOG_SOURCES.forEach { (key, title) ->
                FilterChip(
                    selected = source == key,
                    onClick = { onSourceChange(key) },
                    label = { Text(title, fontSize = 12.sp) },
                    shape = RoundedCornerShape(50)
                )
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (expanded) "共 $lineCount 行 · 全部展开"
                else "共 $lineCount 行 · 显示最近 $COLLAPSED_LOG_LINES 行",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 11.sp,
                modifier = Modifier.weight(1f)
            )
            TextButton(
                onClick = { expanded = !expanded },
                enabled = logs.isNotBlank(),
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
            ) {
                Text(if (expanded) "收起" else "展开全部", fontSize = 12.sp)
                Icon(
                    if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = null,
                    modifier = Modifier.size(17.dp)
                )
            }
        }

        Surface(
            modifier = Modifier.fillMaxWidth().weight(1f),
            shape = RoundedCornerShape(18.dp),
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
