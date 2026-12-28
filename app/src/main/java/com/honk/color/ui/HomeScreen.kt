package com.honk.color.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.honk.color.CoreState
import com.honk.color.CoreStatus
import com.honk.color.StatusParser
import com.honk.color.TrafficPoint

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HomeScreen(
    modifier: Modifier = Modifier,
    status: CoreStatus,
    serviceBusy: Boolean,
    refreshing: Boolean,
    initializing: Boolean,
    trafficStatus: String,
    uploadRate: Long,
    downloadRate: Long,
    trafficSamples: List<TrafficPoint>,
    onRefresh: () -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onRestart: () -> Unit
) {
    var detailsExpanded by rememberSaveable { mutableStateOf(false) }
    val palette = LocalHonkPalette.current
    val running = status.isRunning
    val accent = when {
        running -> palette.success
        status.state == CoreState.STOPPED -> MaterialTheme.colorScheme.onSurfaceVariant
        status.state == CoreState.FAILED -> palette.danger
        else -> palette.warning
    }
    val accentContainer = when {
        running -> palette.successContainer
        status.state == CoreState.STOPPED -> MaterialTheme.colorScheme.surfaceVariant
        status.state == CoreState.FAILED -> palette.dangerContainer
        else -> palette.warningContainer
    }
    val headline = when {
        serviceBusy -> "正在执行操作…"
        initializing -> "正在检查运行环境…"
        running -> "透明代理正在接管流量"
        status.state == CoreState.STOPPED -> "透明代理未运行"
        status.state == CoreState.FAILED -> "状态读取失败"
        else -> "正在读取服务状态…"
    }
    val subline = when {
        running && status.pid != null -> "PID ${status.pid}" +
            (status.storeKind?.let { " · 配置存储 $it" } ?: "")
        running -> "Core 正在运行"
        status.state == CoreState.STOPPED -> "启动后由 Honk Core 接管 TCP/UDP 流量"
        status.state == CoreState.FAILED -> "请检查 Root 授权与运行环境"
        else -> "等待 Honk Core 响应"
    }

    Column(
        modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    "Honk",
                    fontSize = 30.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.5).sp,
                    color = MaterialTheme.colorScheme.onBackground
                )
                Text(
                    "Android Root 网络控制中心",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 13.sp
                )
            }
            StatusBadge(
                text = when {
                    running -> "运行中"
                    status.state == CoreState.STOPPED -> "已停止"
                    status.state == CoreState.FAILED -> "读取失败"
                    else -> "未知"
                },
                contentColor = accent,
                containerColor = accentContainer
            )
        }

        HonkCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconBadge(
                    icon = when {
                        running -> Icons.Rounded.Shield
                        status.state == CoreState.STOPPED -> Icons.Rounded.PowerSettingsNew
                        status.state == CoreState.FAILED -> Icons.Rounded.ErrorOutline
                        else -> Icons.AutoMirrored.Rounded.HelpOutline
                    },
                    tint = accent,
                    background = accentContainer,
                    size = 52.dp,
                    iconSize = 26.dp
                )
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        headline,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 16.sp,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(subline, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                }
                if (refreshing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.primary
                    )
                } else {
                    IconButton(onClick = onRefresh, enabled = !serviceBusy) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "刷新状态")
                    }
                }
            }

            if (running) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    status.datapath?.let { StateChip("数据路径", it, accent) }
                    status.monitorRunning?.let {
                        StateChip("Wi-Fi 监控", if (it) "运行中" else "已停止", if (it) accent else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    status.routing?.let { StateChip("路由", it, accent) }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (running) {
                    OutlinedButton(
                        onClick = onStop,
                        enabled = !serviceBusy,
                        modifier = Modifier.weight(1f).height(48.dp),
                        shape = RoundedCornerShape(15.dp),
                        border = BorderStroke(1.dp, palette.danger.copy(alpha = 0.45f)),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = palette.danger)
                    ) {
                        Icon(Icons.Rounded.Stop, null, Modifier.size(19.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("停止服务")
                    }
                    Button(
                        onClick = onRestart,
                        enabled = !serviceBusy,
                        modifier = Modifier.weight(1f).height(48.dp),
                        shape = RoundedCornerShape(15.dp)
                    ) {
                        Icon(Icons.Rounded.Refresh, null, Modifier.size(19.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("重启服务")
                    }
                } else {
                    Button(
                        onClick = onStart,
                        enabled = !serviceBusy,
                        modifier = Modifier.weight(1f).height(48.dp),
                        shape = RoundedCornerShape(15.dp)
                    ) {
                        if (serviceBusy) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(17.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                        } else {
                            Icon(Icons.Rounded.PlayArrow, null, Modifier.size(20.dp))
                        }
                        Spacer(Modifier.width(6.dp))
                        Text(if (serviceBusy) "正在启动…" else "启动服务")
                    }
                }
            }

            TextButton(
                onClick = { detailsExpanded = !detailsExpanded },
                contentPadding = PaddingValues(horizontal = 2.dp, vertical = 0.dp)
            ) {
                Text(if (detailsExpanded) "收起运行详情" else "查看运行详情", fontSize = 12.sp)
                Icon(
                    if (detailsExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
            }
            if (detailsExpanded) {
                SectionDivider()
                DetailRow("Native API", when (status.apiConnected) {
                    true -> "已连接"
                    false -> "未连接"
                    null -> "未知"
                })
                DetailRow("配置存储", status.storeKind ?: "未知")
                DetailRow("Generation", status.generation ?: "未知")
                status.datapath?.let { DetailRow("数据路径", it) }
                status.routing?.let { DetailRow("路由", it) }
                DetailRow("Wi-Fi 监控", when (status.monitorRunning) {
                    true -> "运行中"
                    false -> "已停止"
                    null -> "未知"
                })
                status.wifi?.let { wifi ->
                    DetailRow(
                        "当前 Wi-Fi",
                        if (wifi.connected) wifi.ssid else "未连接"
                    )
                }
                if (status.raw.isNotBlank()) {
                    Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
                        Text(
                            status.raw,
                            modifier = Modifier.fillMaxWidth().padding(10.dp),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            lineHeight = 14.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        HonkCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "实时流量",
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 16.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                )
                val live = running && trafficStatus.startsWith("实时")
                StatusBadge(
                    text = trafficStatus.ifBlank { if (running) "等待数据" else "核心未运行" },
                    contentColor = if (live) palette.success else MaterialTheme.colorScheme.onSurfaceVariant,
                    containerColor = if (live) palette.successContainer else MaterialTheme.colorScheme.surfaceVariant
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                RateBlock("上行", Icons.Rounded.ArrowUpward, uploadRate, palette.chartUpload, Modifier.weight(1f))
                Spacer(Modifier.width(12.dp))
                RateBlock("下行", Icons.Rounded.ArrowDownward, downloadRate, palette.chartDownload, Modifier.weight(1f))
            }
            Box(Modifier.fillMaxWidth().height(118.dp)) {
                TrafficChart(
                    Modifier.fillMaxSize(),
                    trafficSamples,
                    palette.chartUpload,
                    palette.chartDownload
                )
                if (trafficSamples.size < 2) {
                    Text(
                        if (running) "正在等待流量数据…" else "启动服务后显示实时流量",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 11.sp,
                        modifier = Modifier.align(Alignment.Center)
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                LegendDot(palette.chartUpload)
                Spacer(Modifier.width(4.dp))
                Text("上行", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.width(12.dp))
                LegendDot(palette.chartDownload)
                Spacer(Modifier.width(4.dp))
                Text("下行", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.weight(1f))
                Text("本机 Clash API · 1 秒刷新", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Spacer(Modifier.height(6.dp))
    }
}

@Composable
private fun StateChip(label: String, value: String, accent: Color) {
    Surface(shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.surfaceVariant) {
        Row(
            Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(label, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(4.dp))
            Text(value, fontSize = 10.sp, fontWeight = FontWeight.Medium, color = accent)
        }
    }
}

@Composable
private fun RateBlock(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    bytesPerSecond: Long,
    color: Color,
    modifier: Modifier = Modifier
) {
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        IconBadge(icon, tint = color, background = color.copy(alpha = 0.14f), size = 36.dp, iconSize = 17.dp)
        Spacer(Modifier.width(9.dp))
        Column {
            Text(label, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                StatusParser.formatRate(bytesPerSecond),
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}

@Composable
private fun LegendDot(color: Color) {
    Box(
        Modifier
            .size(7.dp)
            .background(color, CircleShape)
    )
}

@Composable
private fun TrafficChart(
    modifier: Modifier,
    samples: List<TrafficPoint>,
    uploadColor: Color,
    downloadColor: Color
) {
    val gridColor = MaterialTheme.colorScheme.outlineVariant
    Canvas(modifier) {
        val maxValue = samples.maxOfOrNull { maxOf(it.uploadBytesPerSecond, it.downloadBytesPerSecond) }
            ?.coerceAtLeast(1L)?.toFloat() ?: 1f
        val left = 2.dp.toPx()
        val right = size.width - 2.dp.toPx()
        val top = 6.dp.toPx()
        val bottom = size.height - 6.dp.toPx()
        for (index in 0..2) {
            val y = top + (bottom - top) * index / 2f
            drawLine(gridColor, Offset(left, y), Offset(right, y), 1.dp.toPx())
        }
        if (samples.size < 2) return@Canvas

        fun buildPath(selector: (TrafficPoint) -> Long): Path {
            val path = Path()
            val dx = (right - left) / (samples.size - 1)
            samples.forEachIndexed { index, sample ->
                val x = left + index * dx
                val ratio = (selector(sample).toFloat() / maxValue).coerceIn(0f, 1f)
                val y = bottom - ratio * (bottom - top)
                if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            return path
        }

        fun drawSeries(selector: (TrafficPoint) -> Long, color: Color) {
            val line = buildPath(selector)
            val fill = Path().apply {
                addPath(line)
                lineTo(right, bottom)
                lineTo(left, bottom)
                close()
            }
            drawPath(
                fill,
                Brush.verticalGradient(
                    colors = listOf(color.copy(alpha = 0.22f), Color.Transparent),
                    startY = top,
                    endY = bottom
                )
            )
            drawPath(line, color, style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round))
        }

        drawSeries({ it.downloadBytesPerSecond }, downloadColor)
        drawSeries({ it.uploadBytesPerSecond }, uploadColor)
    }
}
