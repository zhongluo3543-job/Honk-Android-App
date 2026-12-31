package com.honk.color

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Local snapshots of successfully saved configurations, kept for rollback. */
object ConfigHistory {
    private const val MAX_ITEMS = 12
    private const val DIR_NAME = "config-history"

    data class Entry(
        val name: String,
        val timestamp: Long,
        val sizeBytes: Long,
        val lines: Int
    )

    private fun dir(context: Context): File = File(context.filesDir, DIR_NAME).apply { mkdirs() }

    fun record(context: Context, content: String): Boolean {
        if (content.isBlank()) return false
        return try {
            val directory = dir(context)
            val stamp = System.currentTimeMillis()
            var file = File(directory, "v-$stamp.dae")
            var suffix = 1
            while (file.exists()) {
                file = File(directory, "v-$stamp-${suffix++}.dae")
            }
            file.writeText(content)
            prune(directory)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun prune(directory: File) {
        val files = directory.listFiles { f -> f.isFile && f.name.startsWith("v-") && f.name.endsWith(".dae") }
            ?.sortedByDescending { timestampOf(it.name) } ?: return
        files.drop(MAX_ITEMS).forEach { runCatching { it.delete() } }
    }

    fun list(context: Context): List<Entry> {
        val directory = dir(context)
        val files = directory.listFiles { f -> f.isFile && f.name.startsWith("v-") && f.name.endsWith(".dae") }
            ?: return emptyList()
        return files.mapNotNull { file ->
            val text = runCatching { file.readText() }.getOrNull() ?: return@mapNotNull null
            Entry(
                name = file.name,
                timestamp = timestampOf(file.name),
                sizeBytes = file.length(),
                lines = if (text.isEmpty()) 0 else text.count { it == '\n' } + 1
            )
        }.sortedByDescending { it.timestamp }
    }

    fun read(context: Context, name: String): String? {
        if (!NAME_PATTERN.matches(name)) return null
        val file = File(dir(context), name)
        if (!file.isFile) return null
        return runCatching { file.readText() }.getOrNull()
    }

    fun delete(context: Context, name: String): Boolean {
        if (!NAME_PATTERN.matches(name)) return false
        return runCatching { File(dir(context), name).delete() }.getOrDefault(false)
    }

    fun formatTime(timestamp: Long): String =
        SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault()).format(Date(timestamp))

    private fun timestampOf(name: String): Long =
        name.removePrefix("v-").substringBefore('-').removeSuffix(".dae").toLongOrNull() ?: 0L

    private val NAME_PATTERN = Regex("""v-[0-9]{10,20}(-[0-9]+)?\.dae""")
}

/** Line-based diff used for the save confirmation summary. */
object ConfigDiff {
    data class Line(val kind: Char, val text: String) // '+' added, '-' removed
    data class Summary(val added: Int, val removed: Int, val lines: List<Line>, val truncated: Boolean)

    fun summarize(old: String, new: String, maxLines: Int = 80): Summary {
        val a = old.replace("\r\n", "\n").split('\n')
        val b = new.replace("\r\n", "\n").split('\n')
        if (a.size.toLong() * b.size.toLong() > 4_000_000L) {
            return fallback(a, b, maxLines)
        }
        val n = a.size
        val m = b.size
        val dp = Array(n + 1) { IntArray(m + 1) }
        for (i in n - 1 downTo 0) {
            for (j in m - 1 downTo 0) {
                dp[i][j] = if (a[i] == b[j]) dp[i + 1][j + 1] + 1 else maxOf(dp[i + 1][j], dp[i][j + 1])
            }
        }
        val all = mutableListOf<Line>()
        var i = 0
        var j = 0
        while (i < n && j < m) {
            if (a[i] == b[j]) {
                i++
                j++
            } else if (dp[i + 1][j] >= dp[i][j + 1]) {
                all.add(Line('-', a[i++]))
            } else {
                all.add(Line('+', b[j++]))
            }
        }
        while (i < n) all.add(Line('-', a[i++]))
        while (j < m) all.add(Line('+', b[j++]))
        val added = all.count { it.kind == '+' }
        val removed = all.count { it.kind == '-' }
        return Summary(added, removed, all.take(maxLines), all.size > maxLines)
    }

    private fun fallback(a: List<String>, b: List<String>, maxLines: Int): Summary {
        val oldSet = a.toSet()
        val newSet = b.toSet()
        val lines = mutableListOf<Line>()
        a.filter { it !in newSet }.forEach { lines.add(Line('-', it)) }
        b.filter { it !in oldSet }.forEach { lines.add(Line('+', it)) }
        return Summary(
            added = lines.count { it.kind == '+' },
            removed = lines.count { it.kind == '-' },
            lines = lines.take(maxLines),
            truncated = lines.size > maxLines
        )
    }

    fun redact(line: String): String {
        val trimmed = line.trimStart()
        return when {
            trimmed.startsWith("secret", ignoreCase = true) && trimmed.contains(':') ->
                line.substringBefore(':') + ": '••••••'"
            else -> line.replace(Regex("""([a-zA-Z][a-zA-Z0-9+.-]*://)[^@\s'"]+@"""), "$1••••@")
        }
    }

    /** Replace sensitive values while preserving string length for editor rendering. */
    fun maskPreservingLength(text: String): String {
        val chars = text.toCharArray()
        // secret: 'value'
        Regex("""(?m)^([ \t]*secret[ \t]*:[ \t]*['"]?)([^'"\r\n#]*)""").findAll(text).forEach { m ->
            val start = m.groups[2]?.range?.first ?: return@forEach
            val end = m.groups[2]?.range?.last ?: return@forEach
            for (i in start..end) chars[i] = '•'
        }
        // scheme://userinfo@host
        Regex("""([a-zA-Z][a-zA-Z0-9+.-]*://)([^@\s'"]+)@""").findAll(text).forEach { m ->
            val start = m.groups[2]?.range?.first ?: return@forEach
            val end = m.groups[2]?.range?.last ?: return@forEach
            for (i in start..end) chars[i] = '•'
        }
        return String(chars)
    }
}
