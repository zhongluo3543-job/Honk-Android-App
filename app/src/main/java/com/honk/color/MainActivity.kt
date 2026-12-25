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
    var showRestartConfirmation by rememberSaveable { mutableStateOf(false) }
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
            } finally {
                busy = false
            }
        }
    }

    val importConfigLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                try {
                    val imported = withContext(Dispatchers.IO) {
                        context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                            ?: error("无法读取所选文件")
                    }
                    config = imported
                    configDirty = true
                    validation = "已导入配置，尚未校检"
                    message = "配置已导入编辑区；校检通过后再保存"
                } catch (error: Exception) {
                    message = "导入失败：" + (error.message ?: "unknown")
                }
            }
        }
    }

    val runtimeBundleLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                busy = true
                message = "正在读取并校验本地 Core 运行包…"
                try {
                    val imported = withContext(Dispatchers.IO) {
                        context.contentResolver.openInputStream(uri)?.use {
                            RuntimeImportManager.importLocalZip(context, it)
                        } ?: error("无法读取运行包")
                    }
                    val deployed = withContext(Dispatchers.IO) { HonkServiceController.installRuntime() }
                    if (!deployed.ok) error(deployed.output)
                    runtimeReady = true
                    status = withContext(Dispatchers.IO) { HonkServiceController.status().output }
                    config = withContext(Dispatchers.IO) { HonkServiceController.readConfig().output }
                    trafficConfig = config
                    configDirty = false
                    message = "$imported；运行文件已部署"
                } catch (error: Exception) {
                    message = "本地导入失败：" + (error.message ?: "unknown")
                } finally {
                    busy = false
                }
            }
        }
    }

    fun importLatestRuntime() {
        scope.launch {
            busy = true
            message = "正在连接 Core Release 并下载运行文件…"
            try {
                val downloaded = withContext(Dispatchers.IO) {
                    RuntimeImportManager.importLatest(context)
                }
                val deployed = withContext(Dispatchers.IO) { HonkServiceController.installRuntime() }
                if (!deployed.ok) error(deployed.output)
                runtimeReady = true
                status = withContext(Dispatchers.IO) { HonkServiceController.status().output }
                config = withContext(Dispatchers.IO) { HonkServiceController.readConfig().output }
                trafficConfig = config
                configDirty = false
                message = "$downloaded；运行文件已部署"
            } catch (error: Exception) {
                message = "在线导入失败：" + (error.message ?: "unknown")
            } finally {
                busy = false
            }
        }
    }

    val exportConfigLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        context.contentResolver.openOutputStream(uri)?.use { it.write(config.toByteArray(Charsets.UTF_8)) }
                            ?: error("无法写入目标文件")
                    }
                    message = "配置已导出"
                } catch (error: Exception) {
                    message = "导出失败：" + (error.message ?: "unknown")
                }
            }
        }
    }


    val exportBackupLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { uri: Uri? ->
        if (uri != null) scope.launch {
            backupBusy = true
            try {
                val currentConfig = withContext(Dispatchers.IO) { HonkServiceController.readConfig() }
                if (!currentConfig.ok) error(currentConfig.output)
                val wifiResult = withContext(Dispatchers.IO) { HonkServiceController.readWifiSettings() }
                if (!wifiResult.first.ok) error(wifiResult.first.output)
                val snapshot = AppBackupSnapshot(
                    config = currentConfig.output,
                    wifi = wifiResult.second,
                )
                val archive = withContext(Dispatchers.IO) { BackupArchive.encode(snapshot) }
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri)?.use { it.write(archive) }
                        ?: error("无法写入备份文件")
                }
                message = "完整备份已导出（配置和 Wi-Fi 规则）"
            } catch (error: Exception) {
                message = "备份失败：" + (error.message ?: "unknown")
            } finally { backupBusy = false }
        }
    }

    val importBackupLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) scope.launch {
            backupBusy = true
            try {
                val bytes = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                        ?: error("无法读取备份文件")
                }
                pendingBackup = withContext(Dispatchers.IO) { BackupArchive.decode(bytes) }
                message = "备份文件校验通过，请确认恢复"
            } catch (error: Exception) {
                message = "读取备份失败：" + (error.message ?: "unknown")
            } finally { backupBusy = false }
        }
    }

    fun refreshStatus() {
        scope.launch {
            busy = true
            val current = withContext(Dispatchers.IO) { HonkServiceController.status() }
            status = current.output
            busy = false
        }
    }

    LaunchedEffect(Unit) {
        val updatePrefs = context.getSharedPreferences("honk_app_update", android.content.Context.MODE_PRIVATE)
        val packageInfo = context.packageManager.getPackageInfo(context.packageName, 0)
        @Suppress("DEPRECATION")
        val currentVersionCode = packageInfo.versionCode.toLong()
        val previousVersionCode = updatePrefs.getLong("last_version_code", 0L)
        val updateDetected = (previousVersionCode > 0L && currentVersionCode > previousVersionCode) ||
            (previousVersionCode == 0L && packageInfo.firstInstallTime < packageInfo.lastUpdateTime)
        showPostUpdateImport = updatePrefs.getBoolean("post_update_import_pending", false) || updateDetected
        updatePrefs.edit()
            .putLong("last_version_code", currentVersionCode)
            .putBoolean("post_update_import_pending", showPostUpdateImport)
            .apply()
        busy = true
        val installed = withContext(Dispatchers.IO) { HonkServiceController.installRuntime() }
        runtimeReady = installed.ok
        status = if (installed.ok) {
            withContext(Dispatchers.IO) { HonkServiceController.status().output }
        } else {
            installed.output
        }
        config = if (installed.ok) {
            withContext(Dispatchers.IO) { HonkServiceController.readConfig().output }
        } else ""
        trafficConfig = config
        configDirty = false
        val wifi = withContext(Dispatchers.IO) { HonkServiceController.readWifiSettings() }
        wifiSettings = wifi.second
        if (!wifi.first.ok) message = wifi.first.output
        if (!installed.ok) message = installed.output
        busy = false
    }

    LaunchedEffect(message) {
        val summary = message.lineSequence().firstOrNull { it.isNotBlank() }?.take(180).orEmpty()
        if (summary.isNotBlank()) snackbarHostState.showSnackbar(summary)
    }

    LaunchedEffect(tab, runtimeReady) {
        if (runtimeReady && (tab == 0 || tab == 1)) {
            while (true) {
                try {
                    val current = withContext(Dispatchers.IO) { HonkServiceController.status() }
                    status = current.output
                } catch (error: Exception) {
                    status = "状态读取失败：" + (error.message ?: "unknown")
                }
                // Status is also refreshed on demand; avoid spawning a privileged
                // root/boxctl status sequence every few seconds while the screen is open.
                delay(10_000)
            }
        }
    }

    LaunchedEffect(tab, logSource) {
        if (tab == 3) {
            logs = withContext(Dispatchers.IO) { HonkServiceController.readLogs(logSource).output }
        }
    }

    LaunchedEffect(trafficConfig) {
        if (trafficConfig.isNotBlank()) {
            TrafficMonitor.stream(trafficConfig).collect { update ->
                val point = update.point
                if (point != null) {
                    uploadRate = point.uploadBytesPerSecond
                    downloadRate = point.downloadBytesPerSecond
                    trafficSamples = (trafficSamples + point).takeLast(60)
                    trafficStatus = "实时监控"
                } else if (!update.error.isNullOrBlank()) {
                    trafficStatus = update.error
                    uploadRate = 0L
                    downloadRate = 0L
                }
            }
        }
    }

    val darkTheme = isSystemInDarkTheme()
    val appColors = if (darkTheme) darkColorScheme(
        primary = Color(0xFF8EAEFF), onPrimary = Color(0xFF102B60),
        background = Color(0xFF20242B), surface = Color(0xFF292E36),
        surfaceVariant = Color(0xFF353C46), onSurface = Color(0xFFE7EAF0),
        onSurfaceVariant = Color(0xFFB4BBC7), outline = Color(0xFF596270)
    ) else lightColorScheme(
        primary = Blue, onPrimary = Color.White, background = Color(0xFFFAFAFC),
        surface = Color.White, surfaceVariant = Color(0xFFF1F4F9),
        onSurface = Color(0xFF202124), onSurfaceVariant = Color(0xFF747982)
    )
    MaterialTheme(colorScheme = appColors) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            contentWindowInsets = WindowInsets.safeDrawing,
            snackbarHost = { SnackbarHost(snackbarHostState) },
            bottomBar = {
                NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                    NavigationBarItem(tab == 0, { tab = 0 }, icon = { Icon(Icons.Rounded.Home, null) }, label = { Text("首页") })
                    NavigationBarItem(tab == 1, { tab = 1 }, icon = { Icon(Icons.Rounded.Wifi, null) }, label = { Text("服务") })
                    NavigationBarItem(tab == 2, { tab = 2 }, icon = { Icon(Icons.Rounded.Tune, null) }, label = { Text("配置") })
                    NavigationBarItem(tab == 3, { tab = 3 }, icon = { Icon(Icons.Rounded.Terminal, null) }, label = { Text("日志") })
                }
            }
        ) { padding ->
            when (tab) {
                0 -> HomePage(
                    Modifier.padding(padding),
                    status,
                    message,
                    busy,
                    trafficSamples = trafficSamples,
                    trafficStatus = trafficStatus,
                    uploadRate = uploadRate,
                    downloadRate = downloadRate,
                    onRefresh = { refreshStatus() },
                    onStart = {
                        scope.launch {
                            busy = true
                            val result = withContext(Dispatchers.IO) { HonkServiceController.start() }
                            message = result.output
                            status = withContext(Dispatchers.IO) { HonkServiceController.status().output }
                            busy = false
                        }
                    },
                    onStop = { showStopConfirmation = true }
                )
                1 -> ServicePage(
                    Modifier.padding(padding),
                    status,
                    wifiSettings,
                    wifiSaving,
                    onRefresh = { refreshStatus() },
                    onChange = { wifiSettings = it },
                    onSave = {
                        scope.launch {
                            wifiSaving = true
                            val saved = withContext(Dispatchers.IO) { HonkServiceController.saveWifiSettings(wifiSettings) }
                            message = saved.output
                            if (saved.ok) status = withContext(Dispatchers.IO) { HonkServiceController.status().output }
                            wifiSaving = false
                        }
                    },
                    onStart = {
                        scope.launch {
                            busy = true
                            val result = withContext(Dispatchers.IO) { HonkServiceController.start() }
                            message = result.output
                            status = withContext(Dispatchers.IO) { HonkServiceController.status().output }
                            busy = false
                        }
                    },
                    onStop = { showStopConfirmation = true },
                    onRestart = { showRestartConfirmation = true },
                    busy = busy
                )
                2 -> ConfigPage(
                    Modifier.padding(padding),
                    config = config,
                    validation = validation,
                    validating = validating,
                    dirty = configDirty,
                    showPostUpdateImport = showPostUpdateImport,
                    runtimeReady = runtimeReady,
                    runtimeBusy = busy,
                    runtimeMessage = message,
                    backupBusy = backupBusy,
                    onBackup = { exportBackupLauncher.launch("honk-backup.zip") },
                    onRestore = {
                        if (configDirty) {
                            discardAction = "restore"
                            showDiscardConfirmation = true
                        } else importBackupLauncher.launch(arrayOf("application/zip", "application/octet-stream"))
                    },
                    onOnlineRuntimeImport = {
                        if (configDirty) {
                            discardAction = "online_runtime"
                            showDiscardConfirmation = true
                        } else importLatestRuntime()
                    },
                    onLocalRuntimeImport = {
                        if (configDirty) {
                            discardAction = "local_runtime"
                            showDiscardConfirmation = true
                        } else runtimeBundleLauncher.launch(arrayOf("application/zip", "application/octet-stream"))
                    },
                    onDismissPostUpdateImport = {
                        showPostUpdateImport = false
                        context.getSharedPreferences("honk_app_update", android.content.Context.MODE_PRIVATE)
                            .edit().putBoolean("post_update_import_pending", false).apply()
                    },
                    onPostUpdateImport = {
                        if (configDirty) {
                            discardAction = "post_update_import"
                            showDiscardConfirmation = true
                        } else importConfigLauncher.launch(arrayOf("*/*"))
                    },
                    onConfigChange = { config = it; configDirty = true },
                    onImport = {
                        if (configDirty) {
                            discardAction = "import"
                            showDiscardConfirmation = true
                        } else importConfigLauncher.launch(arrayOf("*/*"))
                    },
                    onExport = { exportConfigLauncher.launch("config.dae") },
                    onLoad = {
                        if (configDirty) {
                            discardAction = "load"
                            showDiscardConfirmation = true
                        } else reloadConfig()
                    },
                    onValidate = {
                        scope.launch {
                            validating = true
                            val result = withContext(Dispatchers.IO) { HonkServiceController.validateConfig(config) }
                            validation = if (result.ok) "校检通过" else "校检失败：" + result.output.lineSequence().firstOrNull().orEmpty().take(140)
                            message = result.output
                            validating = false
                        }
                    },
                    onSave = {
                        scope.launch {
                            busy = true
                            try {
                                val result = withContext(Dispatchers.IO) { HonkServiceController.saveConfig(config) }
                                message = result.output
                                val fileSaved = result.output.contains("配置文件已保存") || result.output.contains("配置已保存")
                                if (result.ok) {
                                    configDirty = false
                                    trafficConfig = config
                                    validation = if (result.output.contains("Core 当前未运行")) {
                                        "校检通过 · 配置已保存；Core 未运行"
                                    } else "校检通过 · 已保存"
                                } else if (fileSaved) {
                                    configDirty = false
                                    trafficConfig = config
                                    validation = "配置文件已保存；Core 数据库同步失败"
                                } else {
                                    validation = if (result.output.contains("校检失败")) {
                                        "校检失败，未保存：" + result.output.lineSequence().firstOrNull().orEmpty().take(120)
                                    } else "保存失败：" + result.output.lineSequence().firstOrNull().orEmpty().take(120)
                                }
                            } finally {
                                busy = false
                            }
                        }
                    }
                )
                else -> LogsPage(
                    Modifier.padding(padding),
                    logs = logs,
                    source = logSource,
                    onSourceChange = { logSource = it },
                    onRefresh = {
                        scope.launch {
                            busy = true
                            logs = withContext(Dispatchers.IO) { HonkServiceController.readLogs(logSource).output }
                            busy = false
                        }
                    }
                )
            }
        }
        if (showRestartConfirmation) {
            AlertDialog(
                onDismissRequest = { showRestartConfirmation = false },
                title = { Text("重启 Honk 服务？") },
                text = { Text("重启会短暂中断代理连接，然后重新启动 Core 和现有网络规则。") },
                confirmButton = {
                    TextButton(enabled = !busy, onClick = {
                        showRestartConfirmation = false
                        scope.launch {
                            busy = true
                            try {
                                val result = withContext(Dispatchers.IO) { HonkServiceController.restart() }
                                message = result.output
                                status = withContext(Dispatchers.IO) { HonkServiceController.status().output }
                                val loaded = withContext(Dispatchers.IO) { HonkServiceController.readConfig() }
                                if (loaded.ok) {
                                    config = loaded.output
                                    trafficConfig = loaded.output
                                    configDirty = false
                                }
                            } finally { busy = false }
                        }
                    }) { Text("确认重启") }
                },
                dismissButton = { TextButton(onClick = { showRestartConfirmation = false }) { Text("取消") } }
            )
        }
        if (showStopConfirmation) {
            AlertDialog(
                onDismissRequest = { showStopConfirmation = false },
                title = { Text("停止 Honk 服务？") },
                text = { Text("停止透明代理后，设备流量将恢复直连。") },
                confirmButton = {
                    TextButton(enabled = !busy, onClick = {
                        showStopConfirmation = false
                        scope.launch {
                            busy = true
                            try {
                                val result = withContext(Dispatchers.IO) { HonkServiceController.stop() }
                                message = result.output
                                status = withContext(Dispatchers.IO) { HonkServiceController.status().output }
                            } finally { busy = false }
                        }
                    }) { Text("停止服务") }
                },
                dismissButton = { TextButton(onClick = { showStopConfirmation = false }) { Text("继续运行") } }
            )
        }
        if (showDiscardConfirmation) {
            AlertDialog(
                onDismissRequest = { showDiscardConfirmation = false },
                title = { Text("放弃未保存的修改？") },
                text = {
                    Text(
                        if (discardAction == "restore") {
                            "将放弃编辑区未保存的修改。选择并确认备份后，会覆盖已保存配置和 Wi-Fi 规则。"
                        } else "继续后将替换当前编辑区中的配置内容。"
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        showDiscardConfirmation = false
                        when (discardAction) {
                            "import", "post_update_import" -> importConfigLauncher.launch(arrayOf("*/*"))
                            "restore" -> importBackupLauncher.launch(arrayOf("application/zip", "application/octet-stream"))
                            "online_runtime" -> importLatestRuntime()
                            "local_runtime" -> runtimeBundleLauncher.launch(arrayOf("application/zip", "application/octet-stream"))
                            else -> reloadConfig()
                        }
                    }) { Text("放弃修改") }
                },
                dismissButton = { TextButton(onClick = { showDiscardConfirmation = false }) { Text("继续编辑") } }
            )
        }
        pendingBackup?.let { backup ->
            AlertDialog(
                onDismissRequest = { pendingBackup = null },
                title = { Text("确认恢复备份？") },
                text = { Text("将覆盖当前 config.dae 和 Wi-Fi 触发规则。现有配置会由系统保留为 config.dae.bak。此操作不会安装或替换 Core，也不会自动重启 Honk。") },
                confirmButton = {
                    TextButton(
                        enabled = !backupBusy,
                        onClick = {
                            pendingBackup = null
                            scope.launch {
                                backupBusy = true
                                try {
                                    val validationResult = withContext(Dispatchers.IO) { HonkServiceController.validateConfig(backup.config) }
                                    if (!validationResult.ok) error("配置校检失败，未执行恢复：\n" + validationResult.output)
                                    val configResult = withContext(Dispatchers.IO) { HonkServiceController.saveConfig(backup.config) }
                                    if (!configResult.ok) error("配置恢复失败：\n" + configResult.output)
                                    val wifiResult = withContext(Dispatchers.IO) { HonkServiceController.saveWifiSettings(backup.wifi) }
                                    if (!wifiResult.ok) error("配置已恢复，但 Wi-Fi 规则恢复失败：\n" + wifiResult.output)
                                    config = backup.config
                                    trafficConfig = backup.config
                                    wifiSettings = backup.wifi
                                    configDirty = false
                                    validation = "备份恢复完成"
                                    message = "配置和 Wi-Fi 规则已恢复；Honk Core 未自动重启"
                                } catch (error: Exception) {
                                    message = "恢复未完全完成：" + (error.message ?: "unknown")
                                } finally { backupBusy = false }
                            }
                        }
                    ) { Text("确认恢复") }
                },
                dismissButton = { TextButton(onClick = { pendingBackup = null }) { Text("取消") } }
            )
        }
    }
}

