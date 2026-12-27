package com.honk.color

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
import java.security.SecureRandom
import java.util.UUID

data class RootResult(val code: Int, val output: String) {
    val ok: Boolean get() = code == 0
}

/**
 * boxctl is the single owner of the Honk process, PID file and routing rules.
 * The app never forks honk-core directly and never creates a second daemon.
 */
object RootRuntime {
    private const val HOME = "/data/adb/honk-only"
    private const val BIN = HOME + "/bin"
    private const val CONFIG = HOME + "/config.dae"
    private const val CORE = BIN + "/honk-core"
    private const val CORE_ENTRY = BIN + "/honk"
    private const val BOXCTL = BIN + "/boxctl"
    private const val DATA_DIR = HOME + "/honk/data"
    private const val BOOT_SERVICE = "/data/adb/service.d/90-honk-only.sh"
    private const val CONFIG_IMPORT_PENDING = HOME + "/run/config-import-pending"
    private const val CONFIG_STORE_KIND = HOME + "/run/config-store-kind"
    private const val MAX_START_API_ATTEMPTS = 20

    @Volatile private var appContext: Context? = null

    private data class NativeApiReply(
        val code: Int,
        val body: String,
        val location: String?
    )

    fun attach(context: Context) {
        appContext = context.applicationContext
    }

    fun installRuntime(): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val runtimeDir = File(context.filesDir, "runtime-staged")
        val core = File(runtimeDir, "honk-core")
        val boxctl = File(runtimeDir, "boxctl")
        val boxbpf = File(runtimeDir, "boxbpf")
        val config = File(runtimeDir, "config.example.dae")
        val normalizedTemplate = File(context.cacheDir, "config.example.normalized.dae")
        val stagedReady = listOf(core, boxctl, boxbpf, config).all { it.isFile && it.length() > 0L }

        if (!stagedReady) {
            // Migration path: an older installation may already have a complete
            // root runtime even though this shell APK has no private staged copy.
            val existing = root(
                """
                set -eu
                test -s '$CORE' || { echo '尚未导入 Core 运行包'; exit 1; }
                test -x '$BOXCTL' || { echo '现有运行环境缺少 boxctl'; exit 1; }
                test -x '$BIN/boxbpf' || { echo '现有运行环境缺少 boxbpf'; exit 1; }
                ln -sfn honk-core '$CORE_ENTRY'
                echo '检测到已有 Core 运行环境，保留现有二进制与配置'
                """.trimIndent()
            )
            if (!existing.ok) {
                return RootResult(
                    1,
                    "尚未导入 Core 运行文件。请在配置页选择“在线导入”或“本地导入”。\n" +
                        existing.output
                )
            }
            val setup = finishRuntimeSetup(context)
            if (!setup.ok) return setup
            return RootResult(0, listOf(existing.output, setup.output).filter { it.isNotBlank() }.joinToString("\n"))
        }

        try {
            val template = normalizeConfigContent(config.readText())
                ?: throw IllegalStateException("config.example.dae 中未找到 global.data_dir")
            // Keep the checksum-verified imported bundle immutable.
            normalizedTemplate.writeText(template)
        } catch (error: Exception) {
            return RootResult(1, "Core 运行文件不可用：" + (error.message ?: "unknown"))
        }

