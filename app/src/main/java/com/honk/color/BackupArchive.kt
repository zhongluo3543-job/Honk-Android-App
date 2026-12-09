package com.honk.color

import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

data class AppBackupSnapshot(
    val config: String,
    val wifi: WifiServiceSettings,
    val panelMode: String,
    val clashUrl: String,
    val clashSecret: String
)

object BackupArchive {
    private const val ENTRY = "honk-backup.json"
    private const val VERSION = 1

    fun encode(snapshot: AppBackupSnapshot): ByteArray {
        require(snapshot.config.isNotBlank()) { "当前没有可备份的 config.dae" }
        val root = JSONObject().apply {
            put("format", "com.honk.color.backup")
            put("version", VERSION)
            put("created_at", System.currentTimeMillis())
            put("config", snapshot.config)
            put("wifi", JSONObject().apply {
                put("enabled", snapshot.wifi.enabled)
                put("disconnect_start_connect_stop", ruleJson(snapshot.wifi.disconnectStartConnectStop))
                put("disconnect_stop_connect_start", ruleJson(snapshot.wifi.disconnectStopConnectStart))
            })
            put("panel", JSONObject().apply {
                put("mode", snapshot.panelMode)
                put("clash_url", snapshot.clashUrl)
                put("clash_secret", snapshot.clashSecret)
            })
        }
        return ByteArrayOutputStream().use { bytes ->
            ZipOutputStream(bytes).use { zip ->
                zip.putNextEntry(ZipEntry(ENTRY))
                zip.write(root.toString(2).toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            bytes.toByteArray()
        }
    }

    fun decode(bytes: ByteArray): AppBackupSnapshot {
        require(bytes.isNotEmpty() && bytes.size <= 20 * 1024 * 1024) { "备份文件为空或超过 20 MB" }
        var payload: String? = null
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                if (!entry.isDirectory && entry.name == ENTRY) {
                    val out = ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    var total = 0
                    while (true) {
                        val count = zip.read(buffer)
                        if (count <= 0) break
                        total += count
                        require(total <= 20 * 1024 * 1024) { "备份内容过大" }
                        out.write(buffer, 0, count)
                    }
                    payload = out.toString("UTF-8")
                    break
                }
                zip.closeEntry()
                entry = zip.nextEntry
            }
        }
        val root = JSONObject(payload ?: error("不是有效的 Honk 备份 ZIP"))
        require(root.optString("format") == "com.honk.color.backup") { "备份文件格式不匹配" }
        require(root.optInt("version", -1) == VERSION) { "暂不支持此备份版本" }
        val config = root.optString("config")
        require(config.isNotBlank() && config.contains("data_dir")) { "备份中缺少有效的 config.dae" }
        val wifiJson = root.getJSONObject("wifi")
        val panelJson = root.getJSONObject("panel")
        val mode = panelJson.optString("mode", "doona")
        require(mode == "doona" || mode == "clash") { "备份中的面板类型无效" }
        val clashUrl = panelJson.optString("clash_url", "http://127.0.0.1:9090/ui/")
        val secret = panelJson.optString("clash_secret", "")
        return AppBackupSnapshot(
            config = config,
            wifi = WifiServiceSettings(
                enabled = wifiJson.optBoolean("enabled", false),
                disconnectStartConnectStop = parseRule(wifiJson.getJSONObject("disconnect_start_connect_stop")),
                disconnectStopConnectStart = parseRule(wifiJson.getJSONObject("disconnect_stop_connect_start"))
            ),
            panelMode = mode,
            clashUrl = clashUrl,
            clashSecret = secret
        )
    }

    private fun ruleJson(rule: WifiTriggerRuleSettings) = JSONObject().apply {
        put("enabled", rule.enabled)
        put("ssids", rule.ssids)
        put("bssids", rule.bssids)
    }

    private fun parseRule(json: JSONObject) = WifiTriggerRuleSettings(
        enabled = json.optBoolean("enabled", false),
        ssids = json.optString("ssids", ""),
        bssids = json.optString("bssids", "")
    )
}
