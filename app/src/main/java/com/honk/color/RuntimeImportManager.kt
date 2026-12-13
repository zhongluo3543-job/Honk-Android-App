package com.honk.color

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.ZipInputStream

/**
 * Imports a complete Core runtime bundle into app-private storage.
 * A local ZIP must contain honk-android-arm64, boxctl, boxbpf,
 * config.example.dae and SHA256SUMS.txt at its root.
 */
object RuntimeImportManager {
    private const val REPO = "zhongluo3543-job/honk-android"
    private val required = listOf("honk-android-arm64", "boxctl", "boxbpf", "config.example.dae")
    private const val MAX_ENTRY_BYTES = 256L * 1024L * 1024L
    private const val MAX_TOTAL_BYTES = 512L * 1024L * 1024L

    fun importLatest(context: Context): String {
        val api = URL("https://api.github.com/repos/$REPO/releases/latest")
        val connection = (api.openConnection() as HttpURLConnection).apply {
            connectTimeout = 20000
            readTimeout = 30000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "Honk-Color-Android")
        }
        val release = try {
            require(connection.responseCode in 200..299) { "获取 Core Release 失败 HTTP ${connection.responseCode}" }
            connection.inputStream.bufferedReader().use { JSONObject(it.readText()) }
        } finally {
            connection.disconnect()
        }
        require(!release.optBoolean("draft") && !release.optBoolean("prerelease")) {
            "最新 Core Release 不是稳定正式版本"
        }
        val tag = release.optString("tag_name")
        require(tag.isNotBlank()) { "Core Release 缺少版本标签" }
        val assets = release.getJSONArray("assets")
        val urls = mutableMapOf<String, String>()
        for (i in 0 until assets.length()) {
            val item = assets.getJSONObject(i)
            urls[item.optString("name")] = item.optString("browser_download_url")
        }
        val names = required + "SHA256SUMS.txt"
        val missing = names.filter { urls[it].isNullOrBlank() }
        require(missing.isEmpty()) { "Core Release 缺少文件：${missing.joinToString()}" }

        val staging = stagingDir(context)
        staging.deleteRecursively()
        staging.mkdirs()
        try {
            names.forEach { name -> download(urls.getValue(name), File(staging, name)) }
            verifyAndNormalize(staging)
            File(staging, "runtime-source.txt").writeText("repository=$REPO\nrelease_tag=$tag\n")
            return "已下载并校验 Core $tag"
        } catch (error: Exception) {
            staging.deleteRecursively()
            throw error
        }
    }

    fun importLocalZip(context: Context, input: java.io.InputStream): String {
        val staging = stagingDir(context)
        staging.deleteRecursively()
        staging.mkdirs()
        try {
            ZipInputStream(input).use { zip ->
                val seen = mutableSetOf<String>()
                var totalBytes = 0L
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (entry.isDirectory) {
                        zip.closeEntry()
                        continue
                    }
                    val name = entry.name.substringAfterLast('/')
                    require(name in (required + "SHA256SUMS.txt")) {
                        "压缩包包含不支持的文件：$name"
                    }
                    require(seen.add(name)) { "压缩包重复包含文件：$name" }
                    val target = File(staging, name)
                    var entryBytes = 0L
                    target.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val count = zip.read(buffer)
                            if (count < 0) break
                            entryBytes += count
                            totalBytes += count
                            require(entryBytes <= MAX_ENTRY_BYTES) { "压缩包单个文件超过 256 MB：$name" }
                            require(totalBytes <= MAX_TOTAL_BYTES) { "压缩包解压总量超过 512 MB" }
                            output.write(buffer, 0, count)
                        }
                    }
                    zip.closeEntry()
                }
            }
            verifyAndNormalize(staging)
            File(staging, "runtime-source.txt").writeText("source=local_zip\n")
            return "本地 Core 运行包校验通过"
        } catch (error: Exception) {
            staging.deleteRecursively()
            throw error
        }
    }

    fun hasStagedRuntime(context: Context): Boolean {
        val dir = stagingDir(context)
        return required.all { File(dir, it).isFile && File(dir, it).length() > 0L } &&
            File(dir, "SHA256SUMS.txt").isFile
    }

    private fun stagingDir(context: Context) = File(context.filesDir, "runtime-staged")

    private fun download(address: String, destination: File) {
        val connection = (URL(address).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20000
            readTimeout = 120000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Honk-Color-Android")
        }
        try {
            require(connection.responseCode in 200..299) { "下载失败 HTTP ${connection.responseCode}" }
            val declaredLength = connection.contentLengthLong
            require(declaredLength <= MAX_ENTRY_BYTES) { "下载文件超过 256 MB：${destination.name}" }
            var downloaded = 0L
            connection.inputStream.use { input ->
                destination.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        downloaded += count
                        require(downloaded <= MAX_ENTRY_BYTES) { "下载文件超过 256 MB：${destination.name}" }
                        output.write(buffer, 0, count)
                    }
                }
            }
            require(destination.length() > 0L) { "下载文件为空：${destination.name}" }
        } finally {
            connection.disconnect()
        }
    }

    private fun verifyAndNormalize(dir: File) {
        val manifest = File(dir, "SHA256SUMS.txt")
        require(manifest.isFile) { "缺少 SHA256SUMS.txt" }
        val expected = mutableMapOf<String, String>()
        manifest.readLines().forEach { line ->
            val match = Regex("^([0-9a-fA-F]{64})\\s+\\*?(.+)$").find(line.trim())
            if (match != null) expected[match.groupValues[2].trim()] = match.groupValues[1].lowercase()
        }
        required.forEach { name ->
            val file = File(dir, name)
            require(file.isFile && file.length() > 0L) { "运行包缺少文件：$name" }
            val expectedHash = expected[name] ?: error("SHA256SUMS.txt 未包含 $name")
            require(sha256(file) == expectedHash) { "$name SHA-256 校验失败" }
        }
        val core = File(dir, "honk-android-arm64")
        val boxctl = File(dir, "boxctl")
        val boxbpf = File(dir, "boxbpf")
        listOf(core, boxctl, boxbpf).forEach { file ->
            val bytes = ByteArray(20)
            file.inputStream().use { input ->
                var offset = 0
                while (offset < bytes.size) {
                    val count = input.read(bytes, offset, bytes.size - offset)
                    if (count < 0) break
                    offset += count
                }
            }
            require(bytes.size == 20 && bytes[0] == 0x7f.toByte() &&
                bytes[1] == 'E'.code.toByte() && bytes[2] == 'L'.code.toByte() &&
                bytes[3] == 'F'.code.toByte() && bytes[4] == 2.toByte() &&
                bytes[5] == 1.toByte()) { "${file.name} 不是 ELF64 little-endian 文件" }
            val machine = (bytes[18].toInt() and 0xff) or ((bytes[19].toInt() and 0xff) shl 8)
            require(machine == 183) { "${file.name} 不是 ARM64/AArch64 二进制" }
        }
        File(dir, "honk-core").delete()
        require(core.renameTo(File(dir, "honk-core"))) { "无法准备 honk-core" }
        File(dir, "runtime-manifest.txt").writeText(
            "core_repository=$REPO\ncore_release_tag=imported\n"
        )
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
