package com.honk.color.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.honk.color.ConfigDiff
import com.honk.color.ConfigHistory
import com.honk.color.RuntimeVersions

@Composable
fun ConfigScreen(
    modifier: Modifier = Modifier,
    config: String,
    savedConfig: String,
    validation: String,
    validating: Boolean,
    saving: Boolean,
    loading: Boolean,
    dirty: Boolean,
    runtimeReady: Boolean,
    runtimeBusy: Boolean,
    backupBusy: Boolean,
    showPostUpdateImport: Boolean,
    history: List<ConfigHistory.Entry>,
    versions: RuntimeVersions?,
    latestTags: Pair<String, String>?,
    updateChecking: Boolean,
    updateError: String?,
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
    onSave: () -> Unit,
    onHistoryLoad: (String) -> Unit,
    onHistoryDelete: (String) -> Unit,
    onRefreshHistory: () -> Unit,
    onCheckUpdates: () -> Unit
) {
    var expandedEditor by rememberSaveable { mutableStateOf(false) }
    var maskSensitive by rememberSaveable { mutableStateOf(false) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var pendingSave by remember { mutableStateOf<ConfigDiff.Summary?>(null) }
    val palette = LocalHonkPalette.current
    val lineCount = if (config.isEmpty()) 0 else config.count { it == '\n' } + 1
    val editorEnabled = !runtimeBusy && !validating && !saving && !loading
    val validationPassed = validation.contains("通过") && !validation.contains("失败")
    val validationFailed = validation.contains("失败") || validation.contains("错误")
    val matchCount = remember(config, searchQuery) {
        if (searchQuery.isBlank()) 0 else Regex(Regex.escape(searchQuery), RegexOption.IGNORE_CASE).findAll(config).count()
    }

    if (pendingSave != null) {
        val summary = pendingSave!!
        AlertDialog(
            onDismissRequest = { pendingSave = null },
            title = { Text("确认保存并应用配置？") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "新增 ${summary.added} 行，删除 ${summary.removed} 行。保存会校检配置；若 Core 正在运行将重启 Core。",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (summary.lines.isNotEmpty()) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 280.dp)
                                    .verticalScroll(rememberScrollState())
                                    .padding(10.dp)
                            ) {
                                summary.lines.forEach { line ->
                                    Text(
                                        (if (line.kind == '+') "+ " else "- ") + ConfigDiff.redact(line.text),
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 10.sp,
                                        lineHeight = 14.sp,
                                        color = if (line.kind == '+') palette.success else palette.danger
                                    )
                                }
                                if (summary.truncated) {
                                    Text("… 仅显示前 ${summary.lines.size} 行差异", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                    Text("差异中的密钥已打码。", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingSave = null
                    onSave()
                }) { Text("确认保存") }
            },
            dismissButton = { TextButton(onClick = { pendingSave = null }) { Text("继续编辑") } }
        )
    }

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
                IconButton(onClick = { maskSensitive = !maskSensitive }) {
                    Icon(
                        if (maskSensitive) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                        contentDescription = if (maskSensitive) "显示敏感信息" else "隐藏敏感信息"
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
                value = searchQuery,
                onValueChange = { searchQuery = it },
                modifier = Modifier.fillMaxWidth(),
                enabled = editorEnabled,
                singleLine = true,
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                placeholder = { Text("搜索配置", fontSize = 13.sp) },
                trailingIcon = {
                    if (searchQuery.isNotBlank()) {
                        Text(
                            if (matchCount > 0) "$matchCount 处" else "无匹配",
                            fontSize = 11.sp,
                            color = if (matchCount > 0) MaterialTheme.colorScheme.primary else palette.warning,
                            modifier = Modifier.padding(end = 10.dp)
                        )
                    }
                },
                shape = RoundedCornerShape(14.dp),
                textStyle = MaterialTheme.typography.bodySmall
            )
            CodeEditor(
                value = config,
                onValueChange = onConfigChange,
                enabled = editorEnabled,
                placeholder = if (loading) "正在读取配置…" else "导入 config.dae 后在此编辑",
                maskSensitive = maskSensitive,
                searchQuery = searchQuery,
                modifier = Modifier.fillMaxWidth().height(280.dp)
            )
            Text(
                if (maskSensitive) "敏感信息已打码显示；实际保存内容不会被修改。" else "点击右上角眼睛图标可对节点 URI 与 secret 打码显示。",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 10.sp
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(
                    onClick = onValidate,
                    enabled = editorEnabled && config.isNotBlank(),
                    modifier = Modifier.weight(1f).height(46.dp),
                    shape = RoundedCornerShape(14.dp),
                    contentPadding = PaddingValues(horizontal = 6.dp)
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
                    onClick = {
                        if (dirty && savedConfig != config) {
                            pendingSave = ConfigDiff.summarize(savedConfig, config)
                        } else onSave()
                    },
                    enabled = editorEnabled && config.isNotBlank(),
                    modifier = Modifier.weight(1f).height(46.dp),
                    shape = RoundedCornerShape(14.dp),
                    contentPadding = PaddingValues(horizontal = 6.dp)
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
                "保存前会先调用已导入的 Honk Core 执行配置检查；检查失败不会覆盖当前配置。有改动时会先显示差异摘要。",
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

        // Local config history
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
                        "历史版本",
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 15.sp,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        "每次成功保存后自动保留上一版（最多 12 份）",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 11.sp
                    )
                }
                IconButton(onClick = onRefreshHistory) {
                    Icon(Icons.Rounded.Refresh, contentDescription = "刷新历史版本")
                }
            }
            if (history.isEmpty()) {
                Text("暂无历史版本；首次成功保存配置后会出现。", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                history.take(6).forEach { entry ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                ConfigHistory.formatTime(entry.timestamp),
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                "${entry.lines} 行 · ${"%.1f".format(entry.sizeBytes / 1024.0)} KB",
                                fontSize = 10.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        TextButton(onClick = { onHistoryLoad(entry.name) }) { Text("载入", fontSize = 12.sp) }
                        IconButton(onClick = { onHistoryDelete(entry.name) }) {
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = "删除历史版本", modifier = Modifier.size(18.dp))
                        }
                    }
                }
                Text(
                    "载入只会替换编辑区内容，校检并确认保存前不会应用。",
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // Runtime info & update check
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
            versions?.let { v ->
                SectionDivider()
                DetailRow("App 版本", v.appVersion)
                DetailRow("Core 版本", v.coreVersion)
                DetailRow("boxctl", v.boxctlVersion)
                DetailRow("导入来源", v.source.lineSequence().joinToString("；") { it.trim() }.ifBlank { "未知" })
            }
            Text(
                "APK 仅包含控制界面，不内置 Core。首次使用或升级 Core 时，可在线获取最新稳定版，或导入本地 ZIP 运行包。导入前会校验 SHA-256 与 ARM64 架构。",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 12.sp,
                lineHeight = 17.sp
            )
            latestTags?.let { tags ->
                InfoBanner(
                    text = "最新稳定版：Core ${tags.first} · boxctl ${tags.second}",
                    icon = Icons.Rounded.SystemUpdate
                )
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
                    Text(if (runtimeBusy) "处理中…" else "在线导入", fontSize = 13.sp, maxLines = 1)
                }
            }
            OutlinedButton(
                onClick = onLocalRuntimeImport,
                enabled = !runtimeBusy,
                modifier = Modifier.fillMaxWidth().height(44.dp),
                shape = RoundedCornerShape(13.dp)
            ) {
                Icon(Icons.Rounded.FolderOpen, null, Modifier.size(18.dp))
                Spacer(Modifier.width(5.dp))
                Text("本地导入 ZIP 运行包")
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
                    Text(if (backupBusy) "处理中…" else "导出完整备份", fontSize = 12.sp, maxLines = 1)
                }
                Button(
                    onClick = onRestore,
                    enabled = !backupBusy,
                    modifier = Modifier.weight(1f).height(44.dp),
                    shape = RoundedCornerShape(13.dp)
                ) {
                    Icon(Icons.Rounded.Restore, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("恢复备份", fontSize = 12.sp, maxLines = 1)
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
                        IconButton(onClick = { maskSensitive = !maskSensitive }) {
                            Icon(
                                if (maskSensitive) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                contentDescription = if (maskSensitive) "显示敏感信息" else "隐藏敏感信息"
                            )
                        }
                        TextButton(onClick = { expandedEditor = false }) { Text("完成") }
                    }
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = editorEnabled,
                        singleLine = true,
                        leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                        placeholder = { Text("搜索配置", fontSize = 13.sp) },
                        trailingIcon = {
                            if (searchQuery.isNotBlank()) {
                                Text(
                                    if (matchCount > 0) "$matchCount 处" else "无匹配",
                                    fontSize = 11.sp,
                                    color = if (matchCount > 0) MaterialTheme.colorScheme.primary else palette.warning,
                                    modifier = Modifier.padding(end = 10.dp)
                                )
                            }
                        },
                        shape = RoundedCornerShape(12.dp),
                        textStyle = MaterialTheme.typography.bodySmall
                    )
                    CodeEditor(
                        value = config,
                        onValueChange = onConfigChange,
                        enabled = editorEnabled,
                        placeholder = "在此编辑完整 config.dae",
                        maskSensitive = maskSensitive,
                        searchQuery = searchQuery,
                        modifier = Modifier.fillMaxWidth().weight(1f)
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = onValidate,
                            enabled = editorEnabled && config.isNotBlank(),
                            modifier = Modifier.weight(1f).height(46.dp),
                            shape = RoundedCornerShape(12.dp)
                        ) { Text(if (validating) "校检中…" else "校检配置", fontSize = 14.sp, maxLines = 1) }
                        Button(
                            onClick = {
                                if (dirty && savedConfig != config) {
                                    expandedEditor = false
                                    pendingSave = ConfigDiff.summarize(savedConfig, config)
                                } else onSave()
                            },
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
private fun CodeEditor(
    value: String,
    onValueChange: (String) -> Unit,
    enabled: Boolean,
    placeholder: String,
    maskSensitive: Boolean,
    searchQuery: String,
    modifier: Modifier = Modifier
) {
    val palette = LocalHonkPalette.current
    val lineCount = if (value.isEmpty()) 1 else value.count { it == '\n' } + 1
    val lineNumbers = remember(lineCount) { (1..lineCount).joinToString("\n") }
    val lineHeight = 18.sp
    val textStyle = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontSize = 12.sp,
        lineHeight = lineHeight,
        color = MaterialTheme.colorScheme.onSurface
    )
    val scroll = rememberScrollState()
    val colors = ConfigHighlightColors(
        keyword = MaterialTheme.colorScheme.primary,
        comment = MaterialTheme.colorScheme.onSurfaceVariant,
        string = palette.warning,
        matchBackground = palette.warningContainer,
        matchText = palette.warning,
        normal = MaterialTheme.colorScheme.onSurface
    )
    val activeTransformation = remember(maskSensitive, searchQuery, colors) {
        ConfigHighlightTransformation(maskSensitive, searchQuery, colors)
    }
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Box(Modifier.fillMaxSize().verticalScroll(scroll)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 10.dp)) {
                Text(
                    lineNumbers,
                    style = textStyle.copy(
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                        textAlign = TextAlign.End
                    ),
                    modifier = Modifier.width(34.dp)
                )
                Spacer(Modifier.width(10.dp))
                Box(Modifier.weight(1f)) {
                    if (value.isNotEmpty() || enabled) {
                        BasicTextField(
                            value = value,
                            onValueChange = onValueChange,
                            enabled = enabled,
                            textStyle = textStyle,
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            visualTransformation = activeTransformation,
                            keyboardOptions = KeyboardOptions(
                                capitalization = KeyboardCapitalization.None,
                                autoCorrectEnabled = false
                            ),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    if (value.isEmpty()) {
                        Text(
                            placeholder,
                            style = textStyle.copy(color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f))
                        )
                    }
                }
            }
        }
    }
}

