package com.honk.color

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.honk.color.service.HonkServiceController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Optional ongoing status notification. Disabled by default; started and
 * stopped explicitly by the user from the home page.
 */
class StatusNotificationService : Service() {
    companion object {
        const val ACTION_STOP = "com.honk.color.action.STOP_STATUS_NOTIFICATION"
        const val CHANNEL_ID = "honk_status"
        const val NOTIFICATION_ID = 4201
        const val PREFS = "honk_status_notification"
        const val KEY_ENABLED = "enabled"
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var loop: Job? = null

    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "Honk 运行状态",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "显示 Honk Core 状态与当前节点"
                    setShowBadge(false)
                }
            )
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        val initial = buildNotification("Honk", "正在读取状态…")
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, initial, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, initial)
        }
        if (loop == null) {
            loop = scope.launch {
                while (isActive) {
                    refresh()
                    delay(15_000)
                }
            }
        }
        return START_STICKY
    }

    private suspend fun refresh() {
        val statusResult = runCatching { HonkServiceController.status() }.getOrNull()
        val status = StatusParser.parse(statusResult?.output.orEmpty())
        val title = when {
            status.isRunning -> "Honk 运行中"
            status.state == CoreState.STOPPED -> "Honk 已停止"
            status.state == CoreState.FAILED -> "Honk 状态读取失败"
            else -> "Honk 状态未知"
        }
        val config = runCatching { RootRuntime.readConfig() }.getOrNull()
        var chain = ""
        if (config != null && config.ok) {
            ClashApi.fetchSnapshot(config.output).getOrNull()?.let {
                chain = EnvironmentDoctor.statusSelectedChain(it)
            }
        }
        val lines = mutableListOf<String>()
        lines.add(title + (status.pid?.let { " · PID $it" } ?: ""))
        if (chain.isNotBlank()) lines.add("当前策略：$chain")
        status.datapath?.let { lines.add("数据路径：$it") }
        status.wifi?.let { lines.add(if (it.connected) "网络：${it.ssid}" else "网络：移动数据/未连接 Wi-Fi") }
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(NOTIFICATION_ID, buildNotification(lines.first(), lines.drop(1).joinToString(" · ")))
    }

    private fun buildNotification(title: String, text: String): Notification {
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this,
            1,
            Intent(this, StatusNotificationService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_honk_status)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(0, "关闭状态通知", stop)
            .build()
    }

    override fun onDestroy() {
        loop?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
