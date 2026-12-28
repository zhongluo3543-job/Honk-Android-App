package com.honk.color

import java.util.Locale

enum class CoreState { RUNNING, STOPPED, FAILED, UNKNOWN }

data class WifiSummary(
    val ssid: String,
    val bssid: String,
    val state: String
) {
    val connected: Boolean
        get() = state.equals("CONNECTED", ignoreCase = true) &&
            ssid.isNotBlank() && !ssid.startsWith("<")
}

/**
 * Parses the combined output of boxctl service status, monitor status and the
 * compact Wi-Fi summary into values the UI can render without stringly checks.
 */
data class CoreStatus(
    val state: CoreState,
    val pid: String?,
    val monitorRunning: Boolean?,
    val apiConnected: Boolean?,
    val storeKind: String?,
    val generation: String?,
    val datapath: String?,
    val routing: String?,
    val wifi: WifiSummary?,
    val failed: Boolean,
    val raw: String
) {
    val isRunning: Boolean get() = state == CoreState.RUNNING
    val isStopped: Boolean get() = state == CoreState.STOPPED
}

object StatusParser {
    private val PID = Regex("""\bPID=(\d+)""")
    private val STORE = Regex("""配置存储=([^\s，,]+)""")
    private val GENERATION = Regex("""generation=([^\s，,]+)""")
    private val DATAPATH = Regex("""datapath=([^\n，,]+)""")
    private val ROUTING = Regex("""routing=([^\n，,]+)""")
    private val WIFI_COMPACT = Regex("""SSID=(.*?)\s*\|\s*BSSID=(.*?)\s*\|\s*STATE=([A-Za-z_]+)""")
    private val WIFI_DUMP = Regex("""SSID:\s*(.*?),\s*BSSID:\s*([^,]+),.*?Supplicant state:\s*([A-Za-z_]+)""")

    fun parse(raw: String): CoreStatus {
        val lines = raw.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        val stateLine = lines.firstOrNull { it.startsWith("HONK_CORE_STATE=") }
        val failed = raw.contains("Root 命令失败", ignoreCase = true) ||
            lines.any { it.startsWith("Error:", ignoreCase = true) }
        val state = when {
            stateLine?.contains("RUNNING") == true -> CoreState.RUNNING
            stateLine?.contains("STOPPED") == true -> CoreState.STOPPED
            failed -> CoreState.FAILED
            else -> CoreState.UNKNOWN
        }
        val monitorLine = lines.firstOrNull { it.contains("network monitor", ignoreCase = true) }
        val monitorRunning = when {
            monitorLine == null -> null
            monitorLine.contains("not running", ignoreCase = true) ||
                monitorLine.contains("stopped", ignoreCase = true) -> false
            monitorLine.contains("running", ignoreCase = true) -> true
            else -> null
        }
        val apiLine = lines.firstOrNull { it.startsWith("Native API") }
        val apiConnected = when {
            apiLine == null -> null
            apiLine.contains("未连接") || apiLine.contains("未运行") -> false
            apiLine.contains("已连接") -> true
            else -> null
        }
        val wifiLine = lines.firstOrNull { it.contains("SSID=") || it.contains("mWifiInfo") }
        val wifi = wifiLine?.let { line ->
            val match = WIFI_COMPACT.find(line) ?: WIFI_DUMP.find(line)
            if (match == null) null else WifiSummary(
                ssid = match.groupValues[1].trim().removeSurrounding("\""),
                bssid = match.groupValues[2].trim(),
                state = match.groupValues[3].trim()
            )
        }
        return CoreStatus(
            state = state,
            pid = stateLine?.let { PID.find(it)?.groupValues?.getOrNull(1) },
            monitorRunning = monitorRunning,
            apiConnected = apiConnected,
            storeKind = STORE.find(raw)?.groupValues?.getOrNull(1),
            generation = GENERATION.find(raw)?.groupValues?.getOrNull(1),
            datapath = DATAPATH.find(raw)?.groupValues?.getOrNull(1)?.trim(),
            routing = ROUTING.find(raw)?.groupValues?.getOrNull(1)?.trim(),
            wifi = wifi,
            failed = failed,
            raw = raw.trim()
        )
    }

    fun formatRate(bytes: Long): String = when {
        bytes >= 1024L * 1024L ->
            String.format(Locale.US, "%.1f MB/s", bytes / (1024.0 * 1024.0))
        bytes >= 1024L -> String.format(Locale.US, "%.1f KB/s", bytes / 1024.0)
        else -> "$bytes B/s"
    }
}