private data class ConfigHighlightColors(
    val keyword: Color,
    val comment: Color,
    val string: Color,
    val matchBackground: Color,
    val matchText: Color,
    val normal: Color
)

private class ConfigHighlightTransformation(
    private val maskSensitive: Boolean,
    private val query: String,
    private val colors: ConfigHighlightColors
) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val source = if (maskSensitive) ConfigDiff.maskPreservingLength(text.text) else text.text
        val annotated = buildAnnotatedString {
            append(source)
            if (colors.normal != Color.Unspecified) {
                addStyle(SpanStyle(color = colors.normal), 0, source.length)
            }
            val keywordRegex = Regex("""(?m)^[ \t]*(global|dns|routing|group|subscription|experimental|clash_api|datapath|native_api|wan_interface|dial_mode|ipversion_prefer|route|fallback|policy|filter|default|external_controller|external_ui|secret|enabled|listen|config_write)\b""")
            keywordRegex.findAll(source).forEach { m ->
                val range = m.groups[1]?.range ?: return@forEach
                if (colors.keyword != Color.Unspecified) {
                    addStyle(SpanStyle(color = colors.keyword, fontWeight = FontWeight.SemiBold), range.first, range.last + 1)
                }
            }
            Regex("""(?m)#[^\n]*""").findAll(source).forEach { m ->
                if (colors.comment != Color.Unspecified) {
                    addStyle(SpanStyle(color = colors.comment), m.range.first, m.range.last + 1)
                }
            }
            Regex("'[^'\\n]*'|\"[^\"\\n]*\"").findAll(source).forEach { m ->
                if (colors.string != Color.Unspecified) {
                    addStyle(SpanStyle(color = colors.string), m.range.first, m.range.last + 1)
                }
            }
            if (query.isNotBlank()) {
                Regex(Regex.escape(query), RegexOption.IGNORE_CASE).findAll(source).forEach { m ->
                    if (colors.matchBackground != Color.Unspecified) {
                        addStyle(
                            SpanStyle(background = colors.matchBackground, color = colors.matchText, fontWeight = FontWeight.SemiBold),
                            m.range.first,
                            m.range.last + 1
                        )
                    }
                }
            }
        }
        return TransformedText(annotated, OffsetMapping.Identity)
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