@Composable
private fun HomePage(
    modifier: Modifier,
    status: String,
    message: String,
    busy: Boolean,
    trafficSamples: List<TrafficPoint>,
    trafficStatus: String,
    uploadRate: Long,
    downloadRate: Long,
    onRefresh: () -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit
) {
    var detailsVisible by rememberSaveable { mutableStateOf(false) }
    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Honk", fontSize = 30.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                Text("Android Root 网络控制中心", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
            }
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceVariant) {
                Icon(Icons.Rounded.Bolt, null, tint = Blue, modifier = Modifier.padding(12.dp).size(24.dp))
            }
        }
        Card(shape = RoundedCornerShape(26.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceVariant) {
                        Icon(Icons.Rounded.Memory, null, tint = Blue, modifier = Modifier.padding(10.dp).size(22.dp))
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text("核心状态", fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                        Text(if (busy) "正在执行…" else compactStatus(status), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp, maxLines = 1)
                    }
                    IconButton(onClick = { detailsVisible = !detailsVisible }) {
                        Icon(if (detailsVisible) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, if (detailsVisible) "收起状态" else "展开状态")
                    }
                    IconButton(onClick = onRefresh, enabled = !busy) { Icon(Icons.Rounded.Refresh, "刷新") }
                }
                if (detailsVisible) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
                    Text(compactStatus(status), color = MaterialTheme.colorScheme.onSurface, fontSize = 13.sp)
                    if (message.isNotBlank()) {
                        Text(message.lineSequence().firstOrNull { it.isNotBlank() }?.take(120).orEmpty(), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = onStart,
                        enabled = !busy,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(15.dp)
                    ) {
                        Icon(Icons.Rounded.PlayArrow, null)
                        Spacer(Modifier.width(5.dp))
                        Text("启动服务")
                    }
                    OutlinedButton(
                        onClick = onStop,
                        enabled = !busy,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(15.dp)
                    ) {
                        Icon(Icons.Rounded.Stop, null)
                        Spacer(Modifier.width(5.dp))
                        Text("停止服务")
                    }
                }
            }
        }
        Card(shape = RoundedCornerShape(26.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("实时流量", fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
                    Text(trafficStatus, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp, maxLines = 1)
                }
                TrafficChart(Modifier.fillMaxWidth().height(104.dp), trafficSamples)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("↑ ${formatRate(uploadRate)}", color = Blue, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                    Text("↓ ${formatRate(downloadRate)}", color = Color(0xFF159B72), fontSize = 12.sp, fontWeight = FontWeight.Medium)
                }
                Text("数据来自 Honk 本机 Clash API · 约 1 秒刷新", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 10.sp)
            }
        }
        InfoTile("Core", "安装后导入", Icons.Rounded.Memory, Modifier.fillMaxWidth())
        Spacer(Modifier.height(8.dp))
    }
}