        val script = """
            set -eu
            mkdir -p '$HOME/bin' '$HOME/run' '$HOME/honk/data'
            chmod 0700 '$HOME' '$HOME/run' '$HOME/honk' '$HOME/honk/data'
            chmod 0755 '$HOME/bin'
            install_atomic() {
              src="${'$'}1"
              dst="${'$'}2"
              tmp="${'$'}dst.new.${'$'}${'$'}"
              cp "${'$'}src" "${'$'}tmp"
              chmod 0755 "${'$'}tmp"
              mv -f "${'$'}tmp" "${'$'}dst"
            }
            install_atomic ${q(core.absolutePath)} '$BIN/honk-core'
            install_atomic ${q(boxctl.absolutePath)} '$BIN/boxctl'
            install_atomic ${q(boxbpf.absolutePath)} '$BIN/boxbpf'
            # boxctl validates /proc process identity as "honk"; launch through this alias.
            ln -sfn honk-core '$BIN/honk'
            if [ ! -s '$HOME/config.dae' ]; then
              cp ${q(normalizedTemplate.absolutePath)} '$HOME/config.dae.new'
              chmod 0600 '$HOME/config.dae.new'
              mv -f '$HOME/config.dae.new' '$HOME/config.dae'
            fi

            # boxctl monitor resolves config_name under $HOME/honk/, while the app
            # keeps the canonical editable file at $HOME/config.dae.
            if [ -e '$HOME/honk/config.dae' ] && [ ! -L '$HOME/honk/config.dae' ]; then
              cp -p '$HOME/honk/config.dae' '$HOME/honk/config.dae.legacy.bak'
            fi
            ln -sfn ../config.dae '$HOME/honk/config.dae'
            printf '%s\n' 'Honk 运行文件已部署；monitor 配置路径已对齐'
        """.trimIndent()
        val deployed = root(script)
        if (!deployed.ok) return deployed
        val setup = finishRuntimeSetup(context)
        if (!setup.ok) return setup
        return RootResult(0, listOf(deployed.output, setup.output).filter { it.isNotBlank() }.joinToString("\n"))
    }

    private fun finishRuntimeSetup(context: Context): RootResult {
        val dataDirMigration = normalizeDataDir()
        if (!dataDirMigration.ok) return dataDirMigration
        val database = DatabaseBootstrap.ensure(context, HOME, BIN)
        if (!database.ok) return database
        val bootService = installBootService()
        if (!bootService.ok) return bootService
        // Installing or opening the shell must never start, stop, or restart Core.
        return RootResult(
            0,
            listOf(
                dataDirMigration.output,
                database.output,
                bootService.output,
                "应用初始化未启动 Honk Core，也未触发 Wi-Fi 自动规则"
            ).filter { it.isNotBlank() }.joinToString("\n")
        )
    }

    private fun normalizeDataDir(): RootResult {
        val configPath = q(CONFIG)
        val temporaryPath = q("$CONFIG.data-dir.new")
        val dataDir = DATA_DIR
        return root(
            """
            set -eu
            grep -Eq '^[[:space:]]*data_dir[[:space:]]*:' $configPath || { echo 'config.dae 中未找到 global.data_dir'; exit 1; }
            sed -E 's#^([[:space:]]*data_dir:[[:space:]]*).*#\1"$dataDir"#' $configPath > $temporaryPath
            chmod 0600 $temporaryPath
            mv -f $temporaryPath $configPath
            echo 'global.data_dir 已与 boxctl 运行目录统一'
            """.trimIndent()
        )
    }

    private fun installBootService(): RootResult = root(
        """
        set -eu
        mkdir -p /data/adb/service.d
        cat > '$BOOT_SERVICE.new' <<'HONK_BOOT_EOF'
        #!/system/bin/sh
        until getprop sys.boot_completed | grep -qx '1'; do sleep 2; done
        sleep 2
        mkdir -p /data/adb/honk-only/run
        /data/adb/honk-only/bin/boxctl --home /data/adb/honk-only --core honk --bin-path /data/adb/honk-only/bin/honk --config /data/adb/honk-only/config.dae boot >> /data/adb/honk-only/run/boot.log 2>&1
        HONK_BOOT_EOF
        chmod 0755 '$BOOT_SERVICE.new'
        mv -f '$BOOT_SERVICE.new' '$BOOT_SERVICE'
        echo '已安装开机自动服务控制入口'
        """.trimIndent()
    )

    fun status(): RootResult {
        val result = root(
            """
            set -e
            '$BOXCTL' --home '$HOME' --core honk --bin-path '$CORE_ENTRY' --config '$CONFIG' service status
            '$BOXCTL' --home '$HOME' monitor status
            dumpsys wifi 2>/dev/null | grep -m 2 -E 'SSID:|BSSID:' | sed 's/^/Wi-Fi: /' || true
            """.trimIndent()
        )
        if (!result.ok) return result
        val cleanOutput = result.output.lineSequence().map { line ->
            line.replace(Regex(",\\s*TUN\\s*[^,]*"), "")
                .replace(Regex(",\\s*Fake-IP IPv[46][^,]*"), "")
                .replace(Regex(",\\s*Mihomo[^,]*"), "")
                .replace(Regex(",\\s*Sing-box[^,]*"), "")
                .trim()
        }.filter { it.isNotBlank() }.joinToString("\n")
        val health = if (cleanOutput.contains("HONK_CORE_STATE=RUNNING")) {
            nativeApiHealth()
        } else {
            "Native API：Core 未运行"
        }
        return result.copy(
            output = listOf(cleanOutput, health).filter { it.isNotBlank() }.joinToString("\n")
        )
    }

    /** Upgrade an existing installation's config before boxctl starts Core. */
    private fun persistNativeApiAuthConfig(): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val current = readConfig()
        if (!current.ok) return current
        val normalized = normalizeConfigContent(current.output)
            ?: return RootResult(1, "配置中未找到 global.data_dir，无法配置 Native API 认证")
        if (normalized == current.output) return RootResult(0, "Native API 认证配置已是最新")
        val staged = File(context.cacheDir, "config.native-api-auth.dae")
        return try {
            staged.writeText(normalized)
            root(
                """
                set -eu
                cp '$CONFIG' '$CONFIG.native-api-auth.bak'
                cp ${q(staged.absolutePath)} '$CONFIG.native-api-auth.new'
                chmod 0600 '$CONFIG.native-api-auth.new'
                mv -f '$CONFIG.native-api-auth.new' '$CONFIG'
                echo '已为现有配置启用 Native API Bearer 认证'
                """.trimIndent()
            )
        } catch (error: Exception) {
            RootResult(1, "更新 Native API 认证配置失败：" + (error.message ?: "unknown"))
        }
    }

    fun start(): RootResult {
        val authConfig = persistNativeApiAuthConfig()
        if (!authConfig.ok) return authConfig
        val started = startCore()
        if (!started.ok) return started

        val storeKind = awaitNativeApiStoreKind(MAX_START_API_ATTEMPTS)
        val pending = root("test -f '$CONFIG_IMPORT_PENDING'")
        if (storeKind == null) {
            if (pending.ok) {
                return RootResult(
                    1,
                    "Core 已启动，但存在待导入配置且 Native API 未就绪；请检查 Core 日志。\n${started.output}"
                )
            }
            // Do not turn a successful process start into a failure on a Core
            // build that does not expose x-honk.store yet; save still requires
            // a verified active configuration before reporting success.
            return RootResult(
                0,
                started.output + "\nNative API 暂不可读；尚未确认活动配置，请在状态页检查。"
            )
        }
        val remembered = rememberStoreKind(storeKind)
        if (!remembered.ok) {
            return RootResult(1, "Core 已启动，但无法记录配置存储模式：${remembered.output}")
        }

        if (storeKind == "file") {
            if (pending.ok) {
                val cleared = root("rm -f '$CONFIG_IMPORT_PENDING'")
                if (!cleared.ok) return RootResult(1, "已确认文件配置模式，但清理待导入标记失败：${cleared.output}")
            }
            return started
        }

        // DB mode ignores config.dae on startup. Import not only when a marker
        // exists, but also when the stopped file or app normalization differs
        // from the DB's active source tree.
        val currentConfig = readConfig()
        val activeContent = activeSourceContent()
        val fileDiffers = currentConfig.ok && activeContent != null &&
            ConfigSecurity.comparable(currentConfig.output) != ConfigSecurity.comparable(activeContent)
        if (!pending.ok && !fileDiffers) {
            if (activeContent == null) {
                return RootResult(
                    0,
                    started.output + "\n无法读取 Core 活动配置内容，未执行额外导入；可在配置页再次保存以强制核验。"
                )
            }
            return started
        }
        if (pending.ok && activeContent != null && !fileDiffers) {
            val cleared = root("rm -f '$CONFIG_IMPORT_PENDING'")
            if (!cleared.ok) return RootResult(1, "活动配置已一致，但清理待导入标记失败：${cleared.output}")
            return started
        }

        val marker = root("mkdir -p '$HOME/run' && : > '$CONFIG_IMPORT_PENDING'")
        if (!marker.ok) return RootResult(1, "无法创建待导入标记，未导入配置：${marker.output}")
        val imported = importDatabaseConfig()
        if (!imported.ok) {
            return RootResult(1, "Core 已启动，但待导入配置未能应用；待导入标记已保留。\n${imported.output}")
        }
        val revision = awaitDatabaseActiveRevision()
            ?: return RootResult(1, "配置导入已完成，但无法读取活动 revision；待导入标记已保留。")
        val restarted = restartCore()
        if (!restarted.ok) {
            return RootResult(1, "配置已写入数据库 revision $revision，但重启加载未完成；待导入标记已保留。\n${restarted.output}")
        }
        val verified = verifyDatabaseRevision(revision)
        if (!verified.ok) return verified
        val activeVerified = if (currentConfig.ok) {
            verifyActiveConfig("db", currentConfig.output)
        } else {
            verifyActiveConfig("db")
        }
        if (!activeVerified.ok) {
            return RootResult(1, "配置已导入数据库，但活动配置核验失败；待导入标记已保留。\n${activeVerified.output}")
        }
        val cleared = root("rm -f '$CONFIG_IMPORT_PENDING'")
        if (!cleared.ok) return RootResult(1, "配置已应用，但清理待导入标记失败：${cleared.output}")
        return RootResult(
            0,
            listOf(
                "启动时检测到配置差异或待导入标记，已自动导入数据库并完成重启",
                "活动 revision：$revision",
                activeVerified.output,
                started.output,
                imported.output,
                restarted.output
            ).filter { it.isNotBlank() }.joinToString("\n")
        )
    }

    private fun startCore(): RootResult {
        val wifiRead = appContext?.let { DatabaseBootstrap.readWifiSettings(it, HOME) }
        if (wifiRead != null && !wifiRead.first.ok) {
            return RootResult(1, "读取 Wi-Fi 自动控制设置失败，拒绝以错误模式启动 Core：${wifiRead.first.output}")
        }
        val controlEnabled = wifiRead?.second?.enabled ?: false
        val startCommand = if (controlEnabled) {
            "'$BOXCTL' --home '$HOME' --core honk --bin-path '$BIN/honk' --config '$CONFIG' up ebpf && " +
                "'$BOXCTL' --home '$HOME' --core honk --bin-path '$BIN/honk' --config '$CONFIG' monitor"
        } else {
            "'$BOXCTL' --home '$HOME' --core honk --bin-path '$BIN/honk' --config '$CONFIG' boot"
        }
        return root(
            """
            test -x '$BIN/boxctl' || { echo 'boxctl 未安装，请重新打开应用部署运行文件'; exit 1; }
            test -x '$BIN/honk-core' || { echo 'honk-core 未安装'; exit 1; }
            test -x '$BIN/boxbpf' || { echo 'boxbpf 未安装，请重新打开应用部署运行文件'; exit 1; }
            test -s '$HOME/config.dae' || { echo '缺少 config.dae'; exit 1; }
            if awk '!/^[[:space:]]*#/ { sub(/[[:space:]]+#.*/, ""); print }' '$HOME/config.dae' | grep -Eiq 'your-password|your-subscription-url|00000000-0000-0000-0000-000000000000|@(hk|tw|sg|jp|us|cdn)[.]example[.]com'; then
              echo '当前仍是示例配置，请先在配置页替换示例节点或订阅信息'
              exit 2
            fi
            $startCommand
            """.trimIndent()
        )
    }

    private fun restartCore(): RootResult {
        val stopped = stop()
        if (!stopped.ok) return RootResult(stopped.code, "重启失败：停止现有服务失败\n${stopped.output}")
        val started = startCore()
        return RootResult(
            started.code,
            listOf("已停止旧 Core", started.output).filter { it.isNotBlank() }.joinToString("\n")
        )
    }

    fun restart(): RootResult {
        val stopped = stop()
        if (!stopped.ok) return RootResult(stopped.code, "重启失败：停止现有服务失败\n${stopped.output}")
        val started = start()
        return RootResult(
            started.code,
            listOf("已停止现有服务", started.output).filter { it.isNotBlank() }.joinToString("\n")
        )
    }

    fun stop(): RootResult = root(
        "$BOXCTL --home $HOME --core honk --bin-path $CORE_ENTRY --config $CONFIG down"
    )

    /** The canonical file is the source of truth in Honk file-backed mode. */
    fun readConfig(): RootResult =
        root("if [ -f '$CONFIG' ]; then cat '$CONFIG'; else echo '配置文件不存在'; exit 1; fi")

    /** A stable per-install bearer credential shared by the Core config and API client. */
    private fun nativeApiSecret(): String {
        val context = appContext ?: throw IllegalStateException("应用运行环境尚未初始化")
        val preferences = context.getSharedPreferences("native_api_auth", Context.MODE_PRIVATE)
        val existing = preferences.getString("secret", null)
        if (!existing.isNullOrBlank()) return existing
        val bytes = ByteArray(32)
        SecureRandom().nextBytes(bytes)
        val generated = bytes.joinToString("") { "%02x".format(it) }
        check(preferences.edit().putString("secret", generated).commit()) {
            "无法持久保存 Native API 认证密钥"
        }
        return generated
    }

    private fun nativeApiRequest(
        method: String,
        path: String,
        body: String? = null,
        headers: Map<String, String> = emptyMap(),
        connectTimeoutMs: Int = 5000,
        readTimeoutMs: Int = 10000
    ): NativeApiReply {
        var connection: HttpURLConnection? = null
        return try {
            val conn = (URL("http://127.0.0.1:9527$path").openConnection(Proxy.NO_PROXY) as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                useCaches = false
                setRequestProperty("Authorization", "Bearer ${nativeApiSecret()}")
                setRequestProperty("Accept", "application/json")
                headers.forEach { (name, value) -> setRequestProperty(name, value) }
                if (body != null) {
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                }
            }
            connection = conn
            if (body != null) {
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val responseBody = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            NativeApiReply(code, responseBody, conn.getHeaderField("Location"))
        } catch (error: Exception) {
            NativeApiReply(0, error.message ?: "Native API 连接失败", null)
        } finally {
            connection?.disconnect()
        }
    }

    private fun nativeApiStoreKind(): String? {
        val response = nativeApiRequest("GET", "/api/v1/config")
        if (response.code != 200) return null
        return runCatching {
            JSONObject(response.body).optJSONObject("x-honk")
                ?.optJSONObject("store")?.optString("kind")
        }.getOrNull()?.takeIf { it == "db" || it == "file" }
    }

    private fun nativeApiHealth(): String {
        val config = nativeApiRequest(
            "GET", "/api/v1/config", connectTimeoutMs = 800, readTimeoutMs = 1500
        )
        if (config.code != 200) return "Native API：未连接"
        val configJson = runCatching { JSONObject(config.body) }.getOrNull()
            ?: return "Native API：返回无效"
        val xHonk = configJson.optJSONObject("x-honk")
        val store = xHonk?.optJSONObject("store")?.optString("kind").orEmpty()
        val generation = configJson.optString("generation_id").takeIf { it.isNotBlank() }
        val datapath = nativeApiRequest(
            "GET", "/api/v1/datapath", connectTimeoutMs = 800, readTimeoutMs = 1500
        )
        val datapathJson = runCatching { JSONObject(datapath.body) }.getOrNull()
        val state = datapathJson?.optString("state").orEmpty()
        val ebpf = datapathJson?.optJSONObject("ebpf")
        val hooks = ebpf?.optString("hooks").orEmpty()
        val health = ebpf?.optString("health").orEmpty()
        val routing = datapathJson?.optJSONObject("x-honk")
            ?.optJSONObject("routing")?.optString("state").orEmpty()
        val activeContent = mainSourceContent(configJson)
        val webRtcGuard = when {
            activeContent.isBlank() -> "未知"
            ConfigSecurity.isProtected(activeContent) -> "已加载"
            else -> "缺失"
        }
        return listOfNotNull(
            "Native API：已连接",
            store.takeIf { it.isNotBlank() }?.let { "配置存储=$it" },
            generation?.let { "generation=$it" },
            "WebRTC 守卫=$webRtcGuard",
            listOf(state, hooks, health).filter { it.isNotBlank() }
                .distinct().joinToString("/").takeIf { it.isNotBlank() }?.let { "datapath=$it" },
            routing.takeIf { it.isNotBlank() }?.let { "routing=$it" }
        ).joinToString("，")
    }

    private fun mainSourceContent(configJson: JSONObject): String {
        val sources = configJson.optJSONArray("sources") ?: return ""
        var fallback = ""
        for (index in 0 until sources.length()) {
            val source = sources.optJSONObject(index) ?: continue
            val content = source.optString("content")
            if (source.optString("kind") == "main") return content
            if (index == 0) fallback = content
        }
        return fallback
    }

    private fun activeSourceContent(): String? {
        val response = nativeApiRequest("GET", "/api/v1/config")
        if (response.code != 200) return null
        val json = runCatching { JSONObject(response.body) }.getOrNull() ?: return null
        return mainSourceContent(json).takeIf { it.isNotBlank() }
    }

    private fun persistedStoreKind(): String? =
        root("cat '$CONFIG_STORE_KIND' 2>/dev/null").output.trim()
            .takeIf { it == "db" || it == "file" }

    private fun rememberStoreKind(kind: String): RootResult = root(
        "mkdir -p '$HOME/run' && printf '%s\\n' '$kind' > '$CONFIG_STORE_KIND'"
    )

    private fun awaitNativeApiStoreKind(attempts: Int = MAX_START_API_ATTEMPTS): String? {
        repeat(attempts.coerceAtLeast(1)) {
            val kind = nativeApiStoreKind()
            if (kind != null) return kind
            Thread.sleep(500)
        }
        return null
    }

    private fun databaseActiveRevision(): String? {
        val response = nativeApiRequest("GET", "/api/v1/x-honk/config/revisions")
        if (response.code != 200) return null
        return runCatching {
            JSONObject(response.body).opt("active")?.toString()
        }.getOrNull()?.takeIf { it.isNotBlank() && it != "null" }
    }

    private fun awaitDatabaseActiveRevision(): String? {
        repeat(60) {
            val revision = databaseActiveRevision()
            if (revision != null) return revision
            Thread.sleep(500)
        }
        return null
    }

    private fun nativeApiFailure(response: NativeApiReply): String {
        if (response.code == 0) return response.body
        val detail = runCatching {
            val error = JSONObject(response.body).optJSONObject("error")
            listOf(
                error?.optString("code").orEmpty(),
                error?.optString("message").orEmpty()
            ).filter { it.isNotBlank() }.joinToString("：")
        }.getOrDefault("")
        return "HTTP ${response.code}" + if (detail.isNotBlank()) "：$detail" else "：${response.body.take(500)}"
    }

    private fun importDatabaseConfig(): RootResult {
        if (awaitNativeApiStoreKind() != "db") {
            return RootResult(1, "Core Native API 未确认处于 DB 配置模式，拒绝将文件写入误报为数据库更新")
        }
        val before = databaseActiveRevision()
            ?: return RootResult(1, "无法读取导入前的数据库活动 revision")
        val accepted = nativeApiRequest(
            "POST",
            "/api/v1/x-honk/config/import",
            """{"replace":true}""",
            mapOf("Idempotency-Key" to UUID.randomUUID().toString())
        )
        if (accepted.code != 202) {
            return RootResult(1, "Core 未接受配置数据库导入：" + nativeApiFailure(accepted))
        }

        val href = runCatching { JSONObject(accepted.body).optString("href") }
            .getOrNull().orEmpty().ifBlank { accepted.location.orEmpty() }
        if (href.isBlank() || !href.startsWith("/api/v1/operations/")) {
            return RootResult(1, "Core 已接受导入请求，但未返回有效操作地址；无法确认应用结果")
        }

        repeat(240) {
            val operation = nativeApiRequest("GET", href)
            if (operation.code != 200) {
                return RootResult(1, "配置导入操作状态读取失败：" + nativeApiFailure(operation))
            }
            val state = runCatching { JSONObject(operation.body) }.getOrNull()
                ?: return RootResult(1, "配置导入操作返回了无效状态")
            when (state.optString("status")) {
                "succeeded" -> {
                    val after = awaitDatabaseActiveRevision()
                        ?: return RootResult(1, "导入操作报告成功，但无法读取新的数据库活动 revision")
                    if (after == before) {
                        return RootResult(1, "导入操作报告成功，但活动 revision 未变化（仍为 $before），拒绝报告配置已应用")
                    }
                    return RootResult(0, "配置数据库导入成功：revision $before → $after")
                }
                "failed" -> {
                    val error = state.optJSONObject("error")
                    return RootResult(
                        1,
                        "配置数据库导入失败：${error?.optString("code").orEmpty()} ${error?.optString("message").orEmpty()}".trim()
                    )
                }
                "queued", "running" -> Thread.sleep(1000)
                else -> return RootResult(1, "配置导入操作状态异常：${state.optString("status")}")
            }
        }
        return RootResult(1, "配置导入请求已受理，但等待操作完成超时；未确认数据库是否更新，保留待导入标记")
    }

    private fun verifyDatabaseRevision(expected: String): RootResult {
        val actual = awaitDatabaseActiveRevision()
            ?: return RootResult(1, "无法读取 Core 数据库活动 revision")
        return if (actual == expected) {
            RootResult(0, "已核验 Core 当前活动数据库 revision：$actual")
        } else {
            RootResult(1, "数据库活动 revision 不匹配：预期 $expected，实际 $actual")
        }
    }

    /**
     * Enable the loopback administration API with a persistent bearer secret.
     * Anonymous loopback access is deliberately removed: it is read-only in
     * current Honk Core and cannot authorize config_write.
     */
    private fun ensureNativeApi(content: String): String {
        val secret = nativeApiSecret()
        val existingApi = Regex("(?m)^(\\s*)native_api\\s*\\{([^}]*)\\}")
        val existing = existingApi.find(content)
        if (existing != null) {
            val indent = existing.groupValues[1] + "    "
            var body = existing.groupValues[2]
            body = Regex("(?m)^[\\t ]*allow_anonymous_loopback[\\t ]*:[^\\r\\n]*\\r?\\n?").replace(body, "")
            val settings = linkedMapOf(
                "enabled" to "true",
                "listen" to "'127.0.0.1:9527'",
                "secret" to "'$secret'",
                "config_write" to "true"
            )
            settings.forEach { (key, value) ->
                val line = Regex("(?m)^([\\t ]*$key[\\t ]*:[\\t ]*).*$")
                body = if (line.containsMatchIn(body)) {
                    line.replace(body) { match -> match.groupValues[1] + value }
                } else {
                    body.trimEnd() + "\n" + indent + key + ": " + value
                }
            }
            return content.replaceRange(
                existing.range,
                existing.groupValues[1] + "native_api {" + body + "\n" + existing.groupValues[1] + "}"
            )
        }
        val apiBlock = """
            native_api {
                enabled: true
                listen: '127.0.0.1:9527'
                secret: '$secret'
                config_write: true
            }
        """.trimIndent()
        val experimental = Regex("(?m)^(\\s*)experimental\\s*\\{([\\s\\S]*?)^\\1\\}")
        val match = experimental.find(content)
        if (match == null) {
            return content.trimEnd() + "\n\nexperimental {\n" +
                apiBlock.prependIndent("    ") + "\n}\n"
        }
        val indent = match.groupValues[1]
        val body = match.groupValues[2]
        val updated = body.trimEnd() + "\n" + apiBlock.prependIndent(indent + "    ") + "\n" + indent
        return content.replaceRange(match.range, indent + "experimental {" + updated + "}")
    }

    private fun normalizeConfigContent(content: String): String? {
        val dataDir = Regex("(?m)^([\\t ]*data_dir[\\t ]*:[\\t ]*).*$")
        val match = dataDir.find(content) ?: return null
        var normalized = content.replaceRange(match.range, match.groupValues[1] + "'$DATA_DIR'")

        // Honk resolves external_ui as a filesystem path. Make relative dashboard
        // paths deterministic under global.data_dir so download and ServeDir agree.
        val externalUi = Regex("(?m)^([\\t ]*external_ui[\\t ]*:[\\t ]*)['\\\"]([^'\\\"]*)['\\\"]")
        normalized = externalUi.replace(normalized) { item ->
            val value = item.groupValues[2].trim()
            if (value.isEmpty() || value.startsWith("/")) {
                item.value
            } else {
                val segments = value.split('/')
                if (segments.any { it == ".." || it == "." || it.isEmpty() }) {
                    item.value
                } else {
                    item.groupValues[1] + "'$DATA_DIR/$value'"
                }
            }
        }
        normalized = ensureNativeApi(normalized)
        return runCatching { ConfigSecurity.enforceWebRtcProtection(normalized) }.getOrNull()
    }

    fun validateConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val normalized = normalizeConfigContent(content)
            ?: return RootResult(1, "配置校检失败：缺少 global.data_dir 或 routing 区块；无法启用 WebRTC 防泄漏")
        val staged = File(context.cacheDir, "honk-config-check.dae")
        return try {
            staged.writeText(normalized)
            root(
                """
                set -eu
                test -x '$CORE' || { echo 'honk-core 尚未安装'; exit 1; }
                RUN_DIR='/data/adb/honk-only/run'
                mkdir -p "${'$'}RUN_DIR"
                chmod 0700 "${'$'}RUN_DIR"
                test -d "${'$'}RUN_DIR" && test -w "${'$'}RUN_DIR" || { echo "校检临时目录不可写：${'$'}RUN_DIR"; exit 1; }
                candidate=$(mktemp "${'$'}RUN_DIR/config-check.XXXXXX")
                trap 'rm -f "${'$'}candidate"' EXIT
                cp ${q(staged.absolutePath)} "${'$'}candidate"
                chmod 0600 "${'$'}candidate"
                set +e
                HONK_RUN_DIR='/data/adb/honk-only/run' HONK_RECORD_ALWAYS=1 SSL_CERT_DIR='/apex/com.android.conscrypt/cacerts' '$CORE' -t -d '/data/adb/honk-only/honk' -f "${'$'}candidate"
                code=${'$'}?
                rm -f "${'$'}candidate"
                exit "${'$'}code"
                """.trimIndent()
            )
        } catch (error: Exception) {
            RootResult(1, "配置校检失败：" + (error.message ?: "unknown"))
        }
    }

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val normalizedContent = normalizeConfigContent(content)
            ?: return RootResult(1, "保存失败：缺少 global.data_dir 或 routing 区块；无法启用 WebRTC 防泄漏")
        val validation = validateConfig(normalizedContent)
        if (!validation.ok) return validation.copy(output = "配置校检失败，未修改现有配置：\n" + validation.output)

        // boxctl may launch the ELF as `honk-core` even though its logical
        // profile name is `honk`; checking both avoids treating a live Core as
        // stopped and silently skipping the reload path.
        val previousProcess = root(
            """
            for name in honk honk-core; do
              pidof "${'$'}name" 2>/dev/null || true
            done | tr '\n' ' ' | awk '{ for (i = 1; i <= NF; i++) if (!seen[${'$'}i]++) printf "%s ", ${'$'}i }'
            """.trimIndent()
        )
        val previousPids = if (previousProcess.ok) {
            previousProcess.output.trim().split(Regex("\\s+")).filter { value ->
                value.isNotEmpty() && value.all { it.isDigit() }
            }.toSet()
        } else emptySet()
        val wasRunning = previousPids.isNotEmpty()
        val stateDatabaseExists = root("test -s '$DATA_DIR/state/honk.db'").ok
        val observedStoreKind = if (wasRunning) awaitNativeApiStoreKind() else null
        val storeKind = observedStoreKind
            ?: persistedStoreKind()
            ?: if (stateDatabaseExists) "db" else "file"
        val databaseMode = storeKind == "db"
        val staged = File(context.filesDir, "config.dae")
        val rollbackPath = "$CONFIG.rollback"

        return try {
            staged.writeText(normalizedContent)
            val prepared = root(
                "set -eu\n" +
                    "test -s '$CONFIG' || { echo '当前 config.dae 不存在'; exit 1; }\n" +
                    "cp -p '$CONFIG' '$CONFIG.bak'\n" +
                    "cp -p '$CONFIG' '$rollbackPath'\n" +
                    "cp " + q(staged.absolutePath) + " '$CONFIG.new'\n" +
                    "chmod 0600 '$CONFIG.new'\n" +
                    "mv -f '$CONFIG.new' '$CONFIG'\n" +
                    "chmod 0600 '$CONFIG'\n" +
                    "echo '新配置已校检并写入 Core 启动配置文件'\n"
            )
            if (!prepared.ok) return prepared

            if (databaseMode) {
                val marker = root("mkdir -p '$HOME/run' && : > '$CONFIG_IMPORT_PENDING'")
                if (!marker.ok) {
                    val restored = root(
                        "set -eu\n" +
                            "cp -p '$rollbackPath' '$CONFIG.restore.new'\n" +
                            "chmod 0600 '$CONFIG.restore.new'\n" +
                            "mv -f '$CONFIG.restore.new' '$CONFIG'\n" +
                            "rm -f '$rollbackPath'"
                    )
                    return RootResult(
                        1,
                        if (restored.ok) {
                            "无法创建待导入标记，已恢复旧配置，未应用未校检完成的改动。\n${marker.output}"
                        } else {
                            "无法创建待导入标记，且旧配置恢复失败；请检查配置文件与日志。\n${marker.output}\n${restored.output}"
                        }
                    )
                }
            }

            if (databaseMode) {
                // Import is the Core-supported bridge from -c into the active DB
                // revision. A file write or process restart alone cannot do this.
                if (!wasRunning) {
                    val cleaned = root("rm -f '$rollbackPath'")
                    if (!cleaned.ok) return RootResult(1, "配置已保存，但清理回滚文件失败：${cleaned.output}")
                    return RootResult(
                        0,
                        "配置校检通过并已保存。Core 当前未运行；下次启动会先导入配置数据库，再重启加载全部配置（包括需重启项）。"
                    )
                }

                val imported = importDatabaseConfig()
                if (!imported.ok) {
                    return RootResult(
                        1,
                        "配置文件已保存，但 Core 配置数据库尚未确认更新；当前运行配置未宣称已改变。待导入标记已保留。\n" +
                            imported.output
                    )
                }
                val activeRevision = awaitDatabaseActiveRevision()
                    ?: return RootResult(1, "配置导入已完成，但无法读取活动 revision；待导入标记已保留。")
                val restarted = restartCore()
                if (!restarted.ok) {
                    return RootResult(
                        1,
                        "配置已写入数据库活动 revision $activeRevision，但 Core 重启未完成；待导入标记已保留。\n" +
                            restarted.output
                    )
                }
                val processCheck = verifyAppliedProcess(previousPids)
                val revisionCheck = verifyDatabaseRevision(activeRevision)
                val activeCheck = if (processCheck.ok && revisionCheck.ok) {
                    verifyActiveConfig("db", normalizedContent)
                } else RootResult(1, "进程或数据库 revision 核验失败，未继续读取活动配置")
                if (!processCheck.ok || !revisionCheck.ok || !activeCheck.ok) {
                    return RootResult(
                        1,
                        "数据库配置已更新，但重启后的活动配置核验未通过；待导入标记已保留。\n" +
                            processCheck.output + "\n" + revisionCheck.output + "\n" + activeCheck.output
                    )
                }
                val cleaned = root("rm -f '$CONFIG_IMPORT_PENDING' '$rollbackPath'")
                if (!cleaned.ok) return RootResult(1, "配置已应用，但清理导入状态失败：${cleaned.output}")
                return RootResult(
                    0,
                    listOf(
                        "配置校检通过",
                        "已将编辑器配置导入 Core 配置数据库",
                        "数据库活动 revision：$activeRevision",
                        "已重启 Core，确保需重启生效的配置也被重新加载",
                        processCheck.output,
                        revisionCheck.output,
                        activeCheck.output,
                        restarted.output
                    ).filter { it.isNotBlank() }.joinToString("\n")
                )
            }

            if (wasRunning) {
                val restarted = restartCore()
                val processCheck = if (restarted.ok) verifyAppliedProcess(previousPids)
                    else RootResult(1, "服务重启命令未成功，未检查新进程")
                val actualStoreKind = if (restarted.ok && processCheck.ok) awaitNativeApiStoreKind() else null
                val activeCheck = if (restarted.ok && processCheck.ok) {
                    if (actualStoreKind == null) {
                        RootResult(1, "重启后 Native API 未就绪，无法确认活动配置")
                    } else {
                        verifyActiveConfig(actualStoreKind, normalizedContent)
                    }
                } else RootResult(1, "进程核验失败，未继续读取活动配置")
                if (!restarted.ok || !processCheck.ok || !activeCheck.ok) {
                    val restored = root(
                        "set -eu\n" +
                            "cp -p '$rollbackPath' '$CONFIG.restore.new'\n" +
                            "chmod 0600 '$CONFIG.restore.new'\n" +
                            "mv -f '$CONFIG.restore.new' '$CONFIG'\n" +
                            "rm -f '$rollbackPath'\n"
                    )
                    val recovered = if (restored.ok) restartCore() else RootResult(1, "旧配置文件恢复失败")
                    return RootResult(
                        1,
                        if (restored.ok && recovered.ok) {
                            "新配置重启应用失败，已恢复旧配置并重新启动原服务。\n" + restarted.output
                        } else {
                            "新配置重启失败，旧配置恢复或服务恢复也未能确认成功，请检查服务日志。\n" +
                                restarted.output + "\n" + activeCheck.output + "\n" + restored.output + "\n" + recovered.output
                        }
                    )
                }
                val cleaned = root("rm -f '$rollbackPath'")
                if (!cleaned.ok) return RootResult(1, "配置已应用，但清理回滚文件失败：${cleaned.output}")
                val remembered = actualStoreKind?.let { rememberStoreKind(it) }
                val storeNote = if (remembered != null && !remembered.ok) {
                    "\n警告：活动配置已应用，但存储模式记录失败：${remembered.output}"
                } else ""
                return RootResult(
                    0,
                    listOf(
                        "配置校检通过",
                        "已将编辑器中的配置写入 $CONFIG",
                        "Honk Core 已使用新配置重新启动",
                        "活动配置存储=${actualStoreKind ?: "unknown"}",
                        processCheck.output,
                        activeCheck.output,
                        restarted.output
                    ).filter { it.isNotBlank() }.joinToString("\n") + storeNote
                )
            }

            val cleaned = root("rm -f '$rollbackPath'")
            if (!cleaned.ok) return RootResult(1, "配置已保存，但清理回滚文件失败：${cleaned.output}")
            RootResult(0, "配置校检通过，已保存；Core 当前未运行，下次启动将读取新配置")
        } catch (error: Exception) {
            RootResult(1, "保存配置失败：" + (error.message ?: "unknown"))
        }
    }

    /** Verify that boxctl launched a fresh Honk process with the canonical config path. */
    private fun verifyAppliedProcess(previousPids: Set<String>): RootResult {
        val oldPids = previousPids.joinToString(" ")
        val command = """
            set -eu
            i=0
            while [ "${'$'}i" -lt 50 ]; do
              pids="$(for name in honk honk-core; do pidof "${'$'}name" 2>/dev/null || true; done | tr '\n' ' ' | awk '{ for (i = 1; i <= NF; i++) if (!seen[${'$'}i]++) printf "%s ", ${'$'}i }')"
              if [ -n "${'$'}pids" ]; then
                set -- ${'$'}pids
                [ "${'$'}#" -eq 1 ] || { echo "检测到多个 Honk 进程：${'$'}pids"; exit 1; }
                current="${'$'}1"
                grep -aF -- "$CONFIG" "/proc/${'$'}current/cmdline" >/dev/null || { echo "新进程未使用预期配置路径"; exit 1; }
                case " $oldPids " in *" ${'$'}current "*) echo "Honk PID 未变化：${'$'}current"; exit 1 ;; esac
                echo "已确认新 Honk 进程：PID=${'$'}current，配置路径=$CONFIG"
                exit 0
              fi
              i=${'$'}((i + 1))
              sleep 0.1
            done
            echo "启动后未检测到 Honk 进程"
            exit 1
        """.trimIndent()
        return root(command)
    }

    /** Confirms that the fresh Core exposes a live config generation and store. */
    private fun verifyActiveConfig(expectedStoreKind: String, expectedContent: String? = null): RootResult {
        val response = nativeApiRequest("GET", "/api/v1/config")
        if (response.code != 200) {
            return RootResult(1, "无法读取 Core 活动配置：${nativeApiFailure(response)}")
        }
        val json = runCatching { JSONObject(response.body) }.getOrNull()
            ?: return RootResult(1, "Core 活动配置返回了无效 JSON")
        val store = json.optJSONObject("x-honk")?.optJSONObject("store")?.optString("kind").orEmpty()
        if (store != expectedStoreKind) {
            return RootResult(1, "Core 活动配置存储模式不匹配：预期 $expectedStoreKind，实际 ${store.ifBlank { "unknown" }}")
        }
        val generation = json.optString("generation_id")
        if (generation.isBlank()) return RootResult(1, "Core 未返回活动配置 generation")
        val activeContent = mainSourceContent(json)
        if (activeContent.isBlank()) {
            return RootResult(1, "Core 未返回活动配置源内容，无法确认保存结果")
        }
        if (!activeContent.contains(DATA_DIR)) {
            return RootResult(1, "Core 活动配置未使用预期 data_dir：$DATA_DIR")
        }
        if (!ConfigSecurity.isProtected(activeContent)) {
            return RootResult(1, "Core 活动配置缺少 WebRTC 防泄漏守卫，拒绝报告已安全应用")
        }
        if (expectedContent != null &&
            ConfigSecurity.comparable(activeContent) != ConfigSecurity.comparable(expectedContent)
        ) {
            return RootResult(1, "Core 活动配置内容与刚保存的配置不一致，拒绝报告已安全应用")
        }
        return RootResult(0, "已确认 Core 活动配置：store=$store，generation=$generation，WebRTC 守卫=已加载")
    }

    fun readWifiSettings(): Pair<RootResult, WifiServiceSettings> {
        val context = appContext ?: return Pair(RootResult(1, "应用运行环境尚未初始化"), WifiServiceSettings())
        return DatabaseBootstrap.readWifiSettings(context, HOME)
    }

    fun saveWifiSettings(settings: WifiServiceSettings): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val serviceStatus = root("$BOXCTL --home $HOME --core honk --bin-path $CORE_ENTRY --config $CONFIG service status")
        val coreWasRunning = serviceStatus.ok && serviceStatus.output.contains("HONK_CORE_STATE=RUNNING")

        // box.db is owned by boxctl/monitor. Never copy it while either writer
        // can be alive; a staged SQLite copy plus WAL deletion is not a reload
        // protocol and was the source of intermittent rule loss.
        val monitorStopped = root("$BOXCTL --home $HOME monitor stop")
        if (!monitorStopped.ok) return RootResult(1, "无法停止网络监控，拒绝在线替换 box.db：${monitorStopped.output}")
        if (coreWasRunning) {
            val stopped = stop()
            if (!stopped.ok) {
                root("$BOXCTL --home $HOME monitor restart")
                return RootResult(1, "无法安全停止 Core，Wi-Fi 规则未保存：${stopped.output}")
            }
            // `boxctl down` may reconcile the monitor according to the current
            // Wi-Fi policy; stop it once more before taking the SQLite snapshot.
            val monitorStoppedAgain = root("$BOXCTL --home $HOME monitor stop")
            if (!monitorStoppedAgain.ok) {
                return RootResult(1, "Core 已停止，但网络监控仍未退出，Wi-Fi 规则未保存：${monitorStoppedAgain.output}")
            }
        }

        val saved = DatabaseBootstrap.saveWifiSettings(context, HOME, settings)
        if (!saved.ok) {
            val recovered = if (coreWasRunning) start() else root("$BOXCTL --home $HOME monitor restart")
            return RootResult(1, listOf(saved.output, "恢复原运行状态：", recovered.output).joinToString("\n"))
        }

        val resumed = if (coreWasRunning) {
            start()
        } else {
            root("$BOXCTL --home $HOME monitor restart")
        }
        return RootResult(
            resumed.code,
            listOf(saved.output, resumed.output).filter { it.isNotBlank() }.joinToString("\n")
        )
    }

    fun readLogs(source: String = "all"): RootResult {
        val files = when (source) {
            "core" -> listOf("$HOME/run/honk.log", "$HOME/honk/run/honk.log")
            "service" -> listOf("$HOME/run/service.log", "$HOME/honk/run/service.log")
            "monitor" -> listOf("$HOME/run/net.log")
            "boot" -> listOf("$HOME/run/boot.log")
            else -> listOf("$HOME/run/honk.log", "$HOME/run/service.log", "$HOME/run/net.log", "$HOME/run/boot.log", "$HOME/honk/run/honk.log", "$HOME/honk/run/service.log")
        }
        val paths = files.joinToString(" ") { q(it) }
        return root(
            """
            found=0
            for f in $paths; do
              [ -f "${'$'}f" ] || continue
              found=1
              echo "===== ${'$'}f ====="
              tail -n 300 "${'$'}f"
            done
            if [ "${'$'}found" -eq 0 ]; then echo '所选日志暂不可用'; fi
            """.trimIndent()
        )
    }
    private fun copyAsset(context: Context, assetName: String, target: File) {
        val temporary = File(target.parentFile, target.name + ".new")
        context.assets.open(assetName).use { input ->
            temporary.outputStream().use { output -> input.copyTo(output) }
        }
        if (!temporary.renameTo(target)) {
            temporary.copyTo(target, overwrite = true)
            temporary.delete()
        }
    }

    private fun q(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    @Synchronized
    private fun root(command: String): RootResult {
        return try {
            val process = ProcessBuilder("su", "-c", command)
                .redirectErrorStream(true)
                .start()
            val output = process.inputStream.bufferedReader().use { it.readText() }
            val code = process.waitFor()
            RootResult(code, output.ifBlank { if (code == 0) "执行成功" else "Root 命令失败" })
        } catch (error: Exception) {
            RootResult(1, "无法执行 Root 命令：" + (error.message ?: "unknown"))
        }
    }
}
