package com.honk.color

import java.net.Inet6Address
import java.net.InetAddress

data class GuardedInterface(
    val name: String,
    val ifindex: Int,
    val ula: String?,
    val hasPublicIpv6: Boolean,
    val proxyNdp: Boolean
)

data class Ipv6GuardStatus(
    val markerEnabled: Boolean,
    val interfaces: List<GuardedInterface>,
    val nat66ProgramsReady: Boolean,
    val nat66Links: List<String>,
    val readable: Boolean
) {
    val active: Boolean get() = markerEnabled && interfaces.isNotEmpty()
    val nat66Ready: Boolean get() = markerEnabled && nat66ProgramsReady && nat66Links.isNotEmpty()
    val safe: Boolean get() = !markerEnabled || (interfaces.isNotEmpty() && interfaces.none { it.hasPublicIpv6 })
}

/**
 * Reads and toggles the boxctl IPv6 WebRTC guard (ULA + optional WAN NAT66).
 * The marker is the documented switch; boxctl's monitor applies changes
 * within a few seconds while Core is running.
 */
object Ipv6Guard {
    private const val HOME = "/data/adb/honk-only"

    fun read(): Ipv6GuardStatus {
        val result = RootRuntime.runRoot(
            """
            H='$HOME'
            echo "MARKER=${'$'}([ -f "${'$'}H/run/ipv6-ula-guard" ] && echo 1 || echo 0)"
            echo "NAT66=${'$'}([ -e /sys/fs/bpf/nat66/nat6_ingress ] && [ -e /sys/fs/bpf/nat66/nat6_egress ] && echo 1 || echo 0)"
            echo "LINKS_BEGIN"
            ls /sys/fs/bpf/nat66 2>/dev/null | grep '^link_' || true
            echo "LINKS_END"
            echo "STATE_BEGIN"
            cat "${'$'}H/run/ipv6-ula.state" 2>/dev/null || true
            echo "STATE_END"
            echo "IF6_BEGIN"
            cat /proc/net/if_inet6 2>/dev/null || true
            echo "IF6_END"
            """.trimIndent()
        )
        return parse(result.output, result.ok)
    }

    internal fun parse(raw: String, ok: Boolean = true): Ipv6GuardStatus {
        var marker = false
        var nat66 = false
        val links = mutableListOf<String>()
        val stateLines = mutableListOf<String>()
        val if6Lines = mutableListOf<String>()
        var section = ""
        for (line in raw.lineSequence()) {
            val trimmed = line.trim()
            when (trimmed) {
                "LINKS_BEGIN" -> { section = "links"; continue }
                "LINKS_END" -> { section = ""; continue }
                "STATE_BEGIN" -> { section = "state"; continue }
                "STATE_END" -> { section = ""; continue }
                "IF6_BEGIN" -> { section = "if6"; continue }
                "IF6_END" -> { section = ""; continue }
            }
            when (section) {
                "links" -> if (trimmed.startsWith("link_")) links.add(trimmed)
                "state" -> if (trimmed.isNotEmpty()) stateLines.add(trimmed)
                "if6" -> if (trimmed.isNotEmpty()) if6Lines.add(trimmed)
                "" -> when {
                    trimmed.startsWith("MARKER=") -> marker = trimmed.endsWith("1")
                    trimmed.startsWith("NAT66=") -> nat66 = trimmed.endsWith("1")
                }
            }
        }
        // If the root call itself failed we still return a readable=false state.
        if (!ok && raw.isBlank()) {
            return Ipv6GuardStatus(false, emptyList(), false, emptyList(), false)
        }

        val globalByIf = mutableMapOf<String, MutableList<String>>()
        for (line in if6Lines) {
            val parts = line.split(Regex("\\s+"))
            if (parts.size < 6) continue
            val hex = parts[0]
            if (hex.length != 32) continue
            val scope = parts[3]
            if (scope != "00") continue
            val name = parts[5]
            val addr = hexToIpv6(hex) ?: continue
            globalByIf.getOrPut(name) { mutableListOf() }.add(addr)
        }

        val interfaces = mutableListOf<GuardedInterface>()
        for (line in stateLines) {
            val parts = line.split(Regex("\\s+"))
            if (parts.size < 4 || parts[0] != "guard") continue
            val name = parts[1]
            val ifindex = parts[2].toIntOrNull() ?: continue
            val addresses = parts.drop(4)
            val proxyNdp = addresses.any { it == "proxy=1" }
            val ula = globalByIf[name]?.firstOrNull { isUla(it) }
            val hasPublic = globalByIf[name]?.any { !isUla(it) } ?: false
            // Stale state entries for inactive interfaces have neither our ULA
            // nor a public address; hide them until they actually apply again.
            if (ula != null || hasPublic) {
                interfaces.add(
                    GuardedInterface(
                        name = name,
                        ifindex = ifindex,
                        ula = ula,
                        hasPublicIpv6 = hasPublic,
                        proxyNdp = proxyNdp
                    )
                )
            }
        }
        return Ipv6GuardStatus(
            markerEnabled = marker,
            interfaces = interfaces,
            nat66ProgramsReady = nat66,
            nat66Links = links,
            readable = true
        )
    }

    private fun isUla(addr: String): Boolean {
        val lower = addr.lowercase()
        return lower.startsWith("fc") || lower.startsWith("fd")
    }

    private fun hexToIpv6(hex: String): String? {
        for (c in hex) {
            if (c !in '0'..'9' && c !in 'a'..'f' && c !in 'A'..'F') return null
        }
        return try {
            val bytes = ByteArray(16)
            for (i in 0 until 16) {
                bytes[i] = hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
            }
            InetAddress.getByAddress(bytes).let { if (it is Inet6Address) it.hostAddress?.substringBefore('%') else null }
        } catch (_: Exception) {
            null
        }
    }

    fun setEnabled(enabled: Boolean): RootResult {
        val command = if (enabled) {
            "mkdir -p '$HOME/run' && touch '$HOME/run/ipv6-ula-guard' && chmod 600 '$HOME/run/ipv6-ula-guard'"
        } else {
            "rm -f '$HOME/run/ipv6-ula-guard'"
        }
        val result = RootRuntime.runRoot(command)
        return if (result.ok) {
            RootResult(
                0,
                if (enabled) "IPv6 保护已开启；boxctl 监控将在数秒内应用 ULA + NAT66"
                else "IPv6 保护已关闭；boxctl 监控将恢复公网 IPv6"
            )
        } else result
    }
}