private fun coreStatusLine(raw: String): String =
    raw.lineSequence().firstOrNull { it.startsWith("HONK_CORE_STATE=") }.orEmpty()

private fun compactStatus(raw: String): String {
    if (raw.isBlank()) return "尚未获取状态"
    val line = coreStatusLine(raw)
    return when {
        line.startsWith("HONK_CORE_STATE=RUNNING") -> {
            val pid = Regex("""\bPID=(\d+)""").find(line)?.groupValues?.get(1)
            if (pid != null) "运行中 · PID $pid" else "运行中"
        }
        line == "HONK_CORE_STATE=STOPPED" -> "已停止"
        raw.contains("Root 命令失败", ignoreCase = true) ||
            raw.contains("Error:", ignoreCase = true) -> "状态读取失败"
        else -> "状态未知（尚未取得核心进程标记）"
    }
}

private fun formatRate(bytes: Long): String = when {
    bytes >= 1024L * 1024L -> String.format(java.util.Locale.US, "%.1f MB/s", bytes / (1024.0 * 1024.0))
    bytes >= 1024L -> String.format(java.util.Locale.US, "%.1f KB/s", bytes / 1024.0)
    else -> "$bytes B/s"
}

@Composable
private fun TrafficChart(modifier: Modifier, samples: List<TrafficPoint>) {
    val gridColor = MaterialTheme.colorScheme.surfaceVariant
    Canvas(modifier) {
        val maxValue = samples.maxOfOrNull { maxOf(it.uploadBytesPerSecond, it.downloadBytesPerSecond) }
            ?.coerceAtLeast(1L)?.toFloat() ?: 1f
        val left = 2.dp.toPx()
        val right = size.width - 2.dp.toPx()
        val top = 6.dp.toPx()
        val bottom = size.height - 6.dp.toPx()
        for (index in 0..2) {
            val y = top + (bottom - top) * index / 2f
            drawLine(gridColor, androidx.compose.ui.geometry.Offset(left, y), androidx.compose.ui.geometry.Offset(right, y), 1.dp.toPx())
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
        drawPath(buildPath { it.uploadBytesPerSecond }, Blue, style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round))
        drawPath(buildPath { it.downloadBytesPerSecond }, Color(0xFF159B72), style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round))
    }
}

