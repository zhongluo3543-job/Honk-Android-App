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
    private const val CORE_REPO = "Wcoom/honk-android"
    private const val CONTROL_REPO = "zhongluo3543-job/honk-android"
    private val required = listOf("honk-android-arm64", "boxctl", "boxbpf", "config.example.dae")
    private const val MAX_ENTRY_BYTES = 256L * 1024L * 1024L
    private const val MAX_TOTAL_BYTES = 512L * 1024L * 1024L

    fun importLatest(context: Context): String {
        // Wcoom is the sole source of honk-core. The Android Wi-Fi service
        // controller remains an App feature and uses this project's boxctl/boxbpf.
        val coreRelease = latestStableRelease(CORE_REPO, "Wcoom Core")
        val controlRelease = latestControlRelease(CONTROL_REPO)
        val coreTag = coreRelease.optString("tag_name")
        val controlTag = controlRelease.optString("tag_name")
        val coreAssets = releaseAssets(coreRelease)
        val controlAssets = releaseAssets(controlRelease)

        val urls = mapOf(
            "honk-android-arm64" to coreAssets["honk-android-arm64"],
            "config.example.dae" to coreAssets["config.example.dae"],
            "wcoom-SHA256SUMS.txt" to coreAssets["SHA256SUMS.txt"],
            "boxctl" to controlAssets["boxctl"],
            "boxbpf" to controlAssets["boxbpf"],
            "control-SHA256SUMS.txt" to controlAssets["SHA256SUMS.txt"]
        )
        val missing = urls.filterValues { it.isNullOrBlank() }.keys
        require(missing.isEmpty()) {
            "运行包缺少必要资产：${missing.joinToString()}（Core=$coreTag，服务控制=$controlTag）"
        }

        val staging = stagingDir(context)
        staging.deleteRecursively()
        staging.mkdirs()
        try {
            listOf("honk-android-arm64", "config.example.dae", "wcoom-SHA256SUMS.txt",
                "boxctl", "boxbpf", "control-SHA256SUMS.txt").forEach { name ->
                download(urls.getValue(name)!!, File(staging, name))
            }
            mergeChecksums(
                staging,
                mapOf(
                    File(staging, "wcoom-SHA256SUMS.txt") to
                        listOf("honk-android-arm64", "config.example.dae"),
                    File(staging, "control-SHA256SUMS.txt") to
                        listOf("boxctl", "boxbpf")
                ),
                required
            )
            verifyAndNormalize(staging)
            File(staging, "runtime-source.txt").writeText(
                "core_repository=$CORE_REPO\n" +
                    "core_release_tag=$coreTag\n" +
                    "service_control_repository=$CONTROL_REPO\n" +
                    "service_control_release_tag=$controlTag\n" +
                    "wifi_service_control=app_integrated_boxctl\n"
            )
            return "已导入 Wcoom Core $coreTag；Wi-Fi 服务控制组件 $controlTag 已适配"
        } catch (error: Exception) {
            staging.deleteRecursively()
            throw error
        }
    }

    /** Returns (Core tag, Wi-Fi control component tag) of the latest stable releases. */
    fun latestTags(): Pair<String, String> {
        val core = latestStableRelease(CORE_REPO, "Wcoom Core")
        val control = latestControlRelease(CONTROL_REPO)
        return core.optString("tag_name") to control.optString("tag_name")
    }

    private fun latestStableRelease(repository: String, label: String): JSONObject {
        val api = URL("https://api.github.com/repos/$repository/releases/latest")
        val connection = (api.openConnection() as HttpURLConnection).apply {
            connectTimeout = 20000
            readTimeout = 30000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "Honk-Color-Android")
        }
        return try {
            require(connection.responseCode in 200..299) {
                "获取$label Release 失败 HTTP ${connection.responseCode}"
            }
            connection.inputStream.bufferedReader().use { JSONObject(it.readText()) }.also { release ->
                require(!release.optBoolean("draft") && !release.optBoolean("prerelease")) {
                    "$label 不是稳定正式版本"
                }
                require(release.optString("tag_name").isNotBlank()) { "$label 缺少版本标签" }
            }
        } finally {
            connection.disconnect()
        }
    }

    /**
     * Service-control binaries are published independently from the Core.
     * Select only boxproxy-v* releases so a newer Wcoom/Core release cannot
     * accidentally make the App import an older control-component build.
     */
    private fun latestControlRelease(repository: String): JSONObject {
        val api = URL("https://api.github.com/repos/$repository/releases?per_page=100")
        val connection = (api.openConnection() as HttpURLConnection).apply {
            connectTimeout = 20000
            readTimeout = 30000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "Honk-Color-Android")
        }
        return try {
            require(connection.responseCode in 200..299) {
                "获取 Wi-Fi 服务控制组件 Release 失败 HTTP ${connection.responseCode}"
            }
            val releases = connection.inputStream.bufferedReader().use { org.json.JSONArray(it.readText()) }
            var selected: JSONObject? = null
            for (index in 0 until releases.length()) {
                val release = releases.getJSONObject(index)
                if (release.optBoolean("draft") || release.optBoolean("prerelease")) continue
                if (!release.optString("tag_name").startsWith("boxproxy-v")) continue
                val assets = releaseAssets(release)
                if (listOf("boxctl", "boxbpf", "SHA256SUMS.txt").all { !assets[it].isNullOrBlank() }) {
                    selected = release
                    break
                }
            }
            selected ?: throw IllegalStateException(
                "未找到包含 boxctl、boxbpf 和 SHA256SUMS.txt 的正式 boxproxy Release"
            )
        } finally {
            connection.disconnect()
        }
    }

    private fun releaseAssets(release: JSONObject): Map<String, String> {
        val assets = release.getJSONArray("assets")
        val urls = mutableMapOf<String, String>()
        for (i in 0 until assets.length()) {
            val item = assets.getJSONObject(i)
            urls[item.optString("name")] = item.optString("browser_download_url")
        }
        return urls
    }

    private fun mergeChecksums(
        staging: File,
        manifests: Map<File, List<String>>,
        names: List<String>
    ) {
        val hashes = mutableMapOf<String, String>()
        manifests.forEach { (manifest, allowedNames) ->
            require(manifest.isFile) { "缺少校验文件：${manifest.name}" }
            val allowed = allowedNames.toSet()
            manifest.readLines().forEach { line ->
                val match = Regex("^([0-9a-fA-F]{64})\\s+\\*?(.+)$").find(line.trim())
                if (match != null) {
                    val name = match.groupValues[2].trim().removePrefix("./")
                    if (name in allowed) {
                        hashes[name] = match.groupValues[1].lowercase()
                    }
                }
            }
        }
        val missing = names.filter { hashes[it].isNullOrBlank() }
        require(missing.isEmpty()) { "对应来源的 SHA256SUMS 未包含：${missing.joinToString()}" }
        File(staging, "SHA256SUMS.txt").writeText(
            names.joinToString("\n", postfix = "\n") { "${hashes.getValue(it)}  $it" }
        )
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
            "core_repository=$CORE_REPO\ncore_release_tag=imported\n"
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
