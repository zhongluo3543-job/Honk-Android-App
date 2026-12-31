package com.honk.color.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.honk.color.CheckLevel
import com.honk.color.DoctorReport

@Composable
fun DiagnosticsScreen(
    modifier: Modifier = Modifier,
    report: DoctorReport?,
    busy: Boolean,
    error: String?,
    latestTags: Pair<String, String>?,
    updateChecking: Boolean,
    updateError: String?,
    runtimeBusy: Boolean,
    onRefresh: () -> Unit,
    onOnlineImport: () -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onRestart: () -> Unit,
    onConfig: () -> Unit,
    onLogs: () -> Unit,
    onCheckUpdates: () -> Unit
) {
    val palette = LocalHonkPalette.current
    Column(
        modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Spacer(Modifier.height(6.dp))
        ScreenHeader(
            title = "检测与诊断",
            subtitle = "检查运行环境、IPv6 防护、节点与版本",
            trailing = {
                if (busy) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.primary
                    )
                } else {
                    IconButton(onClick = onRefresh) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "重新检查")
                    }
                }
            }
        )

        error?.takeIf { it.isNotBlank() }?.let {
            InfoBanner(
                text = it,
                icon = Icons.Rounded.ErrorOutline,
                contentColor = palette.danger,
                containerColor = palette.dangerContainer
            )
        }

        if (report == null) {
            HonkCard {
                Text(
                    if (busy) "正在检查环境，请稍候…" else "尚未检查；点击右上角刷新开始诊断。",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            val okCount = report.checks.count { it.level == CheckLevel.OK }
            val issueCount = report.checks.count { it.level == CheckLevel.ERROR || it.level == CheckLevel.WARN }
            HonkCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconBadge(
                        icon = when {
                            report.checks.any { it.level == CheckLevel.ERROR } -> Icons.Rounded.ErrorOutline
                            report.checks.any { it.level == CheckLevel.WARN } -> Icons.Rounded.WarningAmber
                            else -> Icons.Rounded.CheckCircle
                        },
                        tint = when {
                            report.checks.any { it.level == CheckLevel.ERROR } -> palette.danger
                            report.checks.any { it.level == CheckLevel.WARN } -> palette.warning
                            else -> palette.success
                        },
                        background = when {
                            report.checks.any { it.level == CheckLevel.ERROR } -> palette.dangerContainer
                            report.checks.any { it.level == CheckLevel.WARN } -> palette.warningContainer
                            else -> palette.successContainer
                        },
                        size = 44.dp,
                        iconSize = 22.dp
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            when {
                                report.checks.any { it.level == CheckLevel.ERROR } -> "发现需要处理的问题"
                                report.checks.any { it.level == CheckLevel.WARN } -> "基本可用，有注意事项"
                                else -> "环境检查通过"
                            },
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 15.sp,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            "$okCount 项正常 · $issueCount 项警告或错误",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                report.checks.forEach { check ->
                    val color = when (check.level) {
                        CheckLevel.OK -> palette.success
                        CheckLevel.WARN -> palette.warning
                        CheckLevel.ERROR -> palette.danger
                        CheckLevel.INFO -> MaterialTheme.colorScheme.primary
                    }
                    val container = when (check.level) {
                        CheckLevel.OK -> palette.successContainer
                        CheckLevel.WARN -> palette.warningContainer
                        CheckLevel.ERROR -> palette.dangerContainer
                        CheckLevel.INFO -> MaterialTheme.colorScheme.primaryContainer
                    }
                    Row(verticalAlignment = Alignment.Top) {
                        Icon(
                            when (check.level) {
                                CheckLevel.OK -> Icons.Rounded.CheckCircle
                                CheckLevel.WARN -> Icons.Rounded.WarningAmber
                                CheckLevel.ERROR -> Icons.Rounded.ErrorOutline
                                CheckLevel.INFO -> Icons.Rounded.Info
                            },
                            contentDescription = null,
                            tint = color,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                check.title,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 13.sp,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                check.detail,
                                fontSize = 11.sp,
                                lineHeight = 16.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            HonkCard {
                Text(
                    "运行版本",
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 15.sp,
                    color = MaterialTheme.colorScheme.onSurface
                )
                DetailRow("App", report.versions.appVersion)
                DetailRow("Honk Core", report.versions.coreVersion)
                DetailRow("boxctl", report.versions.boxctlVersion)
                DetailRow("数据接口", report.versions.activeInterface ?: "未识别")
                Text(
                    "导入来源",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    report.versions.source,
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }

        HonkCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconBadge(
                    icon = Icons.Rounded.SystemUpdate,
                    tint = MaterialTheme.colorScheme.primary,
                    background = MaterialTheme.colorScheme.primaryContainer,
                    size = 40.dp,
                    iconSize = 20.dp
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        "运行文件更新",
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 15.sp,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        latestTags?.let { "最新稳定版：Core ${it.first} · boxctl ${it.second}" }
                            ?: "在线检查 Wcoom Core 与本项目控制组件的最新稳定版",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            updateError?.takeIf { it.isNotBlank() }?.let {
                InfoBanner(
                    text = it,
                    icon = Icons.Rounded.ErrorOutline,
                    contentColor = palette.warning,
                    containerColor = palette.warningContainer
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = onCheckUpdates,
                    enabled = !updateChecking && !runtimeBusy,
                    modifier = Modifier.weight(1f).height(44.dp),
                    shape = RoundedCornerShape(13.dp)
                ) {
                    if (updateChecking) {
                        CircularProgressIndicator(modifier = Modifier.size(15.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Rounded.SystemUpdate, null, Modifier.size(18.dp))
                    }
                    Spacer(Modifier.width(5.dp))
                    Text(if (updateChecking) "检查中…" else "检查更新", fontSize = 13.sp, maxLines = 1)
                }
                Button(
                    onClick = onOnlineImport,
                    enabled = !runtimeBusy,
                    modifier = Modifier.weight(1f).height(44.dp),
                    shape = RoundedCornerShape(13.dp)
                ) {
                    Icon(Icons.Rounded.CloudDownload, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(5.dp))
                    Text(if (runtimeBusy) "导入中…" else "在线导入", fontSize = 13.sp, maxLines = 1)
                }
            }
            Text(
                "在线导入只替换运行文件，不覆盖配置，也不自动重启 Core；导入后请重启服务。",
                fontSize = 11.sp,
                lineHeight = 16.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        HonkCard {
            Text(
                "快速操作",
                fontWeight = FontWeight.SemiBold,
                fontSize = 15.sp,
                color = MaterialTheme.colorScheme.onSurface
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = onStart,
                    modifier = Modifier.weight(1f).height(44.dp),
                    shape = RoundedCornerShape(13.dp),
                    contentPadding = PaddingValues(horizontal = 6.dp)
                ) { Text("启动", fontSize = 13.sp) }
                OutlinedButton(
                    onClick = onRestart,
                    modifier = Modifier.weight(1f).height(44.dp),
                    shape = RoundedCornerShape(13.dp),
                    contentPadding = PaddingValues(horizontal = 6.dp)
                ) { Text("重启", fontSize = 13.sp) }
                OutlinedButton(
                    onClick = onStop,
                    modifier = Modifier.weight(1f).height(44.dp),
                    shape = RoundedCornerShape(13.dp),
                    contentPadding = PaddingValues(horizontal = 6.dp)
                ) { Text("停止", fontSize = 13.sp) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = onConfig,
                    modifier = Modifier.weight(1f).height(44.dp),
                    shape = RoundedCornerShape(13.dp)
                ) { Text("配置页", fontSize = 13.sp) }
                OutlinedButton(
                    onClick = onLogs,
                    modifier = Modifier.weight(1f).height(44.dp),
                    shape = RoundedCornerShape(13.dp)
                ) { Text("日志页", fontSize = 13.sp) }
                TextButton(
                    onClick = onRefresh,
                    modifier = Modifier.weight(1f).height(44.dp),
                    contentPadding = PaddingValues(horizontal = 4.dp)
                ) { Text("重新检查", fontSize = 12.sp) }
            }
        }
        Spacer(Modifier.height(6.dp))
    }
}