@Composable
private fun ServicePage(
    modifier: Modifier,
    status: String,
    settings: WifiServiceSettings,
    saving: Boolean,
    onRefresh: () -> Unit,
    onChange: (WifiServiceSettings) -> Unit,
    onSave: () -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onRestart: () -> Unit,
    busy: Boolean
) {
    val coreLine = coreStatusLine(status)
    val running = coreLine.startsWith("HONK_CORE_STATE=RUNNING")
    val stopped = coreLine == "HONK_CORE_STATE=STOPPED"
    val coreState = when {
        running -> "运行中"
        stopped -> "已停止"
        else -> "状态未知"
    }
    var statusDetailsExpanded by rememberSaveable { mutableStateOf(false) }
    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Spacer(Modifier.height(10.dp))
        Text("服务控制", fontSize = 25.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
        Card(shape = RoundedCornerShape(22.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("当前状态", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp, modifier = Modifier.weight(1f))
                    TextButton(onClick = { statusDetailsExpanded = !statusDetailsExpanded }) {
                        Text(if (statusDetailsExpanded) "收起详情" else "状态详情")
                        Icon(if (statusDetailsExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null)
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Surface(shape = CircleShape, color = if (running) Color(0xFFE7F5EF) else MaterialTheme.colorScheme.surfaceVariant) {
                        Icon(
                            if (running) Icons.Rounded.CheckCircle else Icons.Rounded.Info,
                            null,
                            tint = if (running) Color(0xFF159B72) else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(9.dp).size(20.dp)
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    Text(coreState, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    IconButton(onClick = onRefresh) { Icon(Icons.Rounded.Refresh, "刷新核心状态") }
                }
                Text("自动规则 ${if (settings.enabled) "已启用" else "已关闭"}", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                if (statusDetailsExpanded) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))
                    val monitorLine = status.lineSequence().firstOrNull { it.contains("network monitor", true) }
                    Text("Wi-Fi 监控：" + (monitorLine?.substringAfter(":")?.trim() ?: "状态未知"), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                    val wifiLines = status.lineSequence().filter { it.startsWith("Wi-Fi:", true) }.take(2).toList()
                    Text(if (wifiLines.isEmpty()) "当前网络：未获取到 Wi-Fi 信息" else wifiLines.joinToString("\n"), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp)
                    Text("状态摘要：" + compactStatus(status), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp)
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("启用服务控制", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
                        Text("关闭后不再根据 Wi-Fi 变化自动启停，手动控制不受影响", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp)
                    }
                    Switch(
                        checked = settings.enabled,
                        onCheckedChange = { onChange(settings.copy(enabled = it)) }
                    )
                }
            }
        }

        Text("Wi-Fi 触发规则", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
        Text("两条配对规则独立生效。SSID 与 BSSID 同时填写时必须同时匹配；单项留空表示不限制该项，两项都留空表示匹配任意网络。", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp)

        WifiTriggerRuleEditor(
            title = "匹配的 Wi-Fi 断开时启动 · 连接时停止",
            rule = settings.disconnectStartConnectStop,
            onChange = { onChange(settings.copy(disconnectStartConnectStop = it)) }
        )
        WifiTriggerRuleEditor(
            title = "匹配的 Wi-Fi 断开时停止 · 连接时启动",
            rule = settings.disconnectStopConnectStart,
            onChange = { onChange(settings.copy(disconnectStopConnectStart = it)) }
        )

        Text("同一网络事件同时命中两条规则时，停止优先。Wi-Fi A 直接切换到 B 时，先执行 A 断开规则，再执行 B 连接规则。", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onStart, enabled = !busy, modifier = Modifier.weight(1f), shape = RoundedCornerShape(14.dp)) {
                Icon(Icons.Rounded.PlayArrow, null); Spacer(Modifier.width(4.dp)); Text("启动")
            }
            OutlinedButton(onClick = onRestart, enabled = !busy, modifier = Modifier.weight(1f), shape = RoundedCornerShape(14.dp)) {
                Icon(Icons.Rounded.Refresh, null); Spacer(Modifier.width(4.dp)); Text("重启")
            }
            OutlinedButton(onClick = onStop, enabled = !busy, modifier = Modifier.weight(1f), shape = RoundedCornerShape(14.dp)) {
                Icon(Icons.Rounded.Stop, null); Spacer(Modifier.width(4.dp)); Text("停止")
            }
        }
        Button(
            onClick = onSave,
            enabled = !saving,
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp)
        ) {
            Icon(Icons.Rounded.Save, null)
            Spacer(Modifier.width(6.dp))
            Text(if (saving) "正在保存…" else "保存服务控制规则")
        }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun WifiTriggerRuleEditor(
    title: String,
    rule: WifiTriggerRuleSettings,
    onChange: (WifiTriggerRuleSettings) -> Unit
) {
    Card(shape = RoundedCornerShape(22.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                Switch(checked = rule.enabled, onCheckedChange = { onChange(rule.copy(enabled = it)) })
            }
            OutlinedTextField(
                value = rule.ssids,
                onValueChange = { onChange(rule.copy(ssids = it)) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("SSID 列表") },
                placeholder = { Text("test, Home Wi-Fi") },
                supportingText = { Text("多个值用英文逗号分隔；留空表示不限制 SSID。") },
                minLines = 1,
                maxLines = 3,
                textStyle = MaterialTheme.typography.bodySmall
            )
            OutlinedTextField(
                value = rule.bssids,
                onValueChange = { onChange(rule.copy(bssids = it)) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("BSSID 列表") },
                placeholder = { Text("AA:BB:CC:DD:EE:FF, 11:22:33:44:55:66") },
                supportingText = { Text("多个值用英文逗号分隔；留空表示不限制 BSSID。") },
                minLines = 1,
                maxLines = 3,
                textStyle = MaterialTheme.typography.bodySmall
            )
        }
    }
}

@Composable
private fun ConfigPage(
    modifier: Modifier,
    config: String,
    validation: String,
    validating: Boolean,
    dirty: Boolean,
    showPostUpdateImport: Boolean,
    runtimeReady: Boolean,
    runtimeBusy: Boolean,
    runtimeMessage: String,
    backupBusy: Boolean,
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
    onValidate: () -> Unit,
    onSave: () -> Unit
) {
    var expandedEditor by rememberSaveable { mutableStateOf(false) }
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("配置管理", fontSize = 24.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                Text(if (dirty) "有未保存的修改" else "/data/adb/honk-only/config.dae", fontSize = 11.sp, color = if (dirty) Blue else MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton(onClick = onLoad, enabled = !runtimeBusy && !validating) { Icon(Icons.Rounded.Refresh, "重新读取") }
        }
        Card(shape = RoundedCornerShape(18.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Core 运行环境", fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
                    Text(if (runtimeReady) "已安装" else "未安装", color = if (runtimeReady) Color(0xFF159B72) else MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                }
                Text(
                    "APK 仅包含控制界面，不内置 Core。首次使用或升级 Core 时，可在线获取最新稳定版，或导入本地 ZIP 运行包。导入前会校验 SHA-256 与 ARM64 架构。",
                    color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onOnlineRuntimeImport, enabled = !runtimeBusy, modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp)) {
                        Icon(Icons.Rounded.CloudDownload, null); Spacer(Modifier.width(4.dp)); Text("在线导入")
                    }
                    OutlinedButton(onClick = onLocalRuntimeImport, enabled = !runtimeBusy, modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp)) {
                        Icon(Icons.Rounded.FolderOpen, null); Spacer(Modifier.width(4.dp)); Text("本地导入")
                    }
                }
                if (runtimeMessage.isNotBlank()) Text(runtimeMessage.lineSequence().firstOrNull().orEmpty(), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 10.sp, maxLines = 2)
            }
        }
        Card(shape = RoundedCornerShape(18.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("备份与恢复", fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                Text("备份包含 config.dae、两组 Wi-Fi 触发规则及 Doona/Clash 面板地址和密钥。恢复前会校验备份，并在确认后覆盖对应设置；不会备份或替换 Core 二进制。", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onBackup, enabled = !backupBusy, modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp)) {
                        Icon(Icons.Rounded.Archive, null); Spacer(Modifier.width(5.dp)); Text(if (backupBusy) "处理中…" else "导出完整备份")
                    }
                    Button(onClick = onRestore, enabled = !backupBusy, modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp)) {
                        Icon(Icons.Rounded.Restore, null); Spacer(Modifier.width(5.dp)); Text("恢复备份")
                    }
                }
                Text("注意：备份文件包含 Clash 访问密钥，请妥善保管。", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 10.sp)
            }
        }
        if (showPostUpdateImport) {
            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Column(
                    Modifier.fillMaxWidth().padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("APK 已更新", fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                    Text(
                        "现有 Root 配置通常会保留，不需要重新导入。如需恢复之前导出的 config.dae 备份，可在此选择文件；导入只会进入编辑区，校检并保存前不会覆盖当前配置。",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 12.sp
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = onDismissPostUpdateImport,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp)
                        ) { Text("稍后") }
                        Button(
                            onClick = onPostUpdateImport,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Icon(Icons.Rounded.FileOpen, null)
                            Spacer(Modifier.width(5.dp))
                            Text("更新后导入")
                        }
                    }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onImport, modifier = Modifier.weight(1f), shape = RoundedCornerShape(13.dp)) {
                Icon(Icons.Rounded.FileOpen, null)
                Spacer(Modifier.width(5.dp))
                Text("导入配置")
            }
            OutlinedButton(onClick = onExport, modifier = Modifier.weight(1f), shape = RoundedCornerShape(13.dp)) {
                Icon(Icons.Rounded.FileDownload, null)
                Spacer(Modifier.width(5.dp))
                Text("导出配置")
            }
        }
        Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    if (validation.contains("通过")) Icons.Rounded.CheckCircle else Icons.Rounded.Info,
                    null,
                    tint = if (validation.contains("通过")) Color(0xFF159B72) else MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.width(8.dp))
                Text(if (validating) "正在调用 Honk Core 校检…" else validation, color = MaterialTheme.colorScheme.onSurface, fontSize = 12.sp)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("配置编辑器 · 支持多行编辑", fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                Text("${config.count { it == '\n' } + 1} 行 · ${config.length} 字符", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp)
            }
            TextButton(onClick = { expandedEditor = true }) {
                Icon(Icons.Rounded.Edit, null)
                Spacer(Modifier.width(4.dp))
                Text("全屏编辑")
            }
        }
        OutlinedTextField(
            value = config,
            onValueChange = onConfigChange,
            modifier = Modifier.fillMaxWidth().height(280.dp),
            enabled = !runtimeBusy && !validating,
            placeholder = { Text("导入 config.dae 后在此编辑") },
            textStyle = MaterialTheme.typography.bodyMedium.copy(
                fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                lineHeight = 20.sp
            ),
            shape = RoundedCornerShape(16.dp),
            minLines = 8,
            maxLines = Int.MAX_VALUE,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrect = false)
        )
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(
                onClick = onValidate,
                enabled = !runtimeBusy && !validating && config.isNotBlank(),
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(14.dp)
            ) {
                Icon(Icons.Rounded.FactCheck, null)
                Spacer(Modifier.width(5.dp))
                Text(if (validating) "校检中…" else "校检配置")
            }
            Button(
                onClick = onSave,
                enabled = !runtimeBusy && !validating && config.isNotBlank(),
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(14.dp)
            ) {
                Icon(Icons.Rounded.Save, null)
                Spacer(Modifier.width(5.dp))
                Text("校检并保存")
            }
        }
        Text("保存前会先调用已导入的 Honk Core 执行配置检查；检查失败不会覆盖当前配置。", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 10.sp)
    }
    if (expandedEditor) {
        Dialog(
            onDismissRequest = { expandedEditor = false },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Surface(
                modifier = Modifier.fillMaxSize().padding(8.dp),
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surface
            ) {
                Column(
                    Modifier.fillMaxSize().imePadding().padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("编辑 config.dae", fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                            Text("${config.count { it == '\n' } + 1} 行 · ${config.length} 字符", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp)
                        }
                        TextButton(onClick = { expandedEditor = false }) { Text("完成") }
                    }
                    OutlinedTextField(
                        value = config,
                        onValueChange = onConfigChange,
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        enabled = !runtimeBusy && !validating,
                        placeholder = { Text("在此编辑完整 config.dae") },
                        textStyle = MaterialTheme.typography.bodyMedium.copy(
                            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                            lineHeight = 21.sp
                        ),
                        shape = RoundedCornerShape(14.dp),
                        minLines = 18,
                        maxLines = Int.MAX_VALUE,
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrect = false)
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = onValidate,
                            enabled = !runtimeBusy && !validating && config.isNotBlank(),
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp)
                        ) { Text(if (validating) "校检中…" else "校检配置") }
                        Button(
                            onClick = onSave,
                            enabled = !runtimeBusy && !validating && config.isNotBlank(),
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp)
                        ) { Icon(Icons.Rounded.Save, null); Spacer(Modifier.width(4.dp)); Text("校检并保存") }
                    }
                }
            }
        }
    }
}

