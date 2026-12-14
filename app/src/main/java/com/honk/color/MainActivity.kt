package com.honk.color

import android.os.Bundle
import android.net.Uri
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.setContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.foundation.text.KeyboardOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import com.honk.color.service.HonkServiceController

private val Blue = Color(0xFF356AE6)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        RootRuntime.attach(this)
        setContent { HonkApp() }
    }
}

@Composable
private fun HonkApp() {
    var tab by remember { mutableIntStateOf(0) }
    var status by remember { mutableStateOf("正在检查 Root 与运行环境…") }
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var runtimeReady by remember { mutableStateOf(false) }
    var config by remember { mutableStateOf("") }
    var logs by remember { mutableStateOf("日志尚未读取") }
    var logSource by rememberSaveable { mutableStateOf("all") }
    var wifiSettings by remember { mutableStateOf(WifiServiceSettings()) }
    var wifiSaving by remember { mutableStateOf(false) }
    var validation by remember { mutableStateOf("尚未校检") }
    var validating by remember { mutableStateOf(false) }
    var configDirty by remember { mutableStateOf(false) }
    var showPostUpdateImport by remember { mutableStateOf(false) }
    var trafficConfig by remember { mutableStateOf("") }
    var trafficSamples by remember { mutableStateOf<List<TrafficPoint>>(emptyList()) }
    var trafficStatus by remember { mutableStateOf("等待核心启动") }
    var uploadRate by remember { mutableStateOf(0L) }
    var downloadRate by remember { mutableStateOf(0L) }
    var pendingBackup by remember { mutableStateOf<AppBackupSnapshot?>(null) }
    var backupBusy by remember { mutableStateOf(false) }
    var showStopConfirmation by rememberSaveable { mutableStateOf(false) }
    var showDiscardConfirmation by rememberSaveable { mutableStateOf(false) }
    var discardAction by rememberSaveable { mutableStateOf("load") }
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    fun reloadConfig() {
        scope.launch {
            busy = true
            try {
                val loaded = withContext(Dispatchers.IO) { HonkServiceController.readConfig() }
                if (loaded.ok) {
                    config = loaded.output
                    trafficConfig = loaded.output
                    configDirty = false
                    validation = "已重新读取"
                } else message = loaded.output
            } finally { busy = false }
        }
    }

    val importConfigLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) scope.launch {
            try {
                val imported = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } ?: error("无法读取所选文件")
                }
                config = imported; configDirty = true; validation = "已导入配置，尚未校检"; message = "配置已导入编辑区；校检通过后再保存"
            } catch (error: Exception) { message = "导入失败：" + (error.message ?: "unknown") }
        }
    }

    val runtimeBundleLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) scope.launch {
            busy = true; message = "正在读取并校验本地 Core 运行包…"
            try {
                val imported = withContext(Dispatchers.IO) { context.contentResolver.openInputStream(uri)?.use { RuntimeImportManager.importLocalZip(context, it) } ?: error("无法读取运行包") }
                val deployed = withContext(Dispatchers.IO) { HonkServiceController.installRuntime() }
                if (!deployed.ok) error(deployed.output)
                runtimeReady = true; status = withContext(Dispatchers.IO) { HonkServiceController.status().output }
                config = withContext(Dispatchers.IO) { HonkServiceController.readConfig().output }; trafficConfig = config; configDirty = false; message = "$imported；运行文件已部署"
            } catch (error: Exception) { message = "本地导入失败：" + (error.message ?: "unknown") } finally { busy = false }
        }
    }

    fun importLatestRuntime() { scope.launch {
        busy = true; message = "正在连接 Core Release 并下载运行文件…"
        try {
            val downloaded = withContext(Dispatchers.IO) { RuntimeImportManager.importLatest(context) }
            val deployed = withContext(Dispatchers.IO) { HonkServiceController.installRuntime() }
            if (!deployed.ok) error(deployed.output)
            runtimeReady = true; status = withContext(Dispatchers.IO) { HonkServiceController.status().output }
            config = withContext(Dispatchers.IO) { HonkServiceController.readConfig().output }; trafficConfig = config; configDirty = false; message = "$downloaded；运行文件已部署"
        } catch (error: Exception) { message = "在线导入失败：" + (error.message ?: "unknown") } finally { busy = false }
    } }

    val exportConfigLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri: Uri? ->
        if (uri != null) scope.launch {
            try {
                withContext(Dispatchers.IO) { context.contentResolver.openOutputStream(uri)?.use { it.write(config.toByteArray(Charsets.UTF_8)) } ?: error("无法写入目标文件") }
                message = "配置已导出"
            } catch (error: Exception) { message = "导出失败：" + (error.message ?: "unknown") }
        }
    }

    val exportBackupLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri: Uri? ->
        if (uri != null) scope.launch {
            backupBusy = true
            try {
                val currentConfig = withContext(Dispatchers.IO) { HonkServiceController.readConfig() }; if (!currentConfig.ok) error(currentConfig.output)
                val wifiResult = withContext(Dispatchers.IO) { HonkServiceController.readWifiSettings() }; if (!wifiResult.first.ok) error(wifiResult.first.output)
                val archive = withContext(Dispatchers.IO) { BackupArchive.encode(AppBackupSnapshot(config = currentConfig.output, wifi = wifiResult.second)) }
                withContext(Dispatchers.IO) { context.contentResolver.openOutputStream(uri)?.use { it.write(archive) } ?: error("无法写入备份文件") }
                message = "完整备份已导出（配置和 Wi-Fi 规则）"
            } catch (error: Exception) { message = "备份失败：" + (error.message ?: "unknown") } finally { backupBusy = false }
        }
    }

    val importBackupLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) scope.launch {
            backupBusy = true
            try {
                val bytes = withContext(Dispatchers.IO) { context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: error("无法读取备份文件") }
                pendingBackup = withContext(Dispatchers.IO) { BackupArchive.decode(bytes) }; message = "备份文件校验通过，请确认恢复"
            } catch (error: Exception) { message = "读取备份失败：" + (error.message ?: "unknown") } finally { backupBusy = false }
        }
    }

    fun refreshStatus() { scope.launch { busy = true; val current = withContext(Dispatchers.IO) { HonkServiceController.status() }; status = current.output; busy = false } }

    LaunchedEffect(Unit) {
        val updatePrefs = context.getSharedPreferences("honk_app_update", android.content.Context.MODE_PRIVATE)
        val packageInfo = context.packageManager.getPackageInfo(context.packageName, 0)
        @Suppress("DEPRECATION") val currentVersionCode = packageInfo.versionCode.toLong()
        val previousVersionCode = updatePrefs.getLong("last_version_code", 0L)
        val updateDetected = (previousVersionCode > 0L && currentVersionCode > previousVersionCode) || (previousVersionCode == 0L && packageInfo.firstInstallTime < packageInfo.lastUpdateTime)
        showPostUpdateImport = updatePrefs.getBoolean("post_update_import_pending", false) || updateDetected
        updatePrefs.edit().putLong("last_version_code", currentVersionCode).putBoolean("post_update_import_pending", showPostUpdateImport).apply()
        busy = true
        val installed = withContext(Dispatchers.IO) { HonkServiceController.installRuntime() }; runtimeReady = installed.ok
        status = if (installed.ok) withContext(Dispatchers.IO) { HonkServiceController.status().output } else installed.output
        config = if (installed.ok) withContext(Dispatchers.IO) { HonkServiceController.readConfig().output } else ""; trafficConfig = config; configDirty = false
        val wifi = withContext(Dispatchers.IO) { HonkServiceController.readWifiSettings() }; wifiSettings = wifi.second
        if (!wifi.first.ok) message = wifi.first.output; if (!installed.ok) message = installed.output; busy = false
    }

    LaunchedEffect(message) { val summary = message.lineSequence().firstOrNull { it.isNotBlank() }?.take(180).orEmpty(); if (summary.isNotBlank()) snackbarHostState.showSnackbar(summary) }
    LaunchedEffect(tab, runtimeReady) { if (runtimeReady && (tab == 0 || tab == 1)) while (true) { status = withContext(Dispatchers.IO) { HonkServiceController.status().output }; delay(3000) } }
    LaunchedEffect(tab, logSource) { if (tab == 3) logs = withContext(Dispatchers.IO) { HonkServiceController.readLogs(logSource).output } }
    LaunchedEffect(trafficConfig) { if (trafficConfig.isNotBlank()) TrafficMonitor.stream(trafficConfig).collect { update -> update.point?.let { point -> uploadRate = point.uploadBytesPerSecond; downloadRate = point.downloadBytesPerSecond; trafficSamples = (trafficSamples + point).takeLast(60); trafficStatus = "实时监控" } ?: update.error?.takeIf { it.isNotBlank() }?.let { trafficStatus = it; uploadRate = 0L; downloadRate = 0L } } }

    val darkTheme = isSystemInDarkTheme()
    val appColors = if (darkTheme) darkColorScheme(primary = Color(0xFF8EAEFF), onPrimary = Color(0xFF102B60), background = Color(0xFF20242B), surface = Color(0xFF292E36), surfaceVariant = Color(0xFF353C46), onSurface = Color(0xFFE7EAF0), onSurfaceVariant = Color(0xFFB4BBC7), outline = Color(0xFF596270)) else lightColorScheme(primary = Blue, onPrimary = Color.White, background = Color(0xFFFAFAFC), surface = Color.White, surfaceVariant = Color(0xFFF1F4F9), onSurface = Color(0xFF202124), onSurfaceVariant = Color(0xFF747982))
    MaterialTheme(colorScheme = appColors) {
        Scaffold(containerColor = MaterialTheme.colorScheme.background, contentWindowInsets = WindowInsets.safeDrawing, snackbarHost = { SnackbarHost(snackbarHostState) }, bottomBar = {
            NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                NavigationBarItem(tab == 0, { tab = 0 }, icon = { Icon(Icons.Rounded.Home, null) }, label = { Text("首页") })
                NavigationBarItem(tab == 1, { tab = 1 }, icon = { Icon(Icons.Rounded.Wifi, null) }, label = { Text("服务") })
                NavigationBarItem(tab == 2, { tab = 2 }, icon = { Icon(Icons.Rounded.Tune, null) }, label = { Text("配置") })
                NavigationBarItem(tab == 3, { tab = 3 }, icon = { Icon(Icons.Rounded.Terminal, null) }, label = { Text("日志") })
            }
        }) { padding ->
            when (tab) {
                0 -> HomePage(Modifier.padding(padding), status, message, busy, trafficSamples, trafficStatus, uploadRate, downloadRate, { refreshStatus() }, { scope.launch { busy = true; val result = withContext(Dispatchers.IO) { HonkServiceController.start() }; message = result.output; status = withContext(Dispatchers.IO) { HonkServiceController.status().output }; busy = false } }, { showStopConfirmation = true })
                1 -> ServicePage(Modifier.padding(padding), status, wifiSettings, wifiSaving, { refreshStatus() }, { wifiSettings = it }, { scope.launch { wifiSaving = true; val saved = withContext(Dispatchers.IO) { HonkServiceController.saveWifiSettings(wifiSettings) }; message = saved.output; if (saved.ok) status = withContext(Dispatchers.IO) { HonkServiceController.status().output }; wifiSaving = false } }, { scope.launch { busy = true; val result = withContext(Dispatchers.IO) { HonkServiceController.start() }; message = result.output; status = withContext(Dispatchers.IO) { HonkServiceController.status().output }; busy = false } }, { showStopConfirmation = true }, busy)
                2 -> ConfigPage(Modifier.padding(padding), config, validation, validating, configDirty, showPostUpdateImport, runtimeReady, busy, message, backupBusy, { exportBackupLauncher.launch("honk-backup.zip") }, { if (configDirty) { discardAction = "restore"; showDiscardConfirmation = true } else importBackupLauncher.launch(arrayOf("application/zip", "application/octet-stream")) }, { if (configDirty) { discardAction = "online_runtime"; showDiscardConfirmation = true } else importLatestRuntime() }, { if (configDirty) { discardAction = "local_runtime"; showDiscardConfirmation = true } else runtimeBundleLauncher.launch(arrayOf("application/zip", "application/octet-stream")) }, { showPostUpdateImport = false; context.getSharedPreferences("honk_app_update", android.content.Context.MODE_PRIVATE).edit().putBoolean("post_update_import_pending", false).apply() }, { if (configDirty) { discardAction = "post_update_import"; showDiscardConfirmation = true } else importConfigLauncher.launch(arrayOf("*/*")) }, { config = it; configDirty = true }, { if (configDirty) { discardAction = "import"; showDiscardConfirmation = true } else importConfigLauncher.launch(arrayOf("*/*")) }, { exportConfigLauncher.launch("config.dae") }, { if (configDirty) { discardAction = "load"; showDiscardConfirmation = true } else reloadConfig() }, { scope.launch { validating = true; val result = withContext(Dispatchers.IO) { HonkServiceController.validateConfig(config) }; validation = if (result.ok) "校检通过" else "校检失败：" + result.output.lineSequence().firstOrNull().orEmpty().take(140); message = result.output; validating = false } }, { scope.launch { busy = true; try { val result = withContext(Dispatchers.IO) { HonkServiceController.saveConfig(config) }; message = result.output; val fileSaved = result.output.contains("配置文件已保存") || result.output.contains("配置已保存"); if (result.ok) { configDirty = false; trafficConfig = config; validation = if (result.output.contains("Core 当前未运行")) "校检通过 · 配置已保存；Core 未运行" else "校检通过 · 已保存" } else if (fileSaved) { configDirty = false; trafficConfig = config; validation = "配置文件已保存；Core 数据库同步失败" } else validation = if (result.output.contains("校检失败")) "校检失败，未保存：" + result.output.lineSequence().firstOrNull().orEmpty().take(120) else "保存失败：" + result.output.lineSequence().firstOrNull().orEmpty().take(120) } finally { busy = false } } })
                else -> LogsPage(Modifier.padding(padding), logs, logSource, { logSource = it }, { scope.launch { busy = true; logs = withContext(Dispatchers.IO) { HonkServiceController.readLogs(logSource).output }; busy = false } })
            }
        }
        if (showStopConfirmation) AlertDialog(onDismissRequest = { showStopConfirmation = false }, title = { Text("停止 Honk 服务？") }, text = { Text("停止透明代理后，设备流量将恢复直连。") }, confirmButton = { TextButton(enabled = !busy, onClick = { showStopConfirmation = false; scope.launch { busy = true; try { val result = withContext(Dispatchers.IO) { HonkServiceController.stop() }; message = result.output; status = withContext(Dispatchers.IO) { HonkServiceController.status().output } } finally { busy = false } } }) { Text("停止服务") } }, dismissButton = { TextButton(onClick = { showStopConfirmation = false }) { Text("继续运行") } })
        if (showDiscardConfirmation) AlertDialog(onDismissRequest = { showDiscardConfirmation = false }, title = { Text("放弃未保存的修改？") }, text = { Text(if (discardAction == "restore") "将放弃编辑区未保存的修改。选择并确认备份后，会覆盖已保存配置和 Wi-Fi 规则。" else "继续后将替换当前编辑区中的配置内容。") }, confirmButton = { TextButton(onClick = { showDiscardConfirmation = false; when (discardAction) { "import", "post_update_import" -> { configDirty = false; importConfigLauncher.launch(arrayOf("*/*")) }; "restore" -> { configDirty = false; importBackupLauncher.launch(arrayOf("application/zip", "application/octet-stream")) }; "online_runtime" -> { configDirty = false; importLatestRuntime() }; "local_runtime" -> { configDirty = false; runtimeBundleLauncher.launch(arrayOf("application/zip", "application/octet-stream")) }; else -> reloadConfig() } }) { Text("放弃修改") } }, dismissButton = { TextButton(onClick = { showDiscardConfirmation = false }) { Text("继续编辑") } })
        pendingBackup?.let { backup -> AlertDialog(onDismissRequest = { pendingBackup = null }, title = { Text("确认恢复备份？") }, text = { Text("将覆盖当前 config.dae 和 Wi-Fi 触发规则。现有配置会由系统保留为 config.dae.bak。此操作不会安装或替换 Core，也不会自动重启 Honk。") }, confirmButton = { TextButton(enabled = !backupBusy, onClick = { pendingBackup = null; scope.launch { backupBusy = true; try { val validationResult = withContext(Dispatchers.IO) { HonkServiceController.validateConfig(backup.config) }; if (!validationResult.ok) error("配置校检失败，未执行恢复：\n" + validationResult.output); val configResult = withContext(Dispatchers.IO) { HonkServiceController.saveConfig(backup.config) }; if (!configResult.ok) error("配置恢复失败：\n" + configResult.output); val wifiResult = withContext(Dispatchers.IO) { HonkServiceController.saveWifiSettings(backup.wifi) }; if (!wifiResult.ok) error("配置已恢复，但 Wi-Fi 规则恢复失败：\n" + wifiResult.output); config = backup.config; trafficConfig = backup.config; wifiSettings = backup.wifi; configDirty = false; validation = "备份恢复完成"; message = "配置和 Wi-Fi 规则已恢复；Honk Core 未自动重启" } catch (error: Exception) { message = "恢复未完全完成：" + (error.message ?: "unknown") } finally { backupBusy = false } } }) { Text("确认恢复") } }, dismissButton = { TextButton(onClick = { pendingBackup = null }) { Text("取消") } })
    }
}

