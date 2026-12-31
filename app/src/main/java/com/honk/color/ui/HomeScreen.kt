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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.honk.color.ClashApi
import com.honk.color.CoreState
import com.honk.color.CoreStatus
import com.honk.color.EnvironmentDoctor
import com.honk.color.Ipv6GuardStatus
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
    guard: Ipv6GuardStatus,
    guardBusy: Boolean,
    clash: ClashApi.Snapshot?,
    clashError: String?,
    clashBusy: Boolean,
    testingNode: String?,
    notificationEnabled: Boolean,
    notificationBusy: Boolean,
    onRefresh: () -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onRestart: () -> Unit,
    onToggleGuard: (Boolean) -> Unit,
    onRefreshClash: () -> Unit,
    onSelectNode: (String, String) -> Unit,
    onTestDelay: (String) -> Unit,
    onToggleNotification: (Boolean) -> Unit,
    onOpenDiagnostics: () -> Unit,
    onOpenConfig: () -> Unit
) {
    var detailsExpanded by rememberSaveable { mutableStateOf(false) }
    var pickerOpen by rememberSaveable { mutableStateOf(false) }
    var pickerGroup by rememberSaveable { mutableStateOf<String?>(null) }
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
    val currentChain = remember(clash) { clash?.let { EnvironmentDoctor.statusSelectedChain(it) }.orEmpty() }
    val chainNodes = remember(currentChain) { currentChain.split("→").map { it.trim() }.filter { it.isNotEmpty() } }
    val selectedNode = chainNodes.lastOrNull { name -> clash?.nodes?.any { it.name == name } == true }
    val selectedDelay = clash?.nodes?.firstOrNull { it.name == selectedNode }?.delay

    if (pickerOpen) {
        NodePickerDialog(
            snapshot = clash,
            error = clashError,
            busy = clashBusy,
            testingNode = testingNode,
            initialGroup = pickerGroup,
            onSelect = { group, node -> onSelectNode(group, node) },
            onTest = { onTestDelay(it) },
            onRefresh = onRefreshClash,
            onDismiss = { pickerOpen = false; pickerGroup = null }
        )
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

        // IPv6 / WebRTC protection card
        HonkCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconBadge(
                    icon = Icons.Rounded.Shield,
                    tint = if (guard.active) palette.success else MaterialTheme.colorScheme.onSurfaceVariant,
                    background = if (guard.active) palette.successContainer else MaterialTheme.colorScheme.surfaceVariant,
                    size = 42.dp,
                    iconSize = 21.dp
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        "IPv6 WebRTC 防护",
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 15.sp,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        "隐藏浏览器可见的运营商公网 IPv6",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 11.sp
                    )
                }
                if (guardBusy) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.primary
                    )
                } else {
                    Switch(
                        checked = guard.markerEnabled,
                        onCheckedChange = onToggleGuard,
                        enabled = !guardBusy
                    )
                }
            }

            val guardBadgeText = when {
                !guard.markerEnabled -> "未开启"
                guard.interfaces.isEmpty() -> "正在应用…"
                !guard.safe -> "异常"
                guard.nat66Ready -> "ULA + NAT66"
                else -> "仅 ULA 回退"
            }
            val guardBadgeColor = when {
                !guard.markerEnabled -> MaterialTheme.colorScheme.onSurfaceVariant
                guard.active && guard.safe && guard.nat66Ready -> palette.success
                guard.active && guard.safe -> palette.warning
                else -> palette.danger
            }
            val guardBadgeContainer = when {
                !guard.markerEnabled -> MaterialTheme.colorScheme.surfaceVariant
                guard.active && guard.safe && guard.nat66Ready -> palette.successContainer
                guard.active && guard.safe -> palette.warningContainer
                else -> palette.dangerContainer
            }

            if (guard.markerEnabled) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    StatusBadge(guardBadgeText, guardBadgeColor, guardBadgeContainer)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        if (guard.nat66Ready) "原生 IPv6 直连与代理可用" else "NAT66 未加载，国内 IPv6 直连暂不可用",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2
                    )
                }
                if (guard.interfaces.isEmpty()) {
                    Text(
                        "已写入启用标记，boxctl 监控将在数秒内应用到当前数据接口。",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    guard.interfaces.take(3).forEach { iface ->
                        DetailRow(
                            iface.name,
                            buildString {
                                append(iface.ula ?: "ULA 未就绪")
                                if (iface.hasPublicIpv6) append(" · 仍有公网 IPv6")
                                if (iface.proxyNdp) append(" · proxy NDP")
                            }
                        )
                    }
                }
                TextButton(onClick = onOpenDiagnostics) {
                    Text("查看详细诊断", fontSize = 12.sp)
                }
            } else {
                Text(
                    "开启后物理接口只保留 ULA，NAT66 在 WAN 出入口还原原生 IPv6 流量，不创建虚拟网卡。",
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                InfoBanner(
                    text = "未开启时，浏览器可能通过 ICE host 候选直接暴露运营商公网 IPv6。",
                    icon = Icons.Rounded.ErrorOutline,
                    contentColor = palette.warning,
                    containerColor = palette.warningContainer,
                    padding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                )
            }
        }

        // Nodes & policy groups card
        HonkCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconBadge(
                    icon = Icons.Rounded.Bolt,
                    tint = MaterialTheme.colorScheme.primary,
                    background = MaterialTheme.colorScheme.primaryContainer,
                    size = 42.dp,
                    iconSize = 21.dp
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        "节点与策略",
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 15.sp,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        "通过本机 Clash API 实时切换，不修改配置",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 11.sp
                    )
                }
                if (clashBusy) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                } else {
                    IconButton(onClick = onRefreshClash) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "刷新节点")
                    }
                }
            }
            if (clash == null) {
                Text(
                    clashError?.takeIf { it.isNotBlank() } ?: "Core 未运行或 Clash API 暂不可用",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                DetailRow("当前策略", currentChain.ifBlank { "未知" })
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "出口延迟",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.width(92.dp)
                    )
                    val delayText = when {
                        selectedDelay != null && selectedDelay > 0 -> "$selectedDelay ms"
                        selectedNode != null -> "尚未测速"
                        else -> "未知"
                    }
                    Text(delayText, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
                    OutlinedButton(
                        onClick = { pickerOpen = true },
                        enabled = !clashBusy,
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                    ) {
                        Icon(Icons.Rounded.SwapHoriz, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("切换节点", fontSize = 12.sp)
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "连接数",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.width(92.dp)
                    )
                    Text(
                        clash.connections?.let { "${it.count} 条活动连接" } ?: "未知",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurface
                    )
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

        HonkCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconBadge(
                    icon = Icons.Rounded.Notifications,
                    tint = if (notificationEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    background = if (notificationEnabled) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                    size = 40.dp,
                    iconSize = 20.dp
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        "常驻状态通知",
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.sp,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        "在通知栏显示 Core 状态与当前节点（每 15 秒更新）",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 11.sp
                    )
                }
                if (notificationBusy) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                } else {
                    Switch(
                        checked = notificationEnabled,
                        onCheckedChange = onToggleNotification,
                        enabled = !notificationBusy
                    )
                }
            }
            Text(
                "另有快捷设置磁贴与长按图标快捷方式可快速启停服务。诊断与环境检查在“检测”页。",
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            TextButton(onClick = onOpenConfig) {
                Text("打开配置", fontSize = 12.sp)
            }
        }
        Spacer(Modifier.height(6.dp))
    }
}