@Composable
private fun LogsPage(
    modifier: Modifier,
    logs: String,
    source: String,
    onSourceChange: (String) -> Unit,
    onRefresh: () -> Unit
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    var menuExpanded by rememberSaveable { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current
    val sources = listOf("all" to "全部日志", "core" to "Core 日志", "service" to "服务日志", "monitor" to "监控日志", "boot" to "启动日志")
    Column(modifier.fillMaxSize().padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("运行日志", fontSize = 24.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                Text(sources.firstOrNull { it.first == source }?.second ?: "全部日志", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp)
            }
            Box {
                TextButton(onClick = { menuExpanded = true }) { Text(sources.firstOrNull { it.first == source }?.second ?: "选择日志") }
                DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
                    sources.forEach { (key, title) -> DropdownMenuItem(text = { Text(title) }, onClick = { onSourceChange(key); menuExpanded = false }) }
                }
            }
            IconButton(onClick = onRefresh) { Icon(Icons.Rounded.Refresh, "刷新日志") }
            IconButton(onClick = { clipboard.setText(AnnotatedString(logs)) }, enabled = logs.isNotBlank()) {
                Icon(Icons.Rounded.ContentCopy, "复制日志")
            }
            IconButton(onClick = { expanded = !expanded }) {
                Icon(if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, if (expanded) "收起日志" else "展开日志")
            }
        }
        val visibleLogs = if (expanded) logs else logs.lines().takeLast(28).joinToString("\n")
        Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.fillMaxSize()) {
            Text(
                visibleLogs,
                modifier = if (expanded) Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(14.dp)
                    else Modifier.fillMaxSize().padding(14.dp),
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 11.sp,
                lineHeight = 16.sp,
                maxLines = if (expanded) Int.MAX_VALUE else 28,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace
            )
        }
    }
}

@Composable
private fun InfoTile(title: String, value: String, icon: androidx.compose.ui.graphics.vector.ImageVector, modifier: Modifier) {
    Card(modifier, shape = RoundedCornerShape(21.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(icon, null, tint = Blue)
            Text(title, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Medium)
            Text(value, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
        }
    }
}

@Composable
private fun SmoothLine(modifier: Modifier) {
    Canvas(modifier) {
        val values = listOf(0.78f, 0.69f, 0.73f, 0.49f, 0.55f, 0.37f, 0.44f, 0.25f, 0.31f, 0.17f)
        val path = Path()
        val dx = size.width / (values.size - 1)
        values.forEachIndexed { index, value ->
            val x = index * dx
            val y = value * size.height
            if (index == 0) path.moveTo(x, y) else {
                val px = (index - 1) * dx
                val py = values[index - 1] * size.height
                val mid = (px + x) / 2f
                path.cubicTo(mid, py, mid, y, x, y)
            }
        }
        drawPath(path, Blue, style = Stroke(width = 3.5.dp.toPx(), cap = StrokeCap.Round))
    }
}
