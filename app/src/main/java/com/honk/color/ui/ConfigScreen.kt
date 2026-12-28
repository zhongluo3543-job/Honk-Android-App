package com.honk.color.ui

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

@Composable
fun ConfigScreen(
    modifier: Modifier = Modifier,
    config: String,
    validation: String,
    validating: Boolean,
    saving: Boolean,
    loading: Boolean,
    dirty: Boolean,
    runtimeReady: Boolean,
    runtimeBusy: Boolean,
    backupBusy: Boolean,
    showPostUpdateImport: Boolean,
    onBackup: () -> Unit,
    onRestore: () -> Unit,
    onOnlineRuntimeImport: () -> Unit,
    onLocalRuntimeImport: () -> Unit,
    onDismissPostUpdateImport: () -> Unit,
    onPostUpdateImport: () -> Unit,
    onConfigChange: (String) -> Unit,
    onImport: () -> Unit,
    onExport: () -> Unit,
    onLoad: () -> Unit,
    onRevert: () -> Unit,
    onValidate: () -> Unit,
    onSave: () -> Unit
) {
    var expandedEditor by rememberSaveable { mutableStateOf(false) }
    val palette = LocalHonkPalette.current
    val lineCount = if (config.isEmpty()) 0 else config.count { it == '\n' } + 1
    val editorEnabled = !runtimeBusy && !validating && !saving && !loading
    val validationPassed = validation.contains("通过") && !validation.contains("失败")
    val validationFailed = validation.contains("失败") || validation.contains("错误")

    Column(
        modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .imePadding()
            .padding(horizontal = 18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Spacer(Modifier.height(6.dp))
        ScreenHeader(
            title = "配置管理",
            subtitle = if (dirty) "有未保存的修改" else "/data/adb/honk-only/config.dae",
            subtitleColor = if (dirty) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
        ) {
            if (loading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.primary
                )
            } else {
                IconButton(onClick = onLoad, enabled = editorEnabled) {
                    Icon(Icons.Rounded.Refresh, contentDescription = "重新读取")
                }
            }
        }

        validationBanner(
            validation = validation,
            validating = validating,
            validationPassed = validationPassed,
            validationFailed = validationFailed,
            palette = palette
        )

        HonkCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "配置编辑器",
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 15.sp,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        "$lineCount 行 · ${config.length} 字符",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 11.sp
                    )
                }
                TextButton(
                    onClick = { expandedEditor = true },
                    enabled = !runtimeBusy && !validating && !saving
                ) {
                    Icon(Icons.Rounded.Edit, null, Modifier.size(17.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("全屏编辑")
                }
            }
            if (dirty) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    StatusBadge(
                        text = "有未保存的修改",
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        containerColor = MaterialTheme.colorScheme.primaryContainer
                    )
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = onRevert, enabled = editorEnabled) {
                        Text("撤销修改", fontSize = 12.sp)
                    }
                }
            }
            OutlinedTextField(
                value = config,
                onValueChange = onConfigChange,
                modifier = Modifier.fillMaxWidth().height(260.dp),
                enabled = editorEnabled,
                placeholder = { Text(if (loading) "正在读取配置…" else "导入 config.dae 后在此编辑") },
                textStyle = MaterialTheme.typography.bodyMedium.copy(
                    fontFamily = FontFamily.Monospace,
                    fontSize = 13.sp,
                    lineHeight = 19.sp
                ),
                shape = RoundedCornerShape(16.dp),
                maxLines = Int.MAX_VALUE,
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.None,
                    autoCorrectEnabled = false
                )
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(
                    onClick = onValidate,
                    enabled = editorEnabled && config.isNotBlank(),
                    modifier = Modifier.weight(1f).height(46.dp),
                    shape = RoundedCornerShape(14.dp),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 6.dp)
                ) {
                    if (validating) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(15.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.primary
                        )
                    } else {
                        Icon(Icons.Rounded.CheckCircle, null, Modifier.size(17.dp))
                    }
                    Spacer(Modifier.width(5.dp))
                    Text(if (validating) "校检中…" else "校检配置", fontSize = 14.sp, maxLines = 1)
                }
                Button(
                    onClick = onSave,
                    enabled = editorEnabled && config.isNotBlank(),
                    modifier = Modifier.weight(1f).height(46.dp),
                    shape = RoundedCornerShape(14.dp),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 6.dp)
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
                    Text(if (saving) "保存中…" else "校检并保存", fontSize = 14.sp, maxLines = 1)
                }
            }
            Text(
                "保存前会先调用已导入的 Honk Core 执行配置检查；检查失败不会覆盖当前配置。",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 10.sp
            )
        }

        HonkCard {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(
                    onClick = onImport,
                    enabled = editorEnabled,
                    modifier = Modifier.weight(1f).height(44.dp),
                    shape = RoundedCornerShape(13.dp)
                ) {
                    Icon(Icons.Rounded.FileOpen, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("导入配置")
                }
                OutlinedButton(
                    onClick = onExport,
                    enabled = !loading && config.isNotBlank(),
                    modifier = Modifier.weight(1f).height(44.dp),
                    shape = RoundedCornerShape(13.dp)
                ) {
                    Icon(Icons.Rounded.FileDownload, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("导出配置")
                }
            }
            Text(
                "导入只会进入编辑区，校检并保存前不会覆盖当前配置。",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 11.sp
            )
        }

        HonkCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconBadge(
                    icon = Icons.Rounded.Memory,
                    tint = MaterialTheme.colorScheme.primary,
                    background = MaterialTheme.colorScheme.primaryContainer,
                    size = 42.dp,
                    iconSize = 21.dp
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        "Core 运行环境",
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 15.sp,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        if (runtimeReady) "已安装，可在线更新或导入本地包" else "尚未安装，请先导入运行包",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 11.sp
                    )
                }
                StatusBadge(
                    text = if (runtimeReady) "已安装" else "未安装",
                    contentColor = if (runtimeReady) palette.success else MaterialTheme.colorScheme.onSurfaceVariant,
                    containerColor = if (runtimeReady) palette.successContainer else MaterialTheme.colorScheme.surfaceVariant
                )
            }
            Text(
                "APK 仅包含控制界面，不内置 Core。首次使用或升级 Core 时，可在线获取最新稳定版，或导入本地 ZIP 运行包。导入前会校验 SHA-256 与 ARM64 架构。",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 12.sp,
                lineHeight = 17.sp
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = onOnlineRuntimeImport,
                    enabled = !runtimeBusy,
                    modifier = Modifier.weight(1f).height(44.dp),
                    shape = RoundedCornerShape(13.dp)
                ) {
                    if (runtimeBusy) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(15.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary
                        )
                    } else {
                        Icon(Icons.Rounded.CloudDownload, null, Modifier.size(18.dp))
                    }
                    Spacer(Modifier.width(5.dp))
                    Text(if (runtimeBusy) "处理中…" else "在线导入")
                }
                OutlinedButton(
                    onClick = onLocalRuntimeImport,
                    enabled = !runtimeBusy,
                    modifier = Modifier.weight(1f).height(44.dp),
                    shape = RoundedCornerShape(13.dp)
                ) {
                    Icon(Icons.Rounded.FolderOpen, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("本地导入")
                }
            }
        }

        HonkCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "备份与恢复",
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 15.sp,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        "包含 config.dae、Wi-Fi 触发规则与面板密钥",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 11.sp
                    )
                }
            }
            Text(
                "恢复前会校验备份，并在确认后覆盖对应设置；不会备份或替换 Core 二进制。",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 12.sp,
                lineHeight = 17.sp
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = onBackup,
                    enabled = !backupBusy,
                    modifier = Modifier.weight(1f).height(44.dp),
                    shape = RoundedCornerShape(13.dp)
                ) {
                    Icon(Icons.Rounded.Archive, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(5.dp))
                    Text(if (backupBusy) "处理中…" else "导出完整备份")
                }
                Button(
                    onClick = onRestore,
                    enabled = !backupBusy,
                    modifier = Modifier.weight(1f).height(44.dp),
                    shape = RoundedCornerShape(13.dp)
                ) {
                    Icon(Icons.Rounded.Restore, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("恢复备份")
                }
            }
            InfoBanner(
                text = "备份文件包含 Clash 访问密钥，请妥善保管。",
                icon = Icons.Rounded.Info
            )
        }

        if (showPostUpdateImport) {
            HonkCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconBadge(
                        icon = Icons.Rounded.FileOpen,
                        tint = palette.warning,
                        background = palette.warningContainer,
                        size = 40.dp,
                        iconSize = 20.dp
                    )
                    Spacer(Modifier.width(12.dp))
                    Text(
                        "APK 已更新",
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 15.sp,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
                Text(
                    "现有 Root 配置通常会保留，不需要重新导入。如需恢复之前导出的 config.dae 备份，可在此选择文件；导入只会进入编辑区，校检并保存前不会覆盖当前配置。",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 12.sp,
                    lineHeight = 17.sp
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = onDismissPostUpdateImport,
                        modifier = Modifier.weight(1f).height(42.dp),
                        shape = RoundedCornerShape(12.dp)
                    ) { Text("稍后") }
                    Button(
                        onClick = onPostUpdateImport,
                        modifier = Modifier.weight(1f).height(42.dp),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Rounded.FileOpen, null, Modifier.size(17.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("更新后导入")
                    }
                }
            }
        }
        Spacer(Modifier.height(6.dp))
    }

    if (expandedEditor) {
        Dialog(
            onDismissRequest = { expandedEditor = false },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Surface(
                modifier = Modifier.fillMaxSize().padding(10.dp),
                shape = RoundedCornerShape(22.dp),
                color = MaterialTheme.colorScheme.surface
            ) {
                Column(
                    Modifier.fillMaxSize().imePadding().padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                "编辑 config.dae",
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 16.sp,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                "$lineCount 行 · ${config.length} 字符" + if (dirty) " · 有未保存的修改" else "",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 11.sp
                            )
                        }
                        TextButton(onClick = { expandedEditor = false }) { Text("完成") }
                    }
                    OutlinedTextField(
                        value = config,
                        onValueChange = onConfigChange,
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        enabled = editorEnabled,
                        placeholder = { Text("在此编辑完整 config.dae") },
                        textStyle = MaterialTheme.typography.bodyMedium.copy(
                            fontFamily = FontFamily.Monospace,
                            lineHeight = 21.sp
                        ),
                        shape = RoundedCornerShape(14.dp),
                        maxLines = Int.MAX_VALUE,
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.None,
                            autoCorrectEnabled = false
                        )
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = onValidate,
                            enabled = editorEnabled && config.isNotBlank(),
                            modifier = Modifier.weight(1f).height(46.dp),
                            shape = RoundedCornerShape(12.dp)
                        ) { Text(if (validating) "校检中…" else "校检配置", fontSize = 14.sp, maxLines = 1) }
                        Button(
                            onClick = onSave,
                            enabled = editorEnabled && config.isNotBlank(),
                            modifier = Modifier.weight(1f).height(46.dp),
                            shape = RoundedCornerShape(12.dp)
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
                            Spacer(Modifier.width(4.dp))
                            Text(if (saving) "保存中…" else "校检并保存", fontSize = 14.sp, maxLines = 1)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun validationBanner(
    validation: String,
    validating: Boolean,
    validationPassed: Boolean,
    validationFailed: Boolean,
    palette: HonkPalette
) {
    val contentColor = when {
        validating -> MaterialTheme.colorScheme.onSurfaceVariant
        validationPassed -> palette.success
        validationFailed -> palette.danger
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val containerColor = when {
        validating -> MaterialTheme.colorScheme.surfaceVariant
        validationPassed -> palette.successContainer
        validationFailed -> palette.dangerContainer
        else -> MaterialTheme.colorScheme.surfaceVariant
    }
    Surface(shape = RoundedCornerShape(14.dp), color = containerColor, modifier = Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (validating) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                    color = contentColor
                )
            } else {
                Icon(
                    when {
                        validationPassed -> Icons.Rounded.CheckCircle
                        validationFailed -> Icons.Rounded.ErrorOutline
                        else -> Icons.Rounded.Info
                    },
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(18.dp)
                )
            }
            Spacer(Modifier.width(8.dp))
            Text(
                if (validating) "正在调用 Honk Core 校检…" else validation,
                color = if (validationPassed || validationFailed) contentColor else MaterialTheme.colorScheme.onSurface,
                fontSize = 12.sp,
                modifier = Modifier.weight(1f)
            )
        }
    }
}
