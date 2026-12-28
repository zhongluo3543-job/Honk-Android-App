package com.honk.color.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.honk.color.CoreState
import com.honk.color.CoreStatus
import com.honk.color.WifiServiceSettings
import com.honk.color.WifiTriggerRuleSettings

@Composable
fun ServiceScreen(
    modifier: Modifier = Modifier,
    status: CoreStatus,
    serviceBusy: Boolean,
    refreshing: Boolean,
    settings: WifiServiceSettings,
    savedSettings: WifiServiceSettings,
    saving: Boolean,
    onRefresh: () -> Unit,
    onChange: (WifiServiceSettings) -> Unit,
    onDiscard: () -> Unit,
    onSave: () -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onRestart: () -> Unit
) {
    val palette = LocalHonkPalette.current
    val running = status.isRunning
    val dirty = settings != savedSettings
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

    Box(modifier.fillMaxSize().imePadding()) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp)
                .padding(bottom = if (dirty) 96.dp else 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Spacer(Modifier.height(6.dp))
            ScreenHeader(
                title = "服务控制",
                subtitle = "核心启停与 Wi-Fi 自动控制"
            ) {
                if (refreshing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.primary
                    )
                } else {
                    IconButton(onClick = onRefresh, enabled = !serviceBusy) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "刷新核心状态")
                    }
                }
            }

            HonkCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconBadge(
                        icon = when {
                            running -> Icons.Rounded.CheckCircle
                            status.state == CoreState.FAILED -> Icons.Rounded.ErrorOutline
                            else -> Icons.Rounded.PowerSettingsNew
                        },
                        tint = accent,
                        background = accentContainer,
                        size = 48.dp,
                        iconSize = 24.dp
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            when {
                                serviceBusy -> "正在执行操作…"
                                running -> "Honk Core 运行中"
                                status.state == CoreState.STOPPED -> "Honk Core 已停止"
                                status.state == CoreState.FAILED -> "状态读取失败"
                                else -> "状态未知"
                            },
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 16.sp,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            when {
                                running && status.pid != null -> "PID ${status.pid}" + (status.storeKind?.let { " · 配置存储 $it" } ?: "")
                                running -> "透明代理已接管"
                                else -> "停止后设备流量恢复直连"
                            },
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 12.sp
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

                SectionDivider()
                DetailRow("Wi-Fi 监控", when (status.monitorRunning) {
                    true -> "运行中"
                    false -> "已停止"
                    null -> "未知"
                })
                status.wifi?.let { wifi ->
                    DetailRow("当前网络", if (wifi.connected) wifi.ssid else "Wi-Fi 未连接")
                }
                status.datapath?.let { DetailRow("数据路径", it) }

                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (running) {
                        OutlinedButton(
                            onClick = onRestart,
                            enabled = !serviceBusy,
                            modifier = Modifier.weight(1f).height(46.dp),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Icon(Icons.Rounded.Refresh, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("重启")
                        }
                        Button(
                            onClick = onStop,
                            enabled = !serviceBusy,
                            modifier = Modifier.weight(1f).height(46.dp),
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = palette.danger,
                                contentColor = Color.White
                            )
                        ) {
                            Icon(Icons.Rounded.Stop, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("停止")
                        }
                    } else {
                        Button(
                            onClick = onStart,
                            enabled = !serviceBusy,
                            modifier = Modifier.weight(1f).height(46.dp),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            if (serviceBusy) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onPrimary
                                )
                            } else {
                                Icon(Icons.Rounded.PlayArrow, null, Modifier.size(19.dp))
                            }
                            Spacer(Modifier.width(5.dp))
                            Text(if (serviceBusy) "正在启动…" else "启动")
                        }
                    }
                }
            }

            Text(
                "Wi-Fi 触发规则",
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onBackground
            )
            Text(
                "两条配对规则独立生效。SSID 与 BSSID 同时填写时必须同时匹配；单项留空表示不限制该项，两项都留空表示匹配任意网络。",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 12.sp,
                lineHeight = 17.sp
            )

            HonkCard {
                SwitchRow(
                    title = "启用 Wi-Fi 自动控制",
                    description = "关闭后不再根据 Wi-Fi 变化自动启停，手动控制不受影响",
                    checked = settings.enabled,
                    enabled = !saving,
                    onChange = { onChange(settings.copy(enabled = it)) }
                )
            }

            WifiTriggerRuleEditor(
                title = "断开匹配 Wi-Fi 时启动 · 连接时停止",
                subtitle = "匹配网络断开时启动 Core，重新连接时停止 Core",
                rule = settings.disconnectStartConnectStop,
                enabled = !saving,
                onChange = { onChange(settings.copy(disconnectStartConnectStop = it)) }
            )
            WifiTriggerRuleEditor(
                title = "断开匹配 Wi-Fi 时停止 · 连接时启动",
                subtitle = "匹配网络断开时停止 Core，重新连接时启动 Core",
                rule = settings.disconnectStopConnectStart,
                enabled = !saving,
                onChange = { onChange(settings.copy(disconnectStopConnectStart = it)) }
            )

            InfoBanner(
                text = "同一网络事件同时命中两条规则时，停止优先。Wi-Fi A 直接切换到 B 时，先执行 A 断开规则，再执行 B 连接规则。",
                icon = Icons.Rounded.Info
            )
            Spacer(Modifier.height(4.dp))
        }

        if (dirty) {
            Surface(
                modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth(),
                shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
                color = MaterialTheme.colorScheme.surface,
                shadowElevation = 14.dp,
                border = BorderStroke(1.dp, palette.cardBorder)
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "有未保存的更改",
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            "保存将重启 Core",
                            fontSize = 10.sp,
                            maxLines = 1,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    TextButton(onClick = onDiscard, enabled = !saving) { Text("撤销") }
                    Spacer(Modifier.width(4.dp))
                    Button(
                        onClick = onSave,
                        enabled = !saving,
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        if (saving) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(15.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                        } else {
                            Icon(Icons.Rounded.Save, null, Modifier.size(17.dp))
                        }
                        Spacer(Modifier.width(5.dp))
                        Text(if (saving) "保存中…" else "保存规则")
                    }
                }
            }
        }
    }
}

