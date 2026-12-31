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
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material.icons.rounded.WifiTethering
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.honk.color.ServiceEvent
import com.honk.color.WifiRuleEvaluation
import com.honk.color.WifiRuleMatcher
import com.honk.color.WifiServiceSettings
import com.honk.color.WifiSummary
import com.honk.color.WifiTriggerRuleSettings

@Composable
fun ServiceScreen(
    modifier: Modifier = Modifier,
    settings: WifiServiceSettings,
    savedSettings: WifiServiceSettings,
    saving: Boolean,
    wifi: WifiSummary?,
    recentEvents: List<ServiceEvent>,
    onChange: (WifiServiceSettings) -> Unit,
    onDiscard: () -> Unit,
    onSave: () -> Unit
) {
    val palette = LocalHonkPalette.current
    val dirty = settings != savedSettings
    val enabledRuleCount = listOf(
        settings.disconnectStartConnectStop,
        settings.disconnectStopConnectStart
    ).count { it.enabled }
    val evalRule1 = WifiRuleMatcher.evaluate(
        settings.disconnectStartConnectStop,
        wifi,
        actionWhenConnected = "停止 Core",
        actionWhenDisconnected = "启动 Core"
    )
    val evalRule2 = WifiRuleMatcher.evaluate(
        settings.disconnectStopConnectStart,
        wifi,
        actionWhenConnected = "启动 Core",
        actionWhenDisconnected = "停止 Core"
    )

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
                title = "自动控制",
                subtitle = "按 Wi-Fi 连接状态自动启停 Honk Core"
            )

            HonkCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconBadge(
                        icon = Icons.Rounded.WifiTethering,
                        tint = if (settings.enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        background = if (settings.enabled) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                        size = 46.dp,
                        iconSize = 23.dp
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "Wi-Fi 自动控制",
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 16.sp,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Spacer(Modifier.width(8.dp))
                            StatusBadge(
                                text = if (settings.enabled) "已启用" else "已关闭",
                                contentColor = if (settings.enabled) palette.success else MaterialTheme.colorScheme.onSurfaceVariant,
                                containerColor = if (settings.enabled) palette.successContainer else MaterialTheme.colorScheme.surfaceVariant
                            )
                        }
                        Spacer(Modifier.height(3.dp))
                        Text(
                            if (settings.enabled) {
                                "已启用 $enabledRuleCount / 2 条触发规则；手动启停不受影响"
                            } else {
                                "当前仅手动控制，不响应 Wi-Fi 状态变化"
                            },
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 12.sp,
                            lineHeight = 17.sp
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Switch(
                        checked = settings.enabled,
                        onCheckedChange = { onChange(settings.copy(enabled = it)) },
                        enabled = !saving
                    )
                }
            }

            // Live Wi-Fi state and rule match preview
            HonkCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconBadge(
                        icon = if (wifi?.connected == true) Icons.Rounded.Wifi else Icons.Rounded.WifiOff,
                        tint = if (wifi?.connected == true) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        background = if (wifi?.connected == true) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                        size = 40.dp,
                        iconSize = 20.dp
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            "当前 Wi-Fi",
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 14.sp,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        when {
                            wifi == null -> Text(
                                "暂未读取到 Wi-Fi 状态（Core 未运行或状态刷新中）",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 11.sp
                            )
                            wifi.connected -> Text(
                                "${wifi.ssid} · ${wifi.bssid}",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            else -> Text(
                                "未连接 Wi-Fi（当前可能使用移动数据）",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 11.sp
                            )
                        }
                    }
                }
                SectionDivider()
                RulePreviewRow("规则 1", evalRule1)
                RulePreviewRow("规则 2", evalRule2)
            }

            SectionTitle(
                title = "Wi-Fi 触发规则",
                subtitle = "两条规则独立生效。SSID 与 BSSID 同时填写时必须同时匹配；单项留空表示不限制该项，两项都留空表示匹配任意网络。"
            )

            WifiTriggerRuleEditor(
                index = 1,
                icon = Icons.Rounded.WifiOff,
                title = "断开匹配 Wi-Fi 时启动 · 连接时停止",
                subtitle = "匹配网络断开时启动 Core，重新连接时停止 Core",
                rule = settings.disconnectStartConnectStop,
                evaluation = evalRule1,
                enabled = !saving,
                onChange = { onChange(settings.copy(disconnectStartConnectStop = it)) }
            )
            WifiTriggerRuleEditor(
                index = 2,
                icon = Icons.Rounded.Wifi,
                title = "断开匹配 Wi-Fi 时停止 · 连接时启动",
                subtitle = "匹配网络断开时停止 Core，重新连接时启动 Core",
                rule = settings.disconnectStopConnectStart,
                evaluation = evalRule2,
                enabled = !saving,
                onChange = { onChange(settings.copy(disconnectStopConnectStart = it)) }
            )

            InfoBanner(
                text = "同一网络事件同时命中两条规则时，停止优先。Wi-Fi A 直接切换到 B 时，先执行 A 断开规则，再执行 B 连接规则。",
                icon = Icons.Rounded.Info
            )

            HonkCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconBadge(
                        icon = Icons.Rounded.History,
                        tint = MaterialTheme.colorScheme.primary,
                        background = MaterialTheme.colorScheme.primaryContainer,
                        size = 40.dp,
                        iconSize = 20.dp
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            "最近服务记录",
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 14.sp,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            "来自 runs.log 的最近启停记录",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 11.sp
                        )
                    }
                }
                if (recentEvents.isEmpty()) {
                    Text(
                        "暂无记录",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    recentEvents.forEach { event ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    event.text,
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    event.time,
                                    fontSize = 10.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            StatusBadge(
                                text = event.kind,
                                contentColor = when (event.kind) {
                                    "停止" -> palette.warning
                                    "启动失败" -> palette.danger
                                    else -> palette.success
                                },
                                containerColor = when (event.kind) {
                                    "停止" -> palette.warningContainer
                                    "启动失败" -> palette.dangerContainer
                                    else -> palette.successContainer
                                }
                            )
                        }
                    }
                }
            }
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
                            overflow = TextOverflow.Ellipsis,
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
private fun RulePreviewRow(label: String, evaluation: WifiRuleEvaluation) {
    val palette = LocalHonkPalette.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            label,
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(52.dp)
        )
        Column(Modifier.weight(1f)) {
            Text(
                evaluation.detail,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
        Spacer(Modifier.width(8.dp))
        StatusBadge(
            text = when {
                !evaluation.enabled -> "已关闭"
                evaluation.matched -> "命中"
                else -> "未命中"
            },
            contentColor = when {
                !evaluation.enabled -> MaterialTheme.colorScheme.onSurfaceVariant
                evaluation.matched -> palette.success
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            },
            containerColor = when {
                !evaluation.enabled -> MaterialTheme.colorScheme.surfaceVariant
                evaluation.matched -> palette.successContainer
                else -> MaterialTheme.colorScheme.surfaceVariant
            }
        )
    }
}

