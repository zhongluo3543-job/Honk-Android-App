package com.honk.color

/**
 * Keeps the Android-facing configuration safe even when a user imports an old
 * or hand-written config.dae. The datapath still belongs to Honk Core; this
 * helper only makes sure the config handed to Core cannot silently omit the
 * WebRTC/STUN/TURN block that the Android runtime contract requires.
 */
internal object ConfigSecurity {
    private const val GUARD_BEGIN = "# BEGIN HONK_COLOR_WEBRTC_GUARD"
    private const val GUARD_END = "# END HONK_COLOR_WEBRTC_GUARD"

    private val WEBRTC_GROUP = """
        WebRTC {
          policy: select
          filter: name('direct', 'block')
          default: block
        }
    """.trimIndent()

    private const val WEBRTC_RULES = """  # BEGIN HONK_COLOR_WEBRTC_GUARD
  # Keep STUN/TURN and known WebRTC discovery endpoints off the physical WAN path.
  domain(suffix:stun.l.google.com, suffix:stun1.l.google.com, suffix:stun2.l.google.com, suffix:stun3.l.google.com, suffix:stun4.l.google.com, suffix:stun.cloudflare.com, suffix:stun.nextcloud.com, suffix:stun.syncthing.net) -> WebRTC
  l4proto(udp) && dport(3478, 3479, 3480, 3481, 5349, 5350, 10000, 19302, 19303, 19304, 19305, 19306, 19307, 19308, 19309) -> WebRTC
  l4proto(tcp) && dport(3478, 3479, 5349, 5350) -> WebRTC
  # END HONK_COLOR_WEBRTC_GUARD
"""

    private data class Block(val start: Int, val open: Int, val close: Int)

    private val SECRET_LINE = Regex("^[\\t ]*secret[\\t ]*:.*$")

    /**
     * Idempotently adds the deny-by-default WebRTC group and moves the compact
     * guard to the very top of routing. Placing it before broad direct/proxy
     * rules is essential: first-match routing would otherwise let a domain or
     * package rule shadow the WebRTC protection.
     */
    fun enforceWebRtcProtection(content: String): String {
        val routing = findBlock(content, "routing", topLevelOnly = true)
            ?: throw IllegalArgumentException("配置中未找到顶层 routing 区块，无法启用 WebRTC 防泄漏")

        var normalized = ensureWebRtcGroup(content, routing)
        val refreshedRouting = findBlock(normalized, "routing", topLevelOnly = true)
            ?: throw IllegalArgumentException("配置中的顶层 routing 区块无效")
        normalized = ensureWebRtcRules(normalized, refreshedRouting)

        check(hasDenyGroup(normalized)) { "WebRTC 策略组未配置为 block" }
        val finalRouting = findBlock(normalized, "routing", topLevelOnly = true)
            ?: throw IllegalArgumentException("配置中的顶层 routing 区块无效")
        val body = normalized.substring(finalRouting.open + 1, finalRouting.close)
        val fallback = Regex("(?m)^[\\t ]*fallback\\s*:").find(body)
            ?: throw IllegalArgumentException("routing 区块缺少 fallback，无法保证 WebRTC 规则有效")
        val beforeFallback = body.substring(0, fallback.range.first)
        check(hasRequiredRules(beforeFallback)) { "WebRTC 防泄漏规则不完整，可能被其他路由规则绕过" }
        return normalized
    }

    /** Returns true only when the active source starts with the canonical guard. */
    fun isProtected(content: String): Boolean {
        if (!hasDenyGroup(content)) return false
        val routing = findBlock(content, "routing", topLevelOnly = true) ?: return false
        val body = content.substring(routing.open + 1, routing.close)
        val fallback = Regex("(?m)^[\\t ]*fallback\\s*:").find(body) ?: return false
        val beforeFallback = body.substring(0, fallback.range.first)
        return beforeFallback.trimStart().startsWith(GUARD_BEGIN) && hasRequiredRules(beforeFallback)
    }

    /** Content identity used after reload; listener secrets are stripped in DB mode. */
    fun comparable(content: String): String =
        content.replace("\r\n", "\n").replace('\r', '\n').split('\n')
            .filterNot { SECRET_LINE.matches(it) }
            .joinToString("\n")
            .trimEnd() + "\n"