@Composable
private fun WifiTriggerRuleEditor(
    title: String,
    subtitle: String,
    rule: WifiTriggerRuleSettings,
    enabled: Boolean,
    onChange: (WifiTriggerRuleSettings) -> Unit
) {
    HonkCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconBadge(
                icon = Icons.Rounded.Wifi,
                tint = MaterialTheme.colorScheme.primary,
                background = MaterialTheme.colorScheme.primaryContainer,
                size = 40.dp,
                iconSize = 20.dp
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp,
                    lineHeight = 19.sp
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    subtitle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 11.sp,
                    lineHeight = 15.sp
                )
            }
            Spacer(Modifier.width(8.dp))
            Switch(
                checked = rule.enabled,
                onCheckedChange = { onChange(rule.copy(enabled = it)) },
                enabled = enabled
            )
        }
        OutlinedTextField(
            value = rule.ssids,
            onValueChange = { onChange(rule.copy(ssids = it)) },
            modifier = Modifier.fillMaxWidth(),
            enabled = enabled,
            label = { Text("SSID 列表") },
            placeholder = { Text("例如：Home Wi-Fi, test") },
            supportingText = { Text("多个值用英文逗号分隔；留空表示不限制 SSID", fontSize = 10.sp) },
            maxLines = 2,
            shape = RoundedCornerShape(14.dp),
            textStyle = MaterialTheme.typography.bodySmall
        )
        OutlinedTextField(
            value = rule.bssids,
            onValueChange = { onChange(rule.copy(bssids = it)) },
            modifier = Modifier.fillMaxWidth(),
            enabled = enabled,
            label = { Text("BSSID 列表") },
            placeholder = { Text("例如：AA:BB:CC:DD:EE:FF") },
            supportingText = { Text("多个值用英文逗号分隔；留空表示不限制 BSSID", fontSize = 10.sp) },
            maxLines = 2,
            shape = RoundedCornerShape(14.dp),
            textStyle = MaterialTheme.typography.bodySmall
        )
        if (rule.ssids.isBlank() && rule.bssids.isBlank()) {
            Text(
                if (rule.enabled) "当前规则匹配任意 Wi-Fi 网络" else "规则已关闭",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 11.sp
            )
        }
    }
}
