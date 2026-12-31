package com.honk.color

import android.content.Context
import java.io.File

enum class CheckLevel { OK, WARN, ERROR, INFO }

data class DoctorCheck(
    val title: String,
    val detail: String,
    val level: CheckLevel
)

data class RuntimeVersions(
    val appVersion: String,
    val coreVersion: String,
    val boxctlVersion: String,
    val source: String,
    val activeInterface: String?
)

data class DoctorReport(
    val checks: List<DoctorCheck>,
    val versions: RuntimeVersions
)

/**
 * Read-only environment inspection for the diagnostics page. It never changes
 * system state; callers decide which repair action to invoke.
 */
object EnvironmentDoctor {
    private const val HOME = "/data/adb/honk-only"

    fun inspect(
        context: Context,
        status: CoreStatus,
        guard: Ipv6GuardStatus,
        clash: ClashApi.Snapshot?,
        configValidation: String
    ): DoctorReport {
        val probe = RootRuntime.runRoot(
            """
            H='$HOME'
            echo "UID=${'$'}(id -u 2>/dev/null || echo -1)"
            for b in boxctl boxbpf honk-core honk; do
              [ -x "${'$'}H/bin/${'$'}b" ] && echo "BIN_${'$'}b=1" || echo "BIN_${'$'}b=0"
            done
            echo "CORE_VERSION=${'$'}(timeout 5 "${'$'}H/bin/honk" --version 2>&1 | head -1)"
            echo "BOXCTL_VERSION=${'$'}(timeout 5 "${'$'}H/bin/boxctl" --version 2>&1 | head -1)"
            echo "CONFIG=$([ -s "${'$'}H/config.dae" ] && echo 1 || echo 0)"
            echo "IFACE=${'$'}(ip route get 1.1.1.1 2>/dev/null | awk '{ for (i=1;i<=NF;i++) if (${'$'}i=="dev") { print ${'$'}(i+1); exit } }')"
            """.trimIndent()
        )
        val lines = probe.output.lineSequence().map { it.trim() }.toList()
        fun value(key: String): String? = lines.firstOrNull { it.startsWith("$key=") }?.substringAfter('=')?.trim()
        val uid = value("UID") ?: "-1"
        val coreVersion = value("CORE_VERSION").orEmpty().ifBlank { "未知" }
        val boxctlVersion = value("BOXCTL_VERSION").orEmpty().ifBlank { "未知" }
        val activeInterface = value("IFACE")?.takeIf { it.isNotBlank() }
        val appVersion = try {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            info.versionName ?: "未知"
        } catch (_: Exception) {
            "未知"
        }
        val source = readRuntimeSource(context)

        val checks = mutableListOf<DoctorCheck>()
        checks.add(
            if (uid == "0") DoctorCheck("Root 授权", "Root 命令可用（uid=0）", CheckLevel.OK)
            else DoctorCheck("Root 授权", "未取得 Root 权限（uid=$uid）", CheckLevel.ERROR)
        )

        val missingBins = listOf("boxctl", "boxbpf", "honk-core", "honk").filter { value("BIN_$it") != "1" }
        val configExists = value("CONFIG") == "1"
        val runtimeCheck = if (missingBins.isEmpty() && configExists) {
            DoctorCheck("运行文件", "boxctl / boxbpf / honk-core 与 config.dae 均已部署", CheckLevel.OK)
        } else {
            DoctorCheck(
                "运行文件",
                "缺少：" + (missingBins + if (configExists) emptyList() else listOf("config.dae")).joinToString("、"),
                CheckLevel.ERROR
            )
        }
        checks.add(runtimeCheck)

        when {
            status.isRunning -> checks.add(
                DoctorCheck(
                    "Core 进程",
                    "运行中" + (status.pid?.let { " · PID $it" } ?: ""),
                    CheckLevel.OK
                )
            )
            status.state == CoreState.STOPPED -> checks.add(
                DoctorCheck("Core 进程", "已停止；启动后才会接管流量", CheckLevel.WARN)
            )
            status.state == CoreState.FAILED -> checks.add(
                DoctorCheck("Core 进程", "状态读取失败，请检查 Root 授权与运行文件", CheckLevel.ERROR)
            )
            else -> checks.add(DoctorCheck("Core 进程", "状态未知", CheckLevel.WARN))
        }

        when {
            !status.isRunning -> checks.add(DoctorCheck("eBPF 数据路径", "Core 未运行，无法确认数据路径", CheckLevel.WARN))
            status.datapath == null -> checks.add(
                DoctorCheck("eBPF 数据路径", "状态中未报告数据路径（可能 Native API 未就绪）", CheckLevel.WARN)
            )
            status.datapath.contains("fail", true) || status.datapath.contains("error", true) ->
                checks.add(DoctorCheck("eBPF 数据路径", status.datapath, CheckLevel.ERROR))
            else -> checks.add(DoctorCheck("eBPF 数据路径", status.datapath, CheckLevel.OK))
        }

        when {
            status.isRunning && status.apiConnected == true -> checks.add(
                DoctorCheck("Native API", "已连接" + (status.storeKind?.let { " · 配置存储 $it" } ?: ""), CheckLevel.OK)
            )
            status.isRunning && status.apiConnected == false -> checks.add(
                DoctorCheck("Native API", "未连接，请检查配置与端口占用", CheckLevel.WARN)
            )
            else -> checks.add(DoctorCheck("Native API", "Core 未运行时不可用", CheckLevel.INFO))
        }

        val validationFailed = configValidation.contains("失败") || configValidation.contains("错误")
        val validationPassed = configValidation.contains("通过") && !validationFailed
        when {
            validationPassed -> checks.add(DoctorCheck("配置校检", configValidation, CheckLevel.OK))
            validationFailed -> checks.add(DoctorCheck("配置校检", configValidation, CheckLevel.ERROR))
            !configExists -> checks.add(DoctorCheck("配置校检", "尚未部署 config.dae", CheckLevel.ERROR))
            else -> checks.add(DoctorCheck("配置校检", "本次会话尚未校检，可在配置页执行校检", CheckLevel.WARN))
        }

        val ifaceDetail = if (activeInterface.isNullOrBlank()) "未识别到默认数据接口" else "当前数据接口：$activeInterface"
        checks.add(
            DoctorCheck(
                "活动网络接口",
                ifaceDetail,
                if (activeInterface.isNullOrBlank()) CheckLevel.WARN else CheckLevel.INFO
            )
        )

        if (!guard.markerEnabled) {
            checks.add(
                DoctorCheck(
                    "IPv6 WebRTC 保护",
                    "未开启；浏览器可能通过 ICE host 候选暴露运营商公网 IPv6",
                    CheckLevel.WARN
                )
            )
        } else if (guard.interfaces.isEmpty()) {
            checks.add(
                DoctorCheck("IPv6 WebRTC 保护", "已开启，但尚未在任何活动接口生效", CheckLevel.WARN)
            )
        } else {
            val leak = guard.interfaces.filter { it.hasPublicIpv6 }
            val names = guard.interfaces.joinToString("、") { it.name }
            if (leak.isEmpty()) {
                checks.add(
                    DoctorCheck(
                        "IPv6 WebRTC 保护",
                        "已开启；受保护接口：$names，接口上未发现公网 IPv6",
                        CheckLevel.OK
                    )
                )
            } else {
                checks.add(
                    DoctorCheck(
                        "IPv6 WebRTC 保护",
                        "以下接口仍有公网 IPv6：" + leak.joinToString("、") { it.name },
                        CheckLevel.ERROR
                    )
                )
            }
            if (guard.nat66Ready) {
                checks.add(DoctorCheck("WAN NAT66", "已加载，原生 IPv6 直连与代理能力可用", CheckLevel.OK))
            } else {
                checks.add(
                    DoctorCheck(
                        "WAN NAT66",
                        "未加载，当前为仅 ULA 回退模式；国内 IPv6 字面量与纯 IPv6 入口暂不可用",
                        CheckLevel.WARN
                    )
                )
            }
        }

        when {
            clash == null -> checks.add(DoctorCheck("节点与 Clash API", "无法读取本机 Clash API", CheckLevel.WARN))
            clash.nodes.isEmpty() -> checks.add(DoctorCheck("节点与 Clash API", "已连接，但未发现可用节点", CheckLevel.WARN))
            else -> {
                val alive = clash.nodes.count { it.alive }
                val selected = statusSelectedChain(clash)
                val detail = buildString {
                    append("已连接 ").append(clash.version.ifBlank { "Honk" })
                    append("；节点 ").append(alive).append('/').append(clash.nodes.size).append(" 可用")
                    if (selected.isNotBlank()) append("；当前：").append(selected)
                }
                checks.add(
                    DoctorCheck(
                        "节点与 Clash API",
                        detail,
                        if (alive > 0) CheckLevel.OK else CheckLevel.WARN
                    )
                )
            }
        }

        return DoctorReport(
            checks = checks,
            versions = RuntimeVersions(
                appVersion = appVersion,
                coreVersion = coreVersion,
                boxctlVersion = boxctlVersion,
                source = source,
                activeInterface = activeInterface
            )
        )
    }

    fun statusSelectedChain(snapshot: ClashApi.Snapshot): String {
        val byName = snapshot.groups.associateBy { it.name }
        val main = byName["GLOBAL"]?.now ?: return ""
        val parts = mutableListOf<String>()
        var current = main
        parts.add(current)
        var guard = 0
        while (guard++ < 6) {
            val group = byName[current] ?: break
            val next = group.now
            if (next.isBlank() || next == current) break
            if (byName[next] == null) {
                parts.add(next)
                break
            }
            parts.add(next)
            current = next
        }
        return parts.joinToString(" → ")
    }

    private fun readRuntimeSource(context: Context): String {
        val file = File(context.filesDir, "runtime-staged/runtime-source.txt")
        return try {
            if (file.isFile) file.readText().trim() else "未找到导入来源记录"
        } catch (_: Exception) {
            "无法读取导入来源记录"
        }
    }
}
