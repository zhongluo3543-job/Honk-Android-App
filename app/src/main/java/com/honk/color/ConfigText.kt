package com.honk.color

/**
 * Configuration text helpers. The app normalizes only the text it owns and
 * compares active/edited sources after reload; it does not add or enforce
 * WebRTC routing policy.
 */
internal object ConfigText {
    private const val LEGACY_GUARD_BEGIN = "# BEGIN HONK_COLOR_WEBRTC_GUARD"
    private const val LEGACY_GUARD_END = "# END HONK_COLOR_WEBRTC_GUARD"

    private val LEGACY_WEBRTC_GROUP = """
        WebRTC {
          policy: select
          filter: name('direct', 'block')
          default: block
        }
    """.trimIndent()

    private val LEGACY_GUARD = Regex(
        "(?s)[\\t ]*${Regex.escape(LEGACY_GUARD_BEGIN)}.*?${Regex.escape(LEGACY_GUARD_END)}[^\\r\\n]*\\r?\\n?"
    )

    private val SECRET_LINE = Regex("^[\\t ]*secret[\\t ]*:.*$")
    private val AUTO_WAN_RUNTIME_EXTRA =
        Regex("^([\\t ]*wan_interface[\\t ]*:[\\t ]*['\"]?auto['\"]?)[ \\t]*,.*$")

    private data class Block(val start: Int, val open: Int, val close: Int)

    /** Content identity used after reload; ignore app-added secrets and boxctl's IPv6 WAN expansion. */
    fun comparable(content: String): String =
        content.replace("\r\n", "\n").replace('\r', '\n').split('\n')
            .filterNot { SECRET_LINE.matches(it) }
            .map { line -> AUTO_WAN_RUNTIME_EXTRA.replace(line) { it.groupValues[1] } }
            .joinToString("\n")
            .trimEnd() + "\n"

    /**
     * Removes only the guard and policy group previously injected by this app.
     * A customized WebRTC group or user-authored routing rules are left intact.
     */
    fun stripLegacyWebRtcGuard(content: String): String {
        var updated = removeLegacyRoutingGuard(content)
        updated = removeLegacyWebRtcGroup(updated)
        return updated
    }

    private fun removeLegacyRoutingGuard(content: String): String {
        val routing = findBlock(content, "routing", topLevelOnly = true) ?: return content
        val body = content.substring(routing.open + 1, routing.close)
        val cleaned = body.replace(LEGACY_GUARD, "")
        if (cleaned == body) return content
        return content.substring(0, routing.open + 1) + cleaned + content.substring(routing.close)
    }

    private fun removeLegacyWebRtcGroup(content: String): String {
        val group = findBlock(content, "group", topLevelOnly = true) ?: return content
        val webRtc = findBlock(content, "WebRTC", group.open + 1, group.close) ?: return content
        val existing = content.substring(webRtc.start, webRtc.close + 1)
        if (!matchesLegacyGroup(existing)) return content

        val entryEnd = lineEndAfter(content, webRtc.close + 1)
        val withoutEntry = content.removeRange(webRtc.start, entryEnd)
        val refreshed = findBlock(withoutEntry, "group", topLevelOnly = true) ?: return withoutEntry
        val groupBody = withoutEntry.substring(refreshed.open + 1, refreshed.close)
        if (groupBody.isNotBlank()) return withoutEntry

        val groupEnd = lineEndAfter(withoutEntry, refreshed.close + 1)
        var result = withoutEntry.removeRange(refreshed.start, groupEnd)
        if (result.startsWith("\r\n")) result = result.substring(2)
        else if (result.startsWith("\n")) result = result.substring(1)
        return result
    }

    private fun matchesLegacyGroup(block: String): Boolean {
        val normalized = block.replace("\r\n", "\n").replace('\r', '\n')
            .split('\n')
            .joinToString("\n") { it.trimEnd() }
            .trimIndent()
            .trim()
        return normalized == LEGACY_WEBRTC_GROUP
    }

    private fun lineEndAfter(content: String, from: Int): Int {
        var end = from
        while (end < content.length && (content[end] == ' ' || content[end] == '\t')) end++
        if (end < content.length && content[end] == '\r') end++
        if (end < content.length && content[end] == '\n') end++
        return end
    }

    /**
     * Finds a named DAE block and balances braces while ignoring quoted text/comments.
     * Top-level lookup is required for `group` and top-level `routing`: DNS also has
     * nested `routing { ... }` blocks.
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
