package com.honk.color

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.service.quicksettings.TileService
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.honk.color.service.HonkServiceController
import com.honk.color.ui.ConfigScreen
import com.honk.color.ui.DiagnosticsScreen
import com.honk.color.ui.HomeScreen
import com.honk.color.ui.HonkTheme
import com.honk.color.ui.LogsScreen
import com.honk.color.ui.ServiceScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private val actionState = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        RootRuntime.attach(this)
        captureAction(intent)
        setContent { HonkApp(actionState) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        captureAction(intent)
    }

    private fun captureAction(intent: Intent?) {
        val action = intent?.action ?: return
        if (action.startsWith("com.honk.color.action.")) {
            actionState.value = action
        }
    }
}

private fun requestTileRefresh(context: Context) {
    runCatching {
        TileService.requestListeningState(
            context,
            ComponentName(context, HonkTileService::class.java)
        )
    }
}

@Composable
private fun HonkApp(actionState: androidx.compose.runtime.MutableState<String?>) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var statusRaw by remember { mutableStateOf("") }
    var initializing by remember { mutableStateOf(true) }
    var coreBusy by remember { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(false) }
    var runtimeBusy by remember { mutableStateOf(false) }
    var runtimeReady by remember { mutableStateOf(false) }
    var config by remember { mutableStateOf("") }
    var savedConfig by remember { mutableStateOf("") }
    var configLoading by remember { mutableStateOf(false) }
    var configDirty by remember { mutableStateOf(false) }
    var validation by remember { mutableStateOf("尚未校检") }
    var validating by remember { mutableStateOf(false) }
    var savingConfig by remember { mutableStateOf(false) }
    var logs by remember { mutableStateOf("") }
    var logsLoading by remember { mutableStateOf(false) }
    var logsPaused by rememberSaveable { mutableStateOf(false) }
    var logSource by rememberSaveable { mutableStateOf("all") }
    var wifiSettings by remember { mutableStateOf(WifiServiceSettings()) }
    var savedWifiSettings by remember { mutableStateOf(WifiServiceSettings()) }
    var wifiSaving by remember { mutableStateOf(false) }
    var showPostUpdateImport by remember { mutableStateOf(false) }
    var trafficConfig by remember { mutableStateOf("") }
    var trafficSamples by remember { mutableStateOf<List<TrafficPoint>>(emptyList()) }
    var trafficStatus by remember { mutableStateOf("") }
    var uploadRate by remember { mutableLongStateOf(0L) }
    var downloadRate by remember { mutableLongStateOf(0L) }
    var pendingBackup by remember { mutableStateOf<AppBackupSnapshot?>(null) }
    var backupBusy by remember { mutableStateOf(false) }
    var showStopConfirmation by rememberSaveable { mutableStateOf(false) }
    var showRestartConfirmation by rememberSaveable { mutableStateOf(false) }
    var showDiscardConfirmation by rememberSaveable { mutableStateOf(false) }
    var discardAction by rememberSaveable { mutableStateOf("load") }
    var message by remember { mutableStateOf("") }
    var messageNonce by remember { mutableIntStateOf(0) }

    // New capability states
    var guardStatus by remember {
        mutableStateOf(Ipv6GuardStatus(false, emptyList(), false, emptyList(), true))
    }
    var guardBusy by remember { mutableStateOf(false) }
    var clashSnapshot by remember { mutableStateOf<ClashApi.Snapshot?>(null) }
    var clashError by remember { mutableStateOf<String?>(null) }
    var clashBusy by remember { mutableStateOf(false) }
    var testingNode by remember { mutableStateOf<String?>(null) }
    var doctorReport by remember { mutableStateOf<DoctorReport?>(null) }
    var doctorBusy by remember { mutableStateOf(false) }
    var doctorError by remember { mutableStateOf<String?>(null) }
    var latestTags by remember { mutableStateOf<Pair<String, String>?>(null) }
    var updateChecking by remember { mutableStateOf(false) }
    var updateError by remember { mutableStateOf<String?>(null) }
    var historyEntries by remember { mutableStateOf<List<ConfigHistory.Entry>>(emptyList()) }
    var recentEvents by remember { mutableStateOf<List<ServiceEvent>>(emptyList()) }
    var notificationEnabled by remember { mutableStateOf(false) }
    var notificationBusy by remember { mutableStateOf(false) }
    var handledAction by remember { mutableStateOf<String?>(null) }

    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val status = remember(statusRaw) { StatusParser.parse(statusRaw) }

    fun notify(text: String) {
        message = text
        messageNonce++
    }

    fun reloadConfig() {
        scope.launch {
            configLoading = true
            try {
                val loaded = withContext(Dispatchers.IO) { HonkServiceController.readConfig() }
                if (loaded.ok) {
                    config = loaded.output
                    savedConfig = loaded.output
                    trafficConfig = loaded.output
                    configDirty = false
                    validation = "已重新读取"
                } else notify(loaded.output)
            } finally {
                configLoading = false
            }
        }
    }

    suspend fun refreshStatus() {
        statusRaw = withContext(Dispatchers.IO) { HonkServiceController.status().output }
    }

    suspend fun refreshGuard() {
        guardStatus = withContext(Dispatchers.IO) { Ipv6Guard.read() }
    }

    suspend fun refreshEvents() {
        recentEvents = withContext(Dispatchers.IO) { ServiceEventLog.readRecent(6) }
    }

    suspend fun refreshClash() {
        val cfg = trafficConfig.ifBlank { savedConfig }
        if (cfg.isBlank()) {
            clashError = "尚未读取配置"
            clashSnapshot = null
            return
        }
        clashBusy = true
        try {
            val result = withContext(Dispatchers.IO) { ClashApi.fetchSnapshot(cfg) }
            result.onSuccess {
                clashSnapshot = it
                clashError = null
            }.onFailure {
                clashError = it.message ?: "Clash API 暂不可用"
                clashSnapshot = null
            }
        } finally {
            clashBusy = false
        }
    }

    suspend fun refreshDoctor() {
        doctorBusy = true
        try {
            if (trafficConfig.isBlank() && savedConfig.isBlank()) {
                val loaded = withContext(Dispatchers.IO) { HonkServiceController.readConfig() }
                if (loaded.ok) {
                    savedConfig = loaded.output
                    trafficConfig = loaded.output
                    if (!configDirty) config = loaded.output
                }
            }
            val currentStatus = StatusParser.parse(statusRaw)
            val guard = withContext(Dispatchers.IO) { Ipv6Guard.read() }
            guardStatus = guard
            val cfg = trafficConfig.ifBlank { savedConfig }
            var clash = clashSnapshot
            if (clash == null && cfg.isNotBlank()) {
                val result = withContext(Dispatchers.IO) { ClashApi.fetchSnapshot(cfg) }
                result.onSuccess {
                    clash = it
                    clashSnapshot = it
                    clashError = null
                }.onFailure {
                    clashError = it.message ?: "Clash API 暂不可用"
                }
            }
            doctorReport = withContext(Dispatchers.IO) {
                EnvironmentDoctor.inspect(context, currentStatus, guard, clash, validation)
            }
            doctorError = null
        } catch (error: Exception) {
            doctorError = "诊断失败：" + (error.message ?: "unknown")
        } finally {
            doctorBusy = false
        }
    }

    fun refreshHistory() {
        historyEntries = ConfigHistory.list(context)
    }

    suspend fun refreshConfigFromDisk() {
        val loaded = withContext(Dispatchers.IO) { HonkServiceController.readConfig() }
        if (loaded.ok) {
            savedConfig = loaded.output
            trafficConfig = loaded.output
            if (!configDirty) config = loaded.output
        }
    }

    suspend fun refreshWifiFromDisk() {
        val wifi = withContext(Dispatchers.IO) { HonkServiceController.readWifiSettings() }
        wifiSettings = wifi.second
        savedWifiSettings = wifi.second
        if (!wifi.first.ok) notify(wifi.first.output)
    }

    suspend fun refreshAfterRuntimeInstall() {
        runtimeReady = true
        refreshStatus()
        val loaded = withContext(Dispatchers.IO) { HonkServiceController.readConfig() }
        if (loaded.ok) {
            config = loaded.output
            savedConfig = loaded.output
            trafficConfig = loaded.output
            configDirty = false
            validation = "已重新读取"
        }
        refreshWifiFromDisk()
        refreshGuard()
        refreshClash()
        refreshEvents()
    }

    fun setNotification(enabled: Boolean) {
        val prefs = context.getSharedPreferences(StatusNotificationService.PREFS, Context.MODE_PRIVATE)
        if (enabled) {
            val started = runCatching {
                ContextCompat.startForegroundService(
                    context,
                    Intent(context, StatusNotificationService::class.java)
                )
            }.isSuccess
            if (started) {
                prefs.edit().putBoolean(StatusNotificationService.KEY_ENABLED, true).apply()
                notificationEnabled = true
                notify("已开启常驻状态通知")
            } else {
                notify("无法启动状态通知服务")
            }
        } else {
            prefs.edit().putBoolean(StatusNotificationService.KEY_ENABLED, false).apply()
            context.stopService(Intent(context, StatusNotificationService::class.java))
            notificationEnabled = false
            notify("已关闭常驻状态通知")
        }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            setNotification(true)
        } else {
            notify("未授予通知权限，无法显示常驻状态通知")
            notificationEnabled = false
        }
    }

    fun toggleNotification(enabled: Boolean) {
        if (!enabled) {
            setNotification(false)
            return
        }
        val needsPermission = Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        if (needsPermission) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            setNotification(true)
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
                    configDirty = imported != savedConfig
                    validation = "已导入配置，尚未校检"
                    notify("配置已导入编辑区；校检通过后再保存")
                } catch (error: Exception) {
                    notify("导入失败：" + (error.message ?: "unknown"))
                }
            }
        }
    }

    val runtimeBundleLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                runtimeBusy = true
                notify("正在读取并校验本地 Core 运行包…")
                try {
                    val imported = withContext(Dispatchers.IO) {
                        context.contentResolver.openInputStream(uri)?.use {
                            RuntimeImportManager.importLocalZip(context, it)
                        } ?: error("无法读取运行包")
                    }
                    val deployed = withContext(Dispatchers.IO) { HonkServiceController.installRuntime() }
                    if (!deployed.ok) error(deployed.output)
                    refreshAfterRuntimeInstall()
                    notify("$imported；运行文件已部署")
                } catch (error: Exception) {
                    notify("本地导入失败：" + (error.message ?: "unknown"))
                } finally {
                    runtimeBusy = false
                }
            }
        }
    }

    fun importLatestRuntime() {
        scope.launch {
            runtimeBusy = true
            notify("正在连接 Core Release 并下载运行文件…")
            try {
                val downloaded = withContext(Dispatchers.IO) {
                    RuntimeImportManager.importLatest(context)
                }
                val deployed = withContext(Dispatchers.IO) { HonkServiceController.installRuntime() }
                if (!deployed.ok) error(deployed.output)
                refreshAfterRuntimeInstall()
                notify("$downloaded；运行文件已部署")
            } catch (error: Exception) {
                notify("在线导入失败：" + (error.message ?: "unknown"))
            } finally {
                runtimeBusy = false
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
                    notify("配置已导出")
                } catch (error: Exception) {
                    notify("导出失败：" + (error.message ?: "unknown"))
                }
            }
        }
    }

    val exportLogsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain")
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        context.contentResolver.openOutputStream(uri)?.use { it.write(logs.toByteArray(Charsets.UTF_8)) }
                            ?: error("无法写入目标文件")
                    }
                    notify("日志已导出")
                } catch (error: Exception) {
                    notify("日志导出失败：" + (error.message ?: "unknown"))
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
                notify("完整备份已导出（配置和 Wi-Fi 规则）")
            } catch (error: Exception) {
                notify("备份失败：" + (error.message ?: "unknown"))
            } finally {
                backupBusy = false
            }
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
                notify("备份文件校验通过，请确认恢复")
            } catch (error: Exception) {
                notify("读取备份失败：" + (error.message ?: "unknown"))
            } finally {
                backupBusy = false
            }
        }
    }

    fun refreshStatusManually() {
        scope.launch {
            refreshing = true
            try {
                refreshStatus()
                if (tab == 0) {
                    refreshClash()
                    refreshGuard()
                }
                if (tab == 4) {
                    refreshEvents()
                    refreshDoctor()
                }
            } finally {
                refreshing = false
            }
        }
    }

    fun startCore() {
        scope.launch {
            coreBusy = true
            try {
                val result = withContext(Dispatchers.IO) { HonkServiceController.start() }
                notify(result.output)
                refreshStatus()
                refreshConfigFromDisk()
                refreshClash()
                requestTileRefresh(context)
            } finally {
                coreBusy = false
            }
        }
    }

    fun stopCore() {
        scope.launch {
            coreBusy = true
            try {
                val result = withContext(Dispatchers.IO) { HonkServiceController.stop() }
                notify(result.output)
                refreshStatus()
                refreshClash()
                requestTileRefresh(context)
            } finally {
                coreBusy = false
            }
        }
    }

    fun restartCore() {
        scope.launch {
            coreBusy = true
            try {
                val result = withContext(Dispatchers.IO) { HonkServiceController.restart() }
                notify(result.output)
                refreshStatus()
                refreshConfigFromDisk()
                refreshClash()
                requestTileRefresh(context)
            } finally {
                coreBusy = false
            }
        }
    }

    fun saveWifiSettings() {
        scope.launch {
            wifiSaving = true
            try {
                val saved = withContext(Dispatchers.IO) { HonkServiceController.saveWifiSettings(wifiSettings) }
                notify(saved.output)
                if (saved.ok) {
                    savedWifiSettings = wifiSettings
                    refreshStatus()
                    refreshEvents()
                }
            } finally {
                wifiSaving = false
            }
        }
    }

    fun validateConfig() {
        scope.launch {
            validating = true
            try {
                val result = withContext(Dispatchers.IO) { HonkServiceController.validateConfig(config) }
                validation = if (result.ok) "校检通过" else "校检失败：" + result.output.lineSequence().firstOrNull().orEmpty().take(140)
                notify(result.output)
            } finally {
                validating = false
            }
        }
    }

    fun saveConfig() {
        scope.launch {
            savingConfig = true
            try {
                val previousSaved = savedConfig
                val result = withContext(Dispatchers.IO) { HonkServiceController.saveConfig(config) }
                notify(result.output)
                if (result.ok) {
                    if (previousSaved.isNotBlank() && previousSaved != config) {
                        withContext(Dispatchers.IO) { ConfigHistory.record(context, previousSaved) }
                    }
                    val actual = withContext(Dispatchers.IO) { HonkServiceController.readConfig() }
                    if (actual.ok) {
                        config = actual.output
                        savedConfig = actual.output
                        trafficConfig = actual.output
                        configDirty = false
                    }
                    refreshHistory()
                    refreshStatus()
                    refreshClash()
                    validation = if (result.output.contains("Core 当前未运行")) {
                        "校检通过 · 配置已保存；Core 未运行"
                    } else "校检通过 · 已保存并应用"
                } else {
                    validation = if (result.output.contains("校检失败")) {
                        "校检失败，未保存：" + result.output.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty().take(140)
                    } else {
                        "保存或应用失败：" + result.output.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty().take(140)
                    }
                }
            } finally {
                savingConfig = false
            }
        }
    }

    // Shortcut actions from app icon, Quick Settings tile companions etc.
    LaunchedEffect(actionState.value, initializing) {
        val action = actionState.value ?: return@LaunchedEffect
        if (initializing || action == handledAction) return@LaunchedEffect
        handledAction = action
        actionState.value = null
        when (action) {
            "com.honk.color.action.START" -> startCore()
            "com.honk.color.action.STOP" -> stopCore()
            "com.honk.color.action.RESTART" -> restartCore()
            "com.honk.color.action.OPEN_CONFIG" -> tab = 2
        }
    }

    LaunchedEffect(Unit) {
        val updatePrefs = context.getSharedPreferences("honk_app_update", Context.MODE_PRIVATE)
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
        val installed = withContext(Dispatchers.IO) { HonkServiceController.installRuntime() }
        runtimeReady = installed.ok
        statusRaw = if (installed.ok) {
            withContext(Dispatchers.IO) { HonkServiceController.status().output }
        } else {
            installed.output
        }
        if (installed.ok) {
            val loaded = withContext(Dispatchers.IO) { HonkServiceController.readConfig() }
            if (loaded.ok) {
                config = loaded.output
                savedConfig = loaded.output
                trafficConfig = loaded.output
                configDirty = false
            }
        }
        val wifi = withContext(Dispatchers.IO) { HonkServiceController.readWifiSettings() }
        wifiSettings = wifi.second
        savedWifiSettings = wifi.second
        if (!wifi.first.ok) notify(wifi.first.output)
        if (!installed.ok) notify(installed.output)
        refreshHistory()
        refreshGuard()
        refreshEvents()
        if (savedConfig.isNotBlank()) refreshClash()
        refreshDoctor()
        val prefs = context.getSharedPreferences(StatusNotificationService.PREFS, Context.MODE_PRIVATE)
        val wantNotification = prefs.getBoolean(StatusNotificationService.KEY_ENABLED, false)
        val canNotify = Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        if (wantNotification && canNotify) {
            runCatching {
                ContextCompat.startForegroundService(
                    context,
                    Intent(context, StatusNotificationService::class.java)
                )
            }
            notificationEnabled = true
        } else if (wantNotification) {
            prefs.edit().putBoolean(StatusNotificationService.KEY_ENABLED, false).apply()
        }
        requestTileRefresh(context)
        initializing = false
    }

    LaunchedEffect(messageNonce) {
        if (messageNonce == 0) return@LaunchedEffect
        val summary = message.lineSequence().firstOrNull { it.isNotBlank() }?.take(180).orEmpty()
        if (summary.isNotBlank()) snackbarHostState.showSnackbar(summary)
    }

    LaunchedEffect(tab, runtimeReady) {
        if (!runtimeReady) return@LaunchedEffect
        while (true) {
            try {
                refreshStatus()
                when (tab) {
                    0 -> {
                        refreshGuard()
                        refreshClash()
                    }
                    1 -> refreshEvents()
                    2 -> if (doctorReport == null) refreshDoctor()
                    4 -> {
                        refreshGuard()
                        refreshClash()
                        refreshEvents()
                        refreshDoctor()
                    }
                }
            } catch (error: Exception) {
                statusRaw = "状态读取失败：" + (error.message ?: "unknown")
            }
            delay(
                when (tab) {
                    0 -> 5000
                    1 -> 8000
                    4 -> 10000
                    else -> 10000
                }
            )
        }
    }

    LaunchedEffect(tab, logSource, logsPaused) {
        if (tab != 3) return@LaunchedEffect
        if (logs.isBlank()) logsLoading = true
        logs = withContext(Dispatchers.IO) { HonkServiceController.readLogs(logSource).output }
        logsLoading = false
        if (logsPaused) return@LaunchedEffect
        while (true) {
            delay(2000)
            try {
                logs = withContext(Dispatchers.IO) { HonkServiceController.readLogs(logSource).output }
            } catch (_: Exception) {
                // Keep the last visible log on transient read errors.
            }
        }
    }

    LaunchedEffect(trafficConfig) {
        trafficSamples = emptyList()
        uploadRate = 0L
        downloadRate = 0L
        if (trafficConfig.isNotBlank()) {
            trafficStatus = "等待核心启动"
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
        } else {
            trafficStatus = "尚未读取配置"
        }
    }

    HonkTheme {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            contentWindowInsets = WindowInsets.safeDrawing,
            snackbarHost = { SnackbarHost(snackbarHostState) },
            bottomBar = {
                NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                    NavigationBarItem(
                        selected = tab == 0,
                        onClick = { tab = 0 },
                        icon = { Icon(Icons.Rounded.Home, null) },
                        label = { Text("首页", fontSize = 11.sp) }
                    )
                    NavigationBarItem(
                        selected = tab == 1,
                        onClick = { tab = 1 },
                        icon = { Icon(Icons.Rounded.Wifi, null) },
                        label = { Text("服务", fontSize = 11.sp) }
                    )
                    NavigationBarItem(
                        selected = tab == 2,
                        onClick = { tab = 2 },
                        icon = { Icon(Icons.Rounded.Tune, null) },
                        label = { Text("配置", fontSize = 11.sp) }
                    )
                    NavigationBarItem(
                        selected = tab == 3,
                        onClick = { tab = 3 },
                        icon = { Icon(Icons.Rounded.Terminal, null) },
                        label = { Text("日志", fontSize = 11.sp) }
                    )
                    NavigationBarItem(
                        selected = tab == 4,
                        onClick = { tab = 4 },
                        icon = { Icon(Icons.Rounded.Security, null) },
                        label = { Text("检测", fontSize = 11.sp) }
                    )
                }
            }
        ) { padding ->
            when (tab) {
                0 -> HomeScreen(
                    modifier = Modifier.padding(padding),
                    status = status,
                    serviceBusy = coreBusy,
                    refreshing = refreshing,
                    initializing = initializing,
                    trafficStatus = trafficStatus,
                    uploadRate = uploadRate,
                    downloadRate = downloadRate,
                    trafficSamples = trafficSamples,
                    guard = guardStatus,
                    guardBusy = guardBusy,
                    clash = clashSnapshot,
                    clashError = clashError,
                    clashBusy = clashBusy,
                    testingNode = testingNode,
                    notificationEnabled = notificationEnabled,
                    notificationBusy = notificationBusy,
                    onRefresh = { refreshStatusManually() },
                    onStart = { startCore() },
                    onStop = { showStopConfirmation = true },
                    onRestart = { showRestartConfirmation = true },
                    onToggleGuard = { enabled ->
                        scope.launch {
                            guardBusy = true
                            try {
                                val result = withContext(Dispatchers.IO) { Ipv6Guard.setEnabled(enabled) }
                                notify(result.output)
                                if (result.ok) {
                                    delay(6000)
                                    refreshGuard()
                                    refreshStatus()
                                }
                            } finally {
                                guardBusy = false
                            }
                        }
                    },
                    onRefreshClash = { scope.launch { refreshClash() } },
                    onSelectNode = { group, node ->
                        scope.launch {
                            val cfg = trafficConfig.ifBlank { savedConfig }
                            if (cfg.isBlank()) {
                                notify("尚未读取配置，无法切换节点")
                            } else {
                                clashBusy = true
                                try {
                                    val result = withContext(Dispatchers.IO) { ClashApi.select(cfg, group, node) }
                                    result.onSuccess {
                                        notify("已将 $group 切换到 $node")
                                        refreshClash()
                                    }.onFailure {
                                        notify(it.message ?: "节点切换失败")
                                    }
                                } finally {
                                    clashBusy = false
                                }
                            }
                        }
                    },
                    onTestDelay = { node ->
                        scope.launch {
                            val cfg = trafficConfig.ifBlank { savedConfig }
                            if (cfg.isBlank()) {
                                notify("尚未读取配置，无法测速")
                            } else {
                                testingNode = node
                                try {
                                    val result = withContext(Dispatchers.IO) { ClashApi.delayTest(cfg, node) }
                                    result.onSuccess {
                                        notify("$node：$it ms")
                                        refreshClash()
                                    }.onFailure {
                                        notify("$node 测速失败：" + (it.message ?: "unknown"))
                                    }
                                } finally {
                                    testingNode = null
                                }
                            }
                        }
                    },
                    onToggleNotification = { toggleNotification(it) },
                    onOpenDiagnostics = { tab = 4 },
                    onOpenConfig = { tab = 2 }
                )
                1 -> ServiceScreen(
                    modifier = Modifier.padding(padding),
                    settings = wifiSettings,
                    savedSettings = savedWifiSettings,
                    saving = wifiSaving,
                    wifi = status.wifi,
                    recentEvents = recentEvents,
                    onChange = { wifiSettings = it },
                    onDiscard = { wifiSettings = savedWifiSettings },
                    onSave = { saveWifiSettings() }
                )
                2 -> ConfigScreen(
                    modifier = Modifier.padding(padding),
                    config = config,
                    savedConfig = savedConfig,
                    validation = validation,
                    validating = validating,
                    saving = savingConfig,
                    loading = configLoading,
                    dirty = configDirty,
                    runtimeReady = runtimeReady,
                    runtimeBusy = runtimeBusy,
                    backupBusy = backupBusy,
                    showPostUpdateImport = showPostUpdateImport,
                    history = historyEntries,
                    versions = doctorReport?.versions,
                    latestTags = latestTags,
                    updateChecking = updateChecking,
                    updateError = updateError,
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
                        context.getSharedPreferences("honk_app_update", Context.MODE_PRIVATE)
                            .edit().putBoolean("post_update_import_pending", false).apply()
                    },
                    onPostUpdateImport = {
                        if (configDirty) {
                            discardAction = "post_update_import"
                            showDiscardConfirmation = true
                        } else importConfigLauncher.launch(arrayOf("*/*"))
                    },
                    onConfigChange = { updated ->
                        config = updated
                        configDirty = updated != savedConfig
                    },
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
                    onRevert = {
                        config = savedConfig
                        configDirty = false
                        validation = "已撤销未保存的修改"
                    },
                    onValidate = { validateConfig() },
                    onSave = { saveConfig() },
                    onHistoryLoad = { name ->
                        val text = ConfigHistory.read(context, name)
                        if (text == null) {
                            notify("无法读取所选历史版本")
                        } else {
                            config = text
                            configDirty = text != savedConfig
                            validation = "已载入历史版本，尚未校检"
                            notify("历史版本已载入编辑区，校检并保存后生效")
                        }
                    },
                    onHistoryDelete = { name ->
                        ConfigHistory.delete(context, name)
                        refreshHistory()
                        notify("已删除历史版本")
                    },
                    onRefreshHistory = { refreshHistory() },
                    onCheckUpdates = {
                        scope.launch {
                            updateChecking = true
                            updateError = null
                            try {
                                val tags = withContext(Dispatchers.IO) { RuntimeImportManager.latestTags() }
                                latestTags = tags
                                notify("最新稳定版：Core ${tags.first} · boxctl ${tags.second}")
                            } catch (error: Exception) {
                                updateError = "检查更新失败：" + (error.message ?: "unknown")
                            } finally {
                                updateChecking = false
                            }
                        }
                    }
                )
                3 -> LogsScreen(
                    modifier = Modifier.padding(padding),
                    logs = logs,
                    source = logSource,
                    loading = logsLoading,
                    paused = logsPaused,
                    onPausedChange = { logsPaused = it },
                    onSourceChange = { logSource = it },
                    onRefresh = {
                        scope.launch {
                            logsLoading = true
                            try {
                                logs = withContext(Dispatchers.IO) { HonkServiceController.readLogs(logSource).output }
                            } finally {
                                logsLoading = false
                            }
                        }
                    },
                    onCopied = { notify("日志已复制到剪贴板") },
                    onExport = { exportLogsLauncher.launch("honk-logs.txt") }
                )
                else -> DiagnosticsScreen(
                    modifier = Modifier.padding(padding),
                    report = doctorReport,
                    busy = doctorBusy,
                    error = doctorError,
                    latestTags = latestTags,
                    updateChecking = updateChecking,
                    updateError = updateError,
                    runtimeBusy = runtimeBusy,
                    onRefresh = {
                        scope.launch {
                            refreshStatus()
                            refreshGuard()
                            refreshEvents()
                            refreshDoctor()
                        }
                    },
                    onOnlineImport = { importLatestRuntime() },
                    onStart = { startCore() },
                    onStop = { showStopConfirmation = true },
                    onRestart = { showRestartConfirmation = true },
                    onConfig = { tab = 2 },
                    onLogs = { tab = 3 },
                    onCheckUpdates = {
                        scope.launch {
                            updateChecking = true
                            updateError = null
                            try {
                                val tags = withContext(Dispatchers.IO) { RuntimeImportManager.latestTags() }
                                latestTags = tags
                                notify("最新稳定版：Core ${tags.first} · boxctl ${tags.second}")
                            } catch (error: Exception) {
                                updateError = "检查更新失败：" + (error.message ?: "unknown")
                            } finally {
                                updateChecking = false
                            }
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
                    TextButton(enabled = !coreBusy, onClick = {
                        showRestartConfirmation = false
                        restartCore()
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
                    TextButton(enabled = !coreBusy, onClick = {
                        showStopConfirmation = false
                        stopCore()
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
                                    savedConfig = backup.config
                                    trafficConfig = backup.config
                                    wifiSettings = backup.wifi
                                    savedWifiSettings = backup.wifi
                                    configDirty = false
                                    validation = "备份恢复完成"
                                    refreshHistory()
                                    refreshStatus()
                                    refreshClash()
                                    notify("配置和 Wi-Fi 规则已恢复；Honk Core 未自动重启")
                                } catch (error: Exception) {
                                    notify("恢复未完全完成：" + (error.message ?: "unknown"))
                                } finally {
                                    backupBusy = false
                                }
                            }
                        }
                    ) { Text("确认恢复") }
                },
                dismissButton = { TextButton(onClick = { pendingBackup = null }) { Text("取消") } }
            )
        }
    }
}