@Composable
private fun NodePickerDialog(
    snapshot: ClashApi.Snapshot?,
    error: String?,
    busy: Boolean,
    testingNode: String?,
    initialGroup: String?,
    onSelect: (String, String) -> Unit,
    onTest: (String) -> Unit,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit
) {
    var expandedGroup by remember { mutableStateOf(initialGroup) }
    val palette = LocalHonkPalette.current
    val groups = snapshot?.groups.orEmpty()
    val nodesByName = snapshot?.nodes?.associateBy { it.name }.orEmpty()
    val groupNames = snapshot?.allNames.orEmpty()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("节点与策略组") },
        text = {
            Column(
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = 480.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (snapshot == null) {
                    Text(
                        error?.takeIf { it.isNotBlank() } ?: "Core 未运行或 Clash API 暂不可用",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "点击策略组展开选项；可对节点测速。",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = onRefresh, enabled = !busy) { Text("刷新", fontSize = 12.sp) }
                    }
                    groups.forEach { group ->
                        val expanded = expandedGroup == group.name
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                                Row(
                                    Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            group.name,
                                            fontWeight = FontWeight.SemiBold,
                                            fontSize = 13.sp,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                        Text(
                                            "当前：${group.now.ifBlank { "未知" }}",
                                            fontSize = 11.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    TextButton(onClick = { expandedGroup = if (expanded) null else group.name }) {
                                        Text(if (expanded) "收起" else "选择", fontSize = 12.sp)
                                    }
                                }
                                if (expanded) {
                                    SectionDivider()
                                    Spacer(Modifier.height(4.dp))
                                    group.all.forEach { option ->
                                        val isGroup = groupNames[option]?.let { it.equals("Selector", true) || it.equals("URLTest", true) || it.equals("Fallback", true) || it.equals("LoadBalance", true) } == true
                                        val node = nodesByName[option]
                                        Row(
                                            Modifier.fillMaxWidth().padding(vertical = 2.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            val selected = group.now == option
                                            Icon(
                                                if (selected) Icons.Rounded.CheckCircle else Icons.Rounded.PowerSettingsNew,
                                                contentDescription = null,
                                                tint = if (selected) palette.success else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f),
                                                modifier = Modifier.size(16.dp)
                                            )
                                            Spacer(Modifier.width(6.dp))
                                            Column(Modifier.weight(1f)) {
                                                Text(
                                                    option,
                                                    fontSize = 12.sp,
                                                    color = MaterialTheme.colorScheme.onSurface,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                val meta = buildString {
                                                    if (isGroup) append("策略组") else node?.let { n ->
                                                        append(n.type)
                                                        n.delay?.let { append(" · $it ms") }
                                                    }
                                                }
                                                if (meta.isNotBlank()) {
                                                    Text(
                                                        meta,
                                                        fontSize = 10.sp,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                                    )
                                                }
                                            }
                                            if (!isGroup && node != null) {
                                                TextButton(
                                                    onClick = { onTest(option) },
                                                    enabled = testingNode == null,
                                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                                                ) {
                                                    if (testingNode == option) {
                                                        CircularProgressIndicator(modifier = Modifier.size(12.dp), strokeWidth = 2.dp)
                                                    } else {
                                                        Text("测速", fontSize = 11.sp)
                                                    }
                                                }
                                            }
                                            TextButton(
                                                onClick = {
                                                    onSelect(group.name, option)
                                                    expandedGroup = null
                                                },
                                                enabled = !busy,
                                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                                            ) {
                                                Text(if (selected) "当前" else "切换", fontSize = 11.sp)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("完成") } }
    )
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