@Composable
private fun WifiTriggerRuleEditor(
    index: Int,
    icon: ImageVector,
    title: String,
    subtitle: String,
    rule: WifiTriggerRuleSettings,
    evaluation: WifiRuleEvaluation,
    enabled: Boolean,
    onChange: (WifiTriggerRuleSettings) -> Unit
) {
    val palette = LocalHonkPalette.current
    HonkCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconBadge(
                icon = icon,
                tint = if (rule.enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                background = if (rule.enabled) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                size = 40.dp,
                iconSize = 20.dp
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    "规则 $index",
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Medium,
                    fontSize = 10.sp,
                    letterSpacing = 0.4.sp
                )
                Spacer(Modifier.height(2.dp))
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

        Row(verticalAlignment = Alignment.CenterVertically) {
            StatusBadge(
                text = when {
                    !evaluation.enabled -> "规则已关闭"
                    evaluation.matched -> "当前网络命中"
                    else -> "当前网络未命中"
                },
                contentColor = when {
                    !evaluation.enabled -> MaterialTheme.colorScheme.onSurfaceVariant
                    evaluation.matched -> palette.success
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                },
                containerColor = when {
                    !evaluation.enabled -> MaterialTheme.colorScheme.surfaceVariant
                    evaluation.matched -> palette.successContainer
                    else -> MaterialTheme.colorScheme.surfaceVariant
                }
            )
            Spacer(Modifier.width(8.dp))
            Text(
                if (evaluation.enabled) "触发动作：${evaluation.action}" else "不参与自动启停",
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        if (!rule.enabled) {
            InfoBanner(
                text = "规则已关闭，不会参与自动启停",
                icon = Icons.Rounded.Info,
                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                padding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 8.dp)
            )
        } else if (rule.ssids.isBlank() && rule.bssids.isBlank()) {
            InfoBanner(
                text = "未填写 SSID 与 BSSID，将匹配任意 Wi-Fi 网络",
                icon = Icons.Rounded.Info,
                contentColor = palette.warning,
                containerColor = palette.warningContainer,
                padding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 8.dp)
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
    }
}