    private fun ensureWebRtcGroup(content: String, routing: Block): String {
        val group = findBlock(content, "group", topLevelOnly = true)
        if (group == null) {
            val insertAt = routing.start
            return content.substring(0, insertAt) +
                "group {\n${WEBRTC_GROUP.prependIndent("  ")}\n}\n\n" +
                content.substring(insertAt)
        }

        val existing = findBlock(content, "WebRTC", group.open + 1, group.close)
        val canonical = WEBRTC_GROUP.prependIndent("  ")
        if (existing == null) {
            val insertion = "\n$canonical"
            return content.substring(0, group.close) + insertion + content.substring(group.close)
        }

        // The security-sensitive group is also owned by the guard. Replacing it
        // prevents an old policy/urltest definition from silently bypassing block.
        return content.substring(0, existing.start) + canonical + content.substring(existing.close + 1)
    }

    private fun ensureWebRtcRules(content: String, routing: Block): String {
        var body = content.substring(routing.open + 1, routing.close)
        val existing = Regex(
            "(?s)[\\t ]*${Regex.escape(GUARD_BEGIN)}.*?${Regex.escape(GUARD_END)}[^\\r\\n]*\\r?\\n?"
        ).find(body)
        if (existing != null) {
            body = body.removeRange(existing.range)
        }
        // Always normalize to one canonical block at the beginning. Removing a
        // moved or hand-edited guard first keeps repeated saves idempotent.
        body = "\n" + WEBRTC_RULES + body.trimStart('\r', '\n')
        return content.substring(0, routing.open + 1) + body + content.substring(routing.close)
    }

    private fun hasDenyGroup(content: String): Boolean {
        val group = findBlock(content, "group", topLevelOnly = true) ?: return false
        val block = findBlock(content, "WebRTC", group.open + 1, group.close) ?: return false
        val body = content.substring(block.open + 1, block.close)
        return Regex("(?m)^[\\t ]*default[\\t ]*:[\\t ]*block[\\t ]*$").containsMatchIn(body)
    }

    private fun hasRequiredRules(content: String): Boolean =
        content.contains("l4proto(udp) && dport(3478") &&
            content.contains("l4proto(tcp) && dport(3478") &&
            content.contains("-> WebRTC")

    /**
     * Finds a named DAE block and balances braces while ignoring quoted text/comments.
     * Top-level lookup is required here: DNS also has nested `routing { ... }` blocks,
     * and injecting the guard into one of those would not protect the packet path.
     */
    private fun findBlock(
        content: String,
        name: String,
        from: Int = 0,
        limit: Int = content.length,
        topLevelOnly: Boolean = false
    ): Block? {
        val pattern = Regex("(?m)^[\\t ]*${Regex.escape(name)}[\\t ]*\\{")
        var searchFrom = from
        while (true) {
            val match = pattern.find(content, searchFrom) ?: return null
            if (match.range.first >= limit) return null
            if (topLevelOnly && braceDepthBefore(content, match.range.first) != 0) {
                searchFrom = match.range.last + 1
                continue
            }
            val open = content.indexOf('{', match.range.first)
            if (open < 0 || open >= limit) return null

            var depth = 0
            var quote: Char? = null
            var escaped = false
            var comment = false
            for (index in open until minOf(content.length, limit)) {
                val char = content[index]
                if (comment) {
                    if (char == '\n') comment = false
                    continue
                }
                if (quote != null) {
                    if (escaped) {
                        escaped = false
                    } else if (char == '\\') {
                        escaped = true
                    } else if (char == quote) {
                        quote = null
                    }
                    continue
                }
                if (char == '#') {
                    comment = true
                    continue
                }
                if (char == '\'' || char == '"') {
                    quote = char
                    continue
                }
                when (char) {
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) return Block(match.range.first, open, index)
                    }
                }
            }
            return null
        }
    }

    /** Brace depth at [index], ignoring comments, quotes and escaped characters. */
    private fun braceDepthBefore(content: String, index: Int): Int {
        var depth = 0
        var quote: Char? = null
        var escaped = false
        var comment = false
        for (position in 0 until index) {
            val char = content[position]
            if (comment) {
                if (char == '\n') comment = false
                continue
            }
            if (quote != null) {
                if (escaped) {
                    escaped = false
                } else if (char == '\\') {
                    escaped = true
                } else if (char == quote) {
                    quote = null
                }
                continue
            }
            when (char) {
                '#' -> comment = true
                '\'', '"' -> quote = char
                '{' -> depth++
                '}' -> if (depth > 0) depth--
            }
        }
        return depth
    }
}
