package com.honk.color

data class WifiRuleEvaluation(
    val enabled: Boolean,
    val matched: Boolean,
    val action: String,
    val detail: String
)

object WifiRuleMatcher {
    fun matches(rule: WifiTriggerRuleSettings, wifi: WifiSummary?): Boolean {
        if (wifi == null || !wifi.connected) return false
        val ssids = split(rule.ssids).map { it.lowercase() }
        val bssids = split(rule.bssids).map { normalizeBssid(it) }
        if (ssids.isEmpty() && bssids.isEmpty()) return true
        val ssidOk = ssids.isEmpty() || ssids.contains(wifi.ssid.trim().lowercase())
        val bssidOk = bssids.isEmpty() || bssids.contains(normalizeBssid(wifi.bssid))
        return ssidOk && bssidOk
    }

    fun evaluate(
        rule: WifiTriggerRuleSettings,
        wifi: WifiSummary?,
        actionWhenConnected: String,
        actionWhenDisconnected: String
    ): WifiRuleEvaluation {
        if (!rule.enabled) {
            return WifiRuleEvaluation(false, false, "未启用", "规则已关闭，不参与自动启停")
        }
        if (wifi == null) {
            return WifiRuleEvaluation(true, false, "-", "无法读取当前 Wi-Fi 状态")
        }
        if (!wifi.connected) {
            val matched = rule.ssids.isBlank() && rule.bssids.isBlank()
            return WifiRuleEvaluation(
                enabled = true,
                matched = matched,
                action = if (matched) actionWhenDisconnected else "无动作",
                detail = if (matched) {
                    "当前未连接 Wi-Fi，规则匹配任意网络：$actionWhenDisconnected"
                } else {
                    "当前未连接 Wi-Fi，无法匹配指定 SSID/BSSID：不触发"
                }
            )
        }
        val matched = matches(rule, wifi)
        return WifiRuleEvaluation(
            enabled = true,
            matched = matched,
            action = if (matched) actionWhenConnected else "无动作",
            detail = if (matched) {
                "当前网络 ${wifi.ssid} 命中规则：$actionWhenConnected"
            } else {
                "当前网络 ${wifi.ssid} 未命中规则：不触发"
            }
        )
    }

    private fun split(raw: String): List<String> =
        raw.split(',', '，', '\n').map { it.trim() }.filter { it.isNotEmpty() }

    private fun normalizeBssid(raw: String): String =
        raw.trim().lowercase().replace('-', ':')
}

data class ServiceEvent(val time: String, val kind: String, val text: String)

object ServiceEventLog {
    fun readRecent(limit: Int = 8): List<ServiceEvent> {
        val result = RootRuntime.runRoot(
            "tail -n 200 /data/adb/honk-only/run/runs.log 2>/dev/null || true"
        )
        return parse(result.output).takeLast(limit).reversed()
    }

    internal fun parse(raw: String): List<ServiceEvent> {
        val out = mutableListOf<ServiceEvent>()
        for (line in raw.lineSequence()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue
            val time = if (trimmed.length >= 19 && trimmed[4] == '-' && trimmed[10] == ' ') trimmed.substring(0, 19) else ""
            val body = if (time.isNotEmpty()) trimmed.substring(19).trim() else trimmed
            val kind = when {
                body.contains("Startup completed", true) || body.contains("Service started", true) -> "启动"
                body.contains("Stop completed", true) || body.contains("Service stopped", true) -> "停止"
                body.contains("Startup failed", true) -> "启动失败"
                body.contains("Network monitor stopped", true) || body.contains("Network monitor", true) -> "监控"
                else -> continue
            }
            val text = body.substringAfter(']', body).trim()
                .replace(Regex("""\bPID \d+"""), "PID •")
            out.add(ServiceEvent(time, kind, text.take(120)))
        }
        return out
    }
}
