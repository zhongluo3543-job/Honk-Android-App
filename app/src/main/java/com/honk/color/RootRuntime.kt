package com.honk.color

import android.content.Context
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom
import org.json.JSONObject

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
    private const val CONFIG_PENDING = HOME + "/config.pending-import"
    private const val CORE = BIN + "/honk-core"
    private const val CORE_ENTRY = BIN + "/honk"
    private const val BOXCTL = BIN + "/boxctl"
    private const val DATA_DIR = HOME + "/honk/data"
    private const val BOOT_SERVICE = "/data/adb/service.d/90-honk-only.sh"

    @Volatile private var appContext: Context? = null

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
        val bootService = installBootService(context)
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

    private fun installBootService(context: Context): RootResult {
        val stagedWatcher = File(context.filesDir, "wan-watch.sh")
        return try {
            copyAsset(context, "wan-watch.sh", stagedWatcher)
            root(
                """
                set -eu
                mkdir -p '$HOME/run' /data/adb/service.d
                cp ${q(stagedWatcher.absolutePath)} '$BIN/wan-watch.sh.new'
                chmod 0755 '$BIN/wan-watch.sh.new'
                mv -f '$BIN/wan-watch.sh.new' '$BIN/wan-watch.sh'
                cat > '$BOOT_SERVICE.new' <<'HONK_BOOT_EOF'
                #!/system/bin/sh
                until getprop sys.boot_completed | grep -qx '1'; do sleep 2; done
                sleep 2
                mkdir -p /data/adb/honk-only/run
                rm -f /data/adb/honk-only/run/wan-watch.stop
                /data/adb/honk-only/bin/boxctl --home /data/adb/honk-only --core honk --bin-path /data/adb/honk-only/bin/honk --config /data/adb/honk-only/config.dae boot >> /data/adb/honk-only/run/boot.log 2>&1
                nohup /system/bin/sh /data/adb/honk-only/bin/wan-watch.sh >> /data/adb/honk-only/run/wan-watch.log 2>&1 &
                HONK_BOOT_EOF
                chmod 0755 '$BOOT_SERVICE.new'
                mv -f '$BOOT_SERVICE.new' '$BOOT_SERVICE'
                echo '已安装开机服务与 WAN 接口监控'
                """.trimIndent()
            )
        } catch (error: Exception) {
            RootResult(1, "安装 WAN 监控失败：" + (error.message ?: "unknown"))
        }
    }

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
        return result.copy(output = cleanOutput)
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
        val controlEnabled = appContext?.let { DatabaseBootstrap.readWifiSettings(it, HOME).second.enabled } ?: false
        val startCommand = if (controlEnabled) {
            "'$BOXCTL' --home '$HOME' --core honk --bin-path '$BIN/honk' --config '$CONFIG' up ebpf && " +
                "'$BOXCTL' --home '$HOME' --core honk --bin-path '$BIN/honk' --config '$CONFIG' monitor"
        } else {
            "'$BOXCTL' --home '$HOME' --core honk --bin-path '$BIN/honk' --config '$CONFIG' boot"
        }
        val started = root(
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
        if (!started.ok) return started
        val synced = syncConfigDatabase()
        if (!synced.ok) {
            return RootResult(synced.code, listOf(started.output, synced.output).filter { it.isNotBlank() }.joinToString("\n"))
        }
        val mirrored = syncConfigFileFromDatabase()
        if (!mirrored.ok) return mirrored
        val watcher = root(
            """
            set -eu
            rm -f '$HOME/run/wan-watch.stop'
            ${if (controlEnabled) ": > '$HOME/run/wifi-control-enabled'" else "rm -f '$HOME/run/wifi-control-enabled'"}
            if [ -x '$BIN/wan-watch.sh' ]; then
              nohup /system/bin/sh '$BIN/wan-watch.sh' >> '$HOME/run/wan-watch.log' 2>&1 &
            fi
            echo 'WAN 接口监控已启动（10 秒检测，稳定 30 秒切换）'
            """.trimIndent()
        )
        return RootResult(
            watcher.code,
            listOf(started.output, synced.output, mirrored.output, watcher.output).filter { it.isNotBlank() }.joinToString("\n")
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
        """
        set -eu
        mkdir -p '$HOME/run'
        : > '$HOME/run/wan-watch.stop'
        if [ -f '$HOME/run/wan-watch.pid' ]; then
          watcher_pid=$(cat '$HOME/run/wan-watch.pid' 2>/dev/null)
          case "${'" in *[!0-9]*|'') watcher_pid="";; esac
          if [ -n "$watcher_pid" ] && kill -0 "$watcher_pid" 2>/dev/null && grep -q 'wan-watch.sh' "/proc/$watcher_pid/cmdline" 2>/dev/null; then
            kill "$watcher_pid" 2>/dev/null || true
          fi
        fi
        '$BOXCTL' --home '$HOME' --core honk --bin-path '$CORE_ENTRY' --config '$CONFIG' down
        echo 'WAN 接口监控与 Honk 服务已停止'
        """.trimIndent()
    )

    /**
     * While Core is running, read the database-backed active configuration through
     * the authenticated archive export. Never silently show a stale config.dae.
     * When Core is stopped, config.dae is the staged source for the next start.
     */
    fun readConfig(): RootResult {
        val running = root("pidof honk >/dev/null 2>&1")
        if (!running.ok) {
            return root("if [ -f '$CONFIG' ]; then cat '$CONFIG'; else echo '配置文件不存在'; exit 1; fi")
        }
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL("http://127.0.0.1:9527/api/v1/x-honk/config/export?kind=archive")
                .openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 2000
                readTimeout = 10000
                setRequestProperty("Authorization", "Bearer ${nativeApiSecret()}")
                setRequestProperty("Cache-Control", "no-store")
            }
            val status = connection.responseCode
            val body = (if (status in 200..299) connection.inputStream else connection.errorStream)
                ?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (status in 200..299) RootResult(0, body)
            else RootResult(1, "无法读取 Core 数据库中的活动配置（HTTP $status）：${body.take(300)}")
        } catch (error: Exception) {
            RootResult(1, "无法读取 Core 数据库中的活动配置：" + (error.message ?: error.javaClass.simpleName))
        } finally {
            connection?.disconnect()
        }
    }

    private fun syncConfigFileFromDatabase(): RootResult {
        val exported = readConfig()
        if (!exported.ok) return exported
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.cacheDir, "config.active.dae")
        return try {
            staged.writeText(exported.output)
            root(
                """
                set -eu
                cp ${q(staged.absolutePath)} '$CONFIG.new'
                chmod 0600 '$CONFIG.new'
                mv -f '$CONFIG.new' '$CONFIG'
                echo '已将 Core 数据库活动配置同步到 config.dae'
                """.trimIndent()
            )
        } catch (error: Exception) {
            RootResult(1, "同步活动配置文件失败：" + (error.message ?: "unknown"))
        }
    }

    /**
     * The configuration import API is opt-in in Honk. Enable its loopback-only
     * administrative endpoint so the app can import the saved -c tree into --store db.
     */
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
        return normalized
    }

    /**\n     * Imports the just-saved -c config tree into Honk's active SQLite revision.
     * The endpoint is loopback-only and enabled by this app's native_api config.
     */
    private fun markConfigSyncComplete(): RootResult =
        root("rm -f '$CONFIG_PENDING'")

    private fun syncConfigDatabase(forceReplace: Boolean = false): RootResult {
        val running = root("pidof honk >/dev/null 2>&1")
        if (!running.ok) {
            return RootResult(0, "配置已保存到文件；Core 当前未运行，已标记为下次启动时导入")
        }
        val pending = root("test -f '$CONFIG_PENDING'")
        val shouldReplace = forceReplace || pending.ok
        if (!shouldReplace) {
            var check: HttpURLConnection? = null
            try {
                check = (URL("http://127.0.0.1:9527/api/v1/config")
                    .openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 1500
                    readTimeout = 4000
                    setRequestProperty("Authorization", "Bearer ${nativeApiSecret()}")
                    setRequestProperty("Cache-Control", "no-store")
                }
                val status = check.responseCode
                val body = (if (status in 200..299) check.inputStream else check.errorStream)
                    ?.bufferedReader()?.use { it.readText() }.orEmpty()
                if (status !in 200..299) {
                    return RootResult(1, "无法确认 Core 配置数据库状态（HTTP $status），为防止覆盖 Doona 配置，已取消导入：${body.take(250)}")
                }
                val store = JSONObject(body).optJSONObject("x-honk")?.optJSONObject("store")
                if (store != null && store.optString("kind") == "db" && store.optBoolean("recorded")) {
                    return RootResult(0, "检测到数据库已有正式活动版本，保留 Doona/Core 配置，不从旧 config.dae 覆盖")
                }
            } catch (error: Exception) {
                return RootResult(1, "无法确认 Core 配置数据库状态，为防止覆盖现有配置，已取消导入：" + (error.message ?: "unknown"))
            } finally {
                check?.disconnect()
            }
        }
        var lastError = "Native API 暂不可用"
        val idempotencyKey = "honk-android-config-${System.currentTimeMillis()}"
        repeat(8) {
            var connection: HttpURLConnection? = null
            try {
                connection = (URL("http://127.0.0.1:9527/api/v1/x-honk/config/import")
                    .openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 1500
                    readTimeout = 5000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("Authorization", "Bearer ${nativeApiSecret()}")
                    setRequestProperty("Idempotency-Key", idempotencyKey)
                }
                connection.outputStream.use { it.write("""{"replace":true}""".toByteArray(Charsets.UTF_8)) }
                val status = connection.responseCode
                val body = (if (status in 200..299) connection.inputStream else connection.errorStream)
                    ?.bufferedReader()?.use { it.readText() }.orEmpty()
                if (status == 202) {
                    val operationId = try { JSONObject(body).optString("operation_id") } catch (_: Exception) { "" }
                    if (operationId.isBlank()) {
                        return RootResult(1, "Core 已接收配置导入，但未返回 operation_id：${body.take(300)}")
                    }
                    repeat(60) {
                        var poll: HttpURLConnection? = null
                        try {
                            poll = (URL("http://127.0.0.1:9527/api/v1/operations/$operationId")
                                .openConnection() as HttpURLConnection).apply {
                                requestMethod = "GET"
                                connectTimeout = 1500
                                readTimeout = 3000
                                setRequestProperty("Authorization", "Bearer ${nativeApiSecret()}")
                            }
                            val pollStatus = poll.responseCode
                            val pollBody = (if (pollStatus in 200..299) poll.inputStream else poll.errorStream)
                                ?.bufferedReader()?.use { it.readText() }.orEmpty()
                            if (pollStatus !in 200..299) {
                                lastError = "操作状态查询 HTTP $pollStatus: ${pollBody.take(250)}"
                            } else {
                                val result = JSONObject(pollBody)
                                when (result.optString("status")) {
                                    "succeeded" -> {
                                        val cleared = markConfigSyncComplete()
                                        return RootResult(cleared.code, "配置已导入并激活到 Core 数据库活动版本" + if (!cleared.ok) "\n清除待导入标记失败：${cleared.output}" else "")
                                    }
                                    "failed" -> {
                                        val error = result.optJSONObject("error")
                                        return RootResult(1, "Core 配置导入失败：${error?.optString("message") ?: pollBody.take(300)}")
                                    }
                                }
                            }
                        } catch (error: Exception) {
                            lastError = error.message ?: error.javaClass.simpleName
                        } finally {
                            poll?.disconnect()
                        }
                        try { Thread.sleep(500) } catch (_: InterruptedException) {
                            Thread.currentThread().interrupt()
                            return RootResult(1, "等待 Core 配置导入完成时被中断")
                        }
                    }
                    return RootResult(1, "Core 已接收配置导入，但等待激活超时：$lastError")
                }
                lastError = "HTTP $status: " + body.take(300)
                if (status in 400..499) return RootResult(1, "配置文件已保存，但 Core 数据库同步被拒绝：$lastError")
            } catch (error: Exception) {
                lastError = error.message ?: error.javaClass.simpleName
            } finally {
                connection?.disconnect()
            }
            try { Thread.sleep(500) } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return RootResult(1, "等待 Core 数据库同步时被中断")
            }
        }
        return RootResult(1, "配置文件已保存，但 Core 数据库尚未同步：$lastError。下次从应用启动服务时会再次同步。")
    }

    fun validateConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val normalized = normalizeConfigContent(content)
            ?: return RootResult(1, "配置校检失败：未找到 global.data_dir，请补充 data_dir 配置")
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

    private fun isNativeApiWriteAuthFailure(message: String): Boolean {
        val lower = message.lowercase()
        return lower.contains("http 401") || lower.contains("http 403") ||
            lower.contains("configuration administration requires") ||
            lower.contains("config_write") ||
            lower.contains("bearer secret") ||
            lower.contains("anonymous loopback is read-only")
    }

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val normalizedContent = normalizeConfigContent(content)
            ?: return RootResult(1, "保存失败：未找到 global.data_dir")
        val validation = validateConfig(normalizedContent)
        if (!validation.ok) {
            return validation.copy(output = "配置校检失败，未修改现有配置：\n" + validation.output)
        }
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(normalizedContent)
            val saved = root(
                """
                set -eu
                if [ -f '$CONFIG' ]; then cp -p '$CONFIG' '$CONFIG.bak'; fi
                cp ${q(staged.absolutePath)} '$CONFIG.new'
                chmod 0600 '$CONFIG.new'
                mv -f '$CONFIG.new' '$CONFIG'
                : > '$CONFIG_PENDING'
                chmod 0600 '$CONFIG_PENDING'
                echo '配置已保存，旧配置备份为 config.dae.bak；已登记数据库同步任务'
                """.trimIndent()
            )
            if (!saved.ok) return saved
            val normalized = normalizeDataDir()
            if (!normalized.ok) return normalized
            var synced = syncConfigDatabase(forceReplace = true)
            var recoveryOutput = ""
            // A running Core may have been started before this app installed its
            // authenticated config_write credentials. Read-only export can still
            // work in that state, while config/import is rejected (401/403).
            // Restart once through boxctl so the persisted bearer secret and
            // config_write=true are loaded, then retry via start()'s pending import.
            if (!synced.ok && isNativeApiWriteAuthFailure(synced.output)) {
                val recovered = restart()
                if (recovered.ok) {
                    synced = RootResult(0, "已补齐 Native API 配置写入授权，并在受控重启后将配置导入活动数据库")
                    recoveryOutput = recovered.output
                } else {
                    recoveryOutput = "自动恢复配置写入授权失败；新配置仍保存在 config.dae，旧配置备份为 config.dae.bak。\n" + recovered.output
                }
            }
            val syncOutput = if (synced.ok) {
                synced.output
            } else {
                synced.output + "\n新配置文件已保存；Core 活动数据库尚未确认更新，未继续重启以避免反复中断网络。"
            }
            RootResult(
                synced.code,
                listOf("配置校检通过", saved.output, normalized.output, syncOutput, recoveryOutput)
                    .filter { it.isNotBlank() }.joinToString("\n")
            )
        } catch (error: Exception) {
            RootResult(1, "保存配置失败：" + (error.message ?: "unknown"))
        }
    }
    fun readWifiSettings(): Pair<RootResult, WifiServiceSettings> {
        val context = appContext ?: return Pair(RootResult(1, "应用运行环境尚未初始化"), WifiServiceSettings())
        return DatabaseBootstrap.readWifiSettings(context, HOME)
    }

    fun saveWifiSettings(settings: WifiServiceSettings): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val saved = DatabaseBootstrap.saveWifiSettings(context, HOME, settings)
        if (!saved.ok) return saved
        val monitor = root("$BOXCTL --home $HOME monitor restart")
        return RootResult(monitor.code, listOf(saved.output, monitor.output).filter { it.isNotBlank() }.joinToString("\n"))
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
}watcher_pid" in *[!0-9]*|'') watcher_pid="";; esac
          if [ -n "${'" ] && kill -0 "$watcher_pid" 2>/dev/null && grep -q 'wan-watch.sh' "/proc/$watcher_pid/cmdline" 2>/dev/null; then
            kill "$watcher_pid" 2>/dev/null || true
          fi
        fi
        '$BOXCTL' --home '$HOME' --core honk --bin-path '$CORE_ENTRY' --config '$CONFIG' down
        echo 'WAN 接口监控与 Honk 服务已停止'
        """.trimIndent()
    )

    /**
     * While Core is running, read the database-backed active configuration through
     * the authenticated archive export. Never silently show a stale config.dae.
     * When Core is stopped, config.dae is the staged source for the next start.
     */
    fun readConfig(): RootResult {
        val running = root("pidof honk >/dev/null 2>&1")
        if (!running.ok) {
            return root("if [ -f '$CONFIG' ]; then cat '$CONFIG'; else echo '配置文件不存在'; exit 1; fi")
        }
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL("http://127.0.0.1:9527/api/v1/x-honk/config/export?kind=archive")
                .openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 2000
                readTimeout = 10000
                setRequestProperty("Authorization", "Bearer ${nativeApiSecret()}")
                setRequestProperty("Cache-Control", "no-store")
            }
            val status = connection.responseCode
            val body = (if (status in 200..299) connection.inputStream else connection.errorStream)
                ?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (status in 200..299) RootResult(0, body)
            else RootResult(1, "无法读取 Core 数据库中的活动配置（HTTP $status）：${body.take(300)}")
        } catch (error: Exception) {
            RootResult(1, "无法读取 Core 数据库中的活动配置：" + (error.message ?: error.javaClass.simpleName))
        } finally {
            connection?.disconnect()
        }
    }

    private fun syncConfigFileFromDatabase(): RootResult {
        val exported = readConfig()
        if (!exported.ok) return exported
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.cacheDir, "config.active.dae")
        return try {
            staged.writeText(exported.output)
            root(
                """
                set -eu
                cp ${q(staged.absolutePath)} '$CONFIG.new'
                chmod 0600 '$CONFIG.new'
                mv -f '$CONFIG.new' '$CONFIG'
                echo '已将 Core 数据库活动配置同步到 config.dae'
                """.trimIndent()
            )
        } catch (error: Exception) {
            RootResult(1, "同步活动配置文件失败：" + (error.message ?: "unknown"))
        }
    }

    /**
     * The configuration import API is opt-in in Honk. Enable its loopback-only
     * administrative endpoint so the app can import the saved -c tree into --store db.
     */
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
        return normalized
    }

    /**\n     * Imports the just-saved -c config tree into Honk's active SQLite revision.
     * The endpoint is loopback-only and enabled by this app's native_api config.
     */
    private fun markConfigSyncComplete(): RootResult =
        root("rm -f '$CONFIG_PENDING'")

    private fun syncConfigDatabase(forceReplace: Boolean = false): RootResult {
        val running = root("pidof honk >/dev/null 2>&1")
        if (!running.ok) {
            return RootResult(0, "配置已保存到文件；Core 当前未运行，已标记为下次启动时导入")
        }
        val pending = root("test -f '$CONFIG_PENDING'")
        val shouldReplace = forceReplace || pending.ok
        if (!shouldReplace) {
            var check: HttpURLConnection? = null
            try {
                check = (URL("http://127.0.0.1:9527/api/v1/config")
                    .openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 1500
                    readTimeout = 4000
                    setRequestProperty("Authorization", "Bearer ${nativeApiSecret()}")
                    setRequestProperty("Cache-Control", "no-store")
                }
                val status = check.responseCode
                val body = (if (status in 200..299) check.inputStream else check.errorStream)
                    ?.bufferedReader()?.use { it.readText() }.orEmpty()
                if (status !in 200..299) {
                    return RootResult(1, "无法确认 Core 配置数据库状态（HTTP $status），为防止覆盖 Doona 配置，已取消导入：${body.take(250)}")
                }
                val store = JSONObject(body).optJSONObject("x-honk")?.optJSONObject("store")
                if (store != null && store.optString("kind") == "db" && store.optBoolean("recorded")) {
                    return RootResult(0, "检测到数据库已有正式活动版本，保留 Doona/Core 配置，不从旧 config.dae 覆盖")
                }
            } catch (error: Exception) {
                return RootResult(1, "无法确认 Core 配置数据库状态，为防止覆盖现有配置，已取消导入：" + (error.message ?: "unknown"))
            } finally {
                check?.disconnect()
            }
        }
        var lastError = "Native API 暂不可用"
        val idempotencyKey = "honk-android-config-${System.currentTimeMillis()}"
        repeat(8) {
            var connection: HttpURLConnection? = null
            try {
                connection = (URL("http://127.0.0.1:9527/api/v1/x-honk/config/import")
                    .openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 1500
                    readTimeout = 5000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("Authorization", "Bearer ${nativeApiSecret()}")
                    setRequestProperty("Idempotency-Key", idempotencyKey)
                }
                connection.outputStream.use { it.write("""{"replace":true}""".toByteArray(Charsets.UTF_8)) }
                val status = connection.responseCode
                val body = (if (status in 200..299) connection.inputStream else connection.errorStream)
                    ?.bufferedReader()?.use { it.readText() }.orEmpty()
                if (status == 202) {
                    val operationId = try { JSONObject(body).optString("operation_id") } catch (_: Exception) { "" }
                    if (operationId.isBlank()) {
                        return RootResult(1, "Core 已接收配置导入，但未返回 operation_id：${body.take(300)}")
                    }
                    repeat(60) {
                        var poll: HttpURLConnection? = null
                        try {
                            poll = (URL("http://127.0.0.1:9527/api/v1/operations/$operationId")
                                .openConnection() as HttpURLConnection).apply {
                                requestMethod = "GET"
                                connectTimeout = 1500
                                readTimeout = 3000
                                setRequestProperty("Authorization", "Bearer ${nativeApiSecret()}")
                            }
                            val pollStatus = poll.responseCode
                            val pollBody = (if (pollStatus in 200..299) poll.inputStream else poll.errorStream)
                                ?.bufferedReader()?.use { it.readText() }.orEmpty()
                            if (pollStatus !in 200..299) {
                                lastError = "操作状态查询 HTTP $pollStatus: ${pollBody.take(250)}"
                            } else {
                                val result = JSONObject(pollBody)
                                when (result.optString("status")) {
                                    "succeeded" -> {
                                        val cleared = markConfigSyncComplete()
                                        return RootResult(cleared.code, "配置已导入并激活到 Core 数据库活动版本" + if (!cleared.ok) "\n清除待导入标记失败：${cleared.output}" else "")
                                    }
                                    "failed" -> {
                                        val error = result.optJSONObject("error")
                                        return RootResult(1, "Core 配置导入失败：${error?.optString("message") ?: pollBody.take(300)}")
                                    }
                                }
                            }
                        } catch (error: Exception) {
                            lastError = error.message ?: error.javaClass.simpleName
                        } finally {
                            poll?.disconnect()
                        }
                        try { Thread.sleep(500) } catch (_: InterruptedException) {
                            Thread.currentThread().interrupt()
                            return RootResult(1, "等待 Core 配置导入完成时被中断")
                        }
                    }
                    return RootResult(1, "Core 已接收配置导入，但等待激活超时：$lastError")
                }
                lastError = "HTTP $status: " + body.take(300)
                if (status in 400..499) return RootResult(1, "配置文件已保存，但 Core 数据库同步被拒绝：$lastError")
            } catch (error: Exception) {
                lastError = error.message ?: error.javaClass.simpleName
            } finally {
                connection?.disconnect()
            }
            try { Thread.sleep(500) } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return RootResult(1, "等待 Core 数据库同步时被中断")
            }
        }
        return RootResult(1, "配置文件已保存，但 Core 数据库尚未同步：$lastError。下次从应用启动服务时会再次同步。")
    }

    fun validateConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val normalized = normalizeConfigContent(content)
            ?: return RootResult(1, "配置校检失败：未找到 global.data_dir，请补充 data_dir 配置")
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

    private fun isNativeApiWriteAuthFailure(message: String): Boolean {
        val lower = message.lowercase()
        return lower.contains("http 401") || lower.contains("http 403") ||
            lower.contains("configuration administration requires") ||
            lower.contains("config_write") ||
            lower.contains("bearer secret") ||
            lower.contains("anonymous loopback is read-only")
    }

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val normalizedContent = normalizeConfigContent(content)
            ?: return RootResult(1, "保存失败：未找到 global.data_dir")
        val validation = validateConfig(normalizedContent)
        if (!validation.ok) {
            return validation.copy(output = "配置校检失败，未修改现有配置：\n" + validation.output)
        }
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(normalizedContent)
            val saved = root(
                """
                set -eu
                if [ -f '$CONFIG' ]; then cp -p '$CONFIG' '$CONFIG.bak'; fi
                cp ${q(staged.absolutePath)} '$CONFIG.new'
                chmod 0600 '$CONFIG.new'
                mv -f '$CONFIG.new' '$CONFIG'
                : > '$CONFIG_PENDING'
                chmod 0600 '$CONFIG_PENDING'
                echo '配置已保存，旧配置备份为 config.dae.bak；已登记数据库同步任务'
                """.trimIndent()
            )
            if (!saved.ok) return saved
            val normalized = normalizeDataDir()
            if (!normalized.ok) return normalized
            var synced = syncConfigDatabase(forceReplace = true)
            var recoveryOutput = ""
            // A running Core may have been started before this app installed its
            // authenticated config_write credentials. Read-only export can still
            // work in that state, while config/import is rejected (401/403).
            // Restart once through boxctl so the persisted bearer secret and
            // config_write=true are loaded, then retry via start()'s pending import.
            if (!synced.ok && isNativeApiWriteAuthFailure(synced.output)) {
                val recovered = restart()
                if (recovered.ok) {
                    synced = RootResult(0, "已补齐 Native API 配置写入授权，并在受控重启后将配置导入活动数据库")
                    recoveryOutput = recovered.output
                } else {
                    recoveryOutput = "自动恢复配置写入授权失败；新配置仍保存在 config.dae，旧配置备份为 config.dae.bak。\n" + recovered.output
                }
            }
            val syncOutput = if (synced.ok) {
                synced.output
            } else {
                synced.output + "\n新配置文件已保存；Core 活动数据库尚未确认更新，未继续重启以避免反复中断网络。"
            }
            RootResult(
                synced.code,
                listOf("配置校检通过", saved.output, normalized.output, syncOutput, recoveryOutput)
                    .filter { it.isNotBlank() }.joinToString("\n")
            )
        } catch (error: Exception) {
            RootResult(1, "保存配置失败：" + (error.message ?: "unknown"))
        }
    }
    fun readWifiSettings(): Pair<RootResult, WifiServiceSettings> {
        val context = appContext ?: return Pair(RootResult(1, "应用运行环境尚未初始化"), WifiServiceSettings())
        return DatabaseBootstrap.readWifiSettings(context, HOME)
    }

    fun saveWifiSettings(settings: WifiServiceSettings): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val saved = DatabaseBootstrap.saveWifiSettings(context, HOME, settings)
        if (!saved.ok) return saved
        val monitor = root("$BOXCTL --home $HOME monitor restart")
        return RootResult(monitor.code, listOf(saved.output, monitor.output).filter { it.isNotBlank() }.joinToString("\n"))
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
}watcher_pid" ] && kill -0 "${'" 2>/dev/null && grep -q 'wan-watch.sh' "/proc/$watcher_pid/cmdline" 2>/dev/null; then
            kill "$watcher_pid" 2>/dev/null || true
          fi
        fi
        '$BOXCTL' --home '$HOME' --core honk --bin-path '$CORE_ENTRY' --config '$CONFIG' down
        echo 'WAN 接口监控与 Honk 服务已停止'
        """.trimIndent()
    )

    /**
     * While Core is running, read the database-backed active configuration through
     * the authenticated archive export. Never silently show a stale config.dae.
     * When Core is stopped, config.dae is the staged source for the next start.
     */
    fun readConfig(): RootResult {
        val running = root("pidof honk >/dev/null 2>&1")
        if (!running.ok) {
            return root("if [ -f '$CONFIG' ]; then cat '$CONFIG'; else echo '配置文件不存在'; exit 1; fi")
        }
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL("http://127.0.0.1:9527/api/v1/x-honk/config/export?kind=archive")
                .openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 2000
                readTimeout = 10000
                setRequestProperty("Authorization", "Bearer ${nativeApiSecret()}")
                setRequestProperty("Cache-Control", "no-store")
            }
            val status = connection.responseCode
            val body = (if (status in 200..299) connection.inputStream else connection.errorStream)
                ?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (status in 200..299) RootResult(0, body)
            else RootResult(1, "无法读取 Core 数据库中的活动配置（HTTP $status）：${body.take(300)}")
        } catch (error: Exception) {
            RootResult(1, "无法读取 Core 数据库中的活动配置：" + (error.message ?: error.javaClass.simpleName))
        } finally {
            connection?.disconnect()
        }
    }

    private fun syncConfigFileFromDatabase(): RootResult {
        val exported = readConfig()
        if (!exported.ok) return exported
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.cacheDir, "config.active.dae")
        return try {
            staged.writeText(exported.output)
            root(
                """
                set -eu
                cp ${q(staged.absolutePath)} '$CONFIG.new'
                chmod 0600 '$CONFIG.new'
                mv -f '$CONFIG.new' '$CONFIG'
                echo '已将 Core 数据库活动配置同步到 config.dae'
                """.trimIndent()
            )
        } catch (error: Exception) {
            RootResult(1, "同步活动配置文件失败：" + (error.message ?: "unknown"))
        }
    }

    /**
     * The configuration import API is opt-in in Honk. Enable its loopback-only
     * administrative endpoint so the app can import the saved -c tree into --store db.
     */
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
        return normalized
    }

    /**\n     * Imports the just-saved -c config tree into Honk's active SQLite revision.
     * The endpoint is loopback-only and enabled by this app's native_api config.
     */
    private fun markConfigSyncComplete(): RootResult =
        root("rm -f '$CONFIG_PENDING'")

    private fun syncConfigDatabase(forceReplace: Boolean = false): RootResult {
        val running = root("pidof honk >/dev/null 2>&1")
        if (!running.ok) {
            return RootResult(0, "配置已保存到文件；Core 当前未运行，已标记为下次启动时导入")
        }
        val pending = root("test -f '$CONFIG_PENDING'")
        val shouldReplace = forceReplace || pending.ok
        if (!shouldReplace) {
            var check: HttpURLConnection? = null
            try {
                check = (URL("http://127.0.0.1:9527/api/v1/config")
                    .openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 1500
                    readTimeout = 4000
                    setRequestProperty("Authorization", "Bearer ${nativeApiSecret()}")
                    setRequestProperty("Cache-Control", "no-store")
                }
                val status = check.responseCode
                val body = (if (status in 200..299) check.inputStream else check.errorStream)
                    ?.bufferedReader()?.use { it.readText() }.orEmpty()
                if (status !in 200..299) {
                    return RootResult(1, "无法确认 Core 配置数据库状态（HTTP $status），为防止覆盖 Doona 配置，已取消导入：${body.take(250)}")
                }
                val store = JSONObject(body).optJSONObject("x-honk")?.optJSONObject("store")
                if (store != null && store.optString("kind") == "db" && store.optBoolean("recorded")) {
                    return RootResult(0, "检测到数据库已有正式活动版本，保留 Doona/Core 配置，不从旧 config.dae 覆盖")
                }
            } catch (error: Exception) {
                return RootResult(1, "无法确认 Core 配置数据库状态，为防止覆盖现有配置，已取消导入：" + (error.message ?: "unknown"))
            } finally {
                check?.disconnect()
            }
        }
        var lastError = "Native API 暂不可用"
        val idempotencyKey = "honk-android-config-${System.currentTimeMillis()}"
        repeat(8) {
            var connection: HttpURLConnection? = null
            try {
                connection = (URL("http://127.0.0.1:9527/api/v1/x-honk/config/import")
                    .openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 1500
                    readTimeout = 5000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("Authorization", "Bearer ${nativeApiSecret()}")
                    setRequestProperty("Idempotency-Key", idempotencyKey)
                }
                connection.outputStream.use { it.write("""{"replace":true}""".toByteArray(Charsets.UTF_8)) }
                val status = connection.responseCode
                val body = (if (status in 200..299) connection.inputStream else connection.errorStream)
                    ?.bufferedReader()?.use { it.readText() }.orEmpty()
                if (status == 202) {
                    val operationId = try { JSONObject(body).optString("operation_id") } catch (_: Exception) { "" }
                    if (operationId.isBlank()) {
                        return RootResult(1, "Core 已接收配置导入，但未返回 operation_id：${body.take(300)}")
                    }
                    repeat(60) {
                        var poll: HttpURLConnection? = null
                        try {
                            poll = (URL("http://127.0.0.1:9527/api/v1/operations/$operationId")
                                .openConnection() as HttpURLConnection).apply {
                                requestMethod = "GET"
                                connectTimeout = 1500
                                readTimeout = 3000
                                setRequestProperty("Authorization", "Bearer ${nativeApiSecret()}")
                            }
                            val pollStatus = poll.responseCode
                            val pollBody = (if (pollStatus in 200..299) poll.inputStream else poll.errorStream)
                                ?.bufferedReader()?.use { it.readText() }.orEmpty()
                            if (pollStatus !in 200..299) {
                                lastError = "操作状态查询 HTTP $pollStatus: ${pollBody.take(250)}"
                            } else {
                                val result = JSONObject(pollBody)
                                when (result.optString("status")) {
                                    "succeeded" -> {
                                        val cleared = markConfigSyncComplete()
                                        return RootResult(cleared.code, "配置已导入并激活到 Core 数据库活动版本" + if (!cleared.ok) "\n清除待导入标记失败：${cleared.output}" else "")
                                    }
                                    "failed" -> {
                                        val error = result.optJSONObject("error")
                                        return RootResult(1, "Core 配置导入失败：${error?.optString("message") ?: pollBody.take(300)}")
                                    }
                                }
                            }
                        } catch (error: Exception) {
                            lastError = error.message ?: error.javaClass.simpleName
                        } finally {
                            poll?.disconnect()
                        }
                        try { Thread.sleep(500) } catch (_: InterruptedException) {
                            Thread.currentThread().interrupt()
                            return RootResult(1, "等待 Core 配置导入完成时被中断")
                        }
                    }
                    return RootResult(1, "Core 已接收配置导入，但等待激活超时：$lastError")
                }
                lastError = "HTTP $status: " + body.take(300)
                if (status in 400..499) return RootResult(1, "配置文件已保存，但 Core 数据库同步被拒绝：$lastError")
            } catch (error: Exception) {
                lastError = error.message ?: error.javaClass.simpleName
            } finally {
                connection?.disconnect()
            }
            try { Thread.sleep(500) } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return RootResult(1, "等待 Core 数据库同步时被中断")
            }
        }
        return RootResult(1, "配置文件已保存，但 Core 数据库尚未同步：$lastError。下次从应用启动服务时会再次同步。")
    }

    fun validateConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val normalized = normalizeConfigContent(content)
            ?: return RootResult(1, "配置校检失败：未找到 global.data_dir，请补充 data_dir 配置")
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

    private fun isNativeApiWriteAuthFailure(message: String): Boolean {
        val lower = message.lowercase()
        return lower.contains("http 401") || lower.contains("http 403") ||
            lower.contains("configuration administration requires") ||
            lower.contains("config_write") ||
            lower.contains("bearer secret") ||
            lower.contains("anonymous loopback is read-only")
    }

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val normalizedContent = normalizeConfigContent(content)
            ?: return RootResult(1, "保存失败：未找到 global.data_dir")
        val validation = validateConfig(normalizedContent)
        if (!validation.ok) {
            return validation.copy(output = "配置校检失败，未修改现有配置：\n" + validation.output)
        }
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(normalizedContent)
            val saved = root(
                """
                set -eu
                if [ -f '$CONFIG' ]; then cp -p '$CONFIG' '$CONFIG.bak'; fi
                cp ${q(staged.absolutePath)} '$CONFIG.new'
                chmod 0600 '$CONFIG.new'
                mv -f '$CONFIG.new' '$CONFIG'
                : > '$CONFIG_PENDING'
                chmod 0600 '$CONFIG_PENDING'
                echo '配置已保存，旧配置备份为 config.dae.bak；已登记数据库同步任务'
                """.trimIndent()
            )
            if (!saved.ok) return saved
            val normalized = normalizeDataDir()
            if (!normalized.ok) return normalized
            var synced = syncConfigDatabase(forceReplace = true)
            var recoveryOutput = ""
            // A running Core may have been started before this app installed its
            // authenticated config_write credentials. Read-only export can still
            // work in that state, while config/import is rejected (401/403).
            // Restart once through boxctl so the persisted bearer secret and
            // config_write=true are loaded, then retry via start()'s pending import.
            if (!synced.ok && isNativeApiWriteAuthFailure(synced.output)) {
                val recovered = restart()
                if (recovered.ok) {
                    synced = RootResult(0, "已补齐 Native API 配置写入授权，并在受控重启后将配置导入活动数据库")
                    recoveryOutput = recovered.output
                } else {
                    recoveryOutput = "自动恢复配置写入授权失败；新配置仍保存在 config.dae，旧配置备份为 config.dae.bak。\n" + recovered.output
                }
            }
            val syncOutput = if (synced.ok) {
                synced.output
            } else {
                synced.output + "\n新配置文件已保存；Core 活动数据库尚未确认更新，未继续重启以避免反复中断网络。"
            }
            RootResult(
                synced.code,
                listOf("配置校检通过", saved.output, normalized.output, syncOutput, recoveryOutput)
                    .filter { it.isNotBlank() }.joinToString("\n")
            )
        } catch (error: Exception) {
            RootResult(1, "保存配置失败：" + (error.message ?: "unknown"))
        }
    }
    fun readWifiSettings(): Pair<RootResult, WifiServiceSettings> {
        val context = appContext ?: return Pair(RootResult(1, "应用运行环境尚未初始化"), WifiServiceSettings())
        return DatabaseBootstrap.readWifiSettings(context, HOME)
    }

    fun saveWifiSettings(settings: WifiServiceSettings): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val saved = DatabaseBootstrap.saveWifiSettings(context, HOME, settings)
        if (!saved.ok) return saved
        val monitor = root("$BOXCTL --home $HOME monitor restart")
        return RootResult(monitor.code, listOf(saved.output, monitor.output).filter { it.isNotBlank() }.joinToString("\n"))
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
}watcher_pid" 2>/dev/null && grep -q 'wan-watch.sh' "/proc/${'/cmdline" 2>/dev/null; then
            kill "$watcher_pid" 2>/dev/null || true
          fi
        fi
        '$BOXCTL' --home '$HOME' --core honk --bin-path '$CORE_ENTRY' --config '$CONFIG' down
        echo 'WAN 接口监控与 Honk 服务已停止'
        """.trimIndent()
    )

    /**
     * While Core is running, read the database-backed active configuration through
     * the authenticated archive export. Never silently show a stale config.dae.
     * When Core is stopped, config.dae is the staged source for the next start.
     */
    fun readConfig(): RootResult {
        val running = root("pidof honk >/dev/null 2>&1")
        if (!running.ok) {
            return root("if [ -f '$CONFIG' ]; then cat '$CONFIG'; else echo '配置文件不存在'; exit 1; fi")
        }
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL("http://127.0.0.1:9527/api/v1/x-honk/config/export?kind=archive")
                .openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 2000
                readTimeout = 10000
                setRequestProperty("Authorization", "Bearer ${nativeApiSecret()}")
                setRequestProperty("Cache-Control", "no-store")
            }
            val status = connection.responseCode
            val body = (if (status in 200..299) connection.inputStream else connection.errorStream)
                ?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (status in 200..299) RootResult(0, body)
            else RootResult(1, "无法读取 Core 数据库中的活动配置（HTTP $status）：${body.take(300)}")
        } catch (error: Exception) {
            RootResult(1, "无法读取 Core 数据库中的活动配置：" + (error.message ?: error.javaClass.simpleName))
        } finally {
            connection?.disconnect()
        }
    }

    private fun syncConfigFileFromDatabase(): RootResult {
        val exported = readConfig()
        if (!exported.ok) return exported
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.cacheDir, "config.active.dae")
        return try {
            staged.writeText(exported.output)
            root(
                """
                set -eu
                cp ${q(staged.absolutePath)} '$CONFIG.new'
                chmod 0600 '$CONFIG.new'
                mv -f '$CONFIG.new' '$CONFIG'
                echo '已将 Core 数据库活动配置同步到 config.dae'
                """.trimIndent()
            )
        } catch (error: Exception) {
            RootResult(1, "同步活动配置文件失败：" + (error.message ?: "unknown"))
        }
    }

    /**
     * The configuration import API is opt-in in Honk. Enable its loopback-only
     * administrative endpoint so the app can import the saved -c tree into --store db.
     */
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
        return normalized
    }

    /**\n     * Imports the just-saved -c config tree into Honk's active SQLite revision.
     * The endpoint is loopback-only and enabled by this app's native_api config.
     */
    private fun markConfigSyncComplete(): RootResult =
        root("rm -f '$CONFIG_PENDING'")

    private fun syncConfigDatabase(forceReplace: Boolean = false): RootResult {
        val running = root("pidof honk >/dev/null 2>&1")
        if (!running.ok) {
            return RootResult(0, "配置已保存到文件；Core 当前未运行，已标记为下次启动时导入")
        }
        val pending = root("test -f '$CONFIG_PENDING'")
        val shouldReplace = forceReplace || pending.ok
        if (!shouldReplace) {
            var check: HttpURLConnection? = null
            try {
                check = (URL("http://127.0.0.1:9527/api/v1/config")
                    .openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 1500
                    readTimeout = 4000
                    setRequestProperty("Authorization", "Bearer ${nativeApiSecret()}")
                    setRequestProperty("Cache-Control", "no-store")
                }
                val status = check.responseCode
                val body = (if (status in 200..299) check.inputStream else check.errorStream)
                    ?.bufferedReader()?.use { it.readText() }.orEmpty()
                if (status !in 200..299) {
                    return RootResult(1, "无法确认 Core 配置数据库状态（HTTP $status），为防止覆盖 Doona 配置，已取消导入：${body.take(250)}")
                }
                val store = JSONObject(body).optJSONObject("x-honk")?.optJSONObject("store")
                if (store != null && store.optString("kind") == "db" && store.optBoolean("recorded")) {
                    return RootResult(0, "检测到数据库已有正式活动版本，保留 Doona/Core 配置，不从旧 config.dae 覆盖")
                }
            } catch (error: Exception) {
                return RootResult(1, "无法确认 Core 配置数据库状态，为防止覆盖现有配置，已取消导入：" + (error.message ?: "unknown"))
            } finally {
                check?.disconnect()
            }
        }
        var lastError = "Native API 暂不可用"
        val idempotencyKey = "honk-android-config-${System.currentTimeMillis()}"
        repeat(8) {
            var connection: HttpURLConnection? = null
            try {
                connection = (URL("http://127.0.0.1:9527/api/v1/x-honk/config/import")
                    .openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 1500
                    readTimeout = 5000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("Authorization", "Bearer ${nativeApiSecret()}")
                    setRequestProperty("Idempotency-Key", idempotencyKey)
                }
                connection.outputStream.use { it.write("""{"replace":true}""".toByteArray(Charsets.UTF_8)) }
                val status = connection.responseCode
                val body = (if (status in 200..299) connection.inputStream else connection.errorStream)
                    ?.bufferedReader()?.use { it.readText() }.orEmpty()
                if (status == 202) {
                    val operationId = try { JSONObject(body).optString("operation_id") } catch (_: Exception) { "" }
                    if (operationId.isBlank()) {
                        return RootResult(1, "Core 已接收配置导入，但未返回 operation_id：${body.take(300)}")
                    }
                    repeat(60) {
                        var poll: HttpURLConnection? = null
                        try {
                            poll = (URL("http://127.0.0.1:9527/api/v1/operations/$operationId")
                                .openConnection() as HttpURLConnection).apply {
                                requestMethod = "GET"
                                connectTimeout = 1500
                                readTimeout = 3000
                                setRequestProperty("Authorization", "Bearer ${nativeApiSecret()}")
                            }
                            val pollStatus = poll.responseCode
                            val pollBody = (if (pollStatus in 200..299) poll.inputStream else poll.errorStream)
                                ?.bufferedReader()?.use { it.readText() }.orEmpty()
                            if (pollStatus !in 200..299) {
                                lastError = "操作状态查询 HTTP $pollStatus: ${pollBody.take(250)}"
                            } else {
                                val result = JSONObject(pollBody)
                                when (result.optString("status")) {
                                    "succeeded" -> {
                                        val cleared = markConfigSyncComplete()
                                        return RootResult(cleared.code, "配置已导入并激活到 Core 数据库活动版本" + if (!cleared.ok) "\n清除待导入标记失败：${cleared.output}" else "")
                                    }
                                    "failed" -> {
                                        val error = result.optJSONObject("error")
                                        return RootResult(1, "Core 配置导入失败：${error?.optString("message") ?: pollBody.take(300)}")
                                    }
                                }
                            }
                        } catch (error: Exception) {
                            lastError = error.message ?: error.javaClass.simpleName
                        } finally {
                            poll?.disconnect()
                        }
                        try { Thread.sleep(500) } catch (_: InterruptedException) {
                            Thread.currentThread().interrupt()
                            return RootResult(1, "等待 Core 配置导入完成时被中断")
                        }
                    }
                    return RootResult(1, "Core 已接收配置导入，但等待激活超时：$lastError")
                }
                lastError = "HTTP $status: " + body.take(300)
                if (status in 400..499) return RootResult(1, "配置文件已保存，但 Core 数据库同步被拒绝：$lastError")
            } catch (error: Exception) {
                lastError = error.message ?: error.javaClass.simpleName
            } finally {
                connection?.disconnect()
            }
            try { Thread.sleep(500) } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return RootResult(1, "等待 Core 数据库同步时被中断")
            }
        }
        return RootResult(1, "配置文件已保存，但 Core 数据库尚未同步：$lastError。下次从应用启动服务时会再次同步。")
    }

    fun validateConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val normalized = normalizeConfigContent(content)
            ?: return RootResult(1, "配置校检失败：未找到 global.data_dir，请补充 data_dir 配置")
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

    private fun isNativeApiWriteAuthFailure(message: String): Boolean {
        val lower = message.lowercase()
        return lower.contains("http 401") || lower.contains("http 403") ||
            lower.contains("configuration administration requires") ||
            lower.contains("config_write") ||
            lower.contains("bearer secret") ||
            lower.contains("anonymous loopback is read-only")
    }

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val normalizedContent = normalizeConfigContent(content)
            ?: return RootResult(1, "保存失败：未找到 global.data_dir")
        val validation = validateConfig(normalizedContent)
        if (!validation.ok) {
            return validation.copy(output = "配置校检失败，未修改现有配置：\n" + validation.output)
        }
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(normalizedContent)
            val saved = root(
                """
                set -eu
                if [ -f '$CONFIG' ]; then cp -p '$CONFIG' '$CONFIG.bak'; fi
                cp ${q(staged.absolutePath)} '$CONFIG.new'
                chmod 0600 '$CONFIG.new'
                mv -f '$CONFIG.new' '$CONFIG'
                : > '$CONFIG_PENDING'
                chmod 0600 '$CONFIG_PENDING'
                echo '配置已保存，旧配置备份为 config.dae.bak；已登记数据库同步任务'
                """.trimIndent()
            )
            if (!saved.ok) return saved
            val normalized = normalizeDataDir()
            if (!normalized.ok) return normalized
            var synced = syncConfigDatabase(forceReplace = true)
            var recoveryOutput = ""
            // A running Core may have been started before this app installed its
            // authenticated config_write credentials. Read-only export can still
            // work in that state, while config/import is rejected (401/403).
            // Restart once through boxctl so the persisted bearer secret and
            // config_write=true are loaded, then retry via start()'s pending import.
            if (!synced.ok && isNativeApiWriteAuthFailure(synced.output)) {
                val recovered = restart()
                if (recovered.ok) {
                    synced = RootResult(0, "已补齐 Native API 配置写入授权，并在受控重启后将配置导入活动数据库")
                    recoveryOutput = recovered.output
                } else {
                    recoveryOutput = "自动恢复配置写入授权失败；新配置仍保存在 config.dae，旧配置备份为 config.dae.bak。\n" + recovered.output
                }
            }
            val syncOutput = if (synced.ok) {
                synced.output
            } else {
                synced.output + "\n新配置文件已保存；Core 活动数据库尚未确认更新，未继续重启以避免反复中断网络。"
            }
            RootResult(
                synced.code,
                listOf("配置校检通过", saved.output, normalized.output, syncOutput, recoveryOutput)
                    .filter { it.isNotBlank() }.joinToString("\n")
            )
        } catch (error: Exception) {
            RootResult(1, "保存配置失败：" + (error.message ?: "unknown"))
        }
    }
    fun readWifiSettings(): Pair<RootResult, WifiServiceSettings> {
        val context = appContext ?: return Pair(RootResult(1, "应用运行环境尚未初始化"), WifiServiceSettings())
        return DatabaseBootstrap.readWifiSettings(context, HOME)
    }

    fun saveWifiSettings(settings: WifiServiceSettings): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val saved = DatabaseBootstrap.saveWifiSettings(context, HOME, settings)
        if (!saved.ok) return saved
        val monitor = root("$BOXCTL --home $HOME monitor restart")
        return RootResult(monitor.code, listOf(saved.output, monitor.output).filter { it.isNotBlank() }.joinToString("\n"))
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
}watcher_pid/cmdline" 2>/dev/null; then
            kill "${'" 2>/dev/null || true
          fi
        fi
        '$BOXCTL' --home '$HOME' --core honk --bin-path '$CORE_ENTRY' --config '$CONFIG' down
        echo 'WAN 接口监控与 Honk 服务已停止'
        """.trimIndent()
    )

    /**
     * While Core is running, read the database-backed active configuration through
     * the authenticated archive export. Never silently show a stale config.dae.
     * When Core is stopped, config.dae is the staged source for the next start.
     */
    fun readConfig(): RootResult {
        val running = root("pidof honk >/dev/null 2>&1")
        if (!running.ok) {
            return root("if [ -f '$CONFIG' ]; then cat '$CONFIG'; else echo '配置文件不存在'; exit 1; fi")
        }
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL("http://127.0.0.1:9527/api/v1/x-honk/config/export?kind=archive")
                .openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 2000
                readTimeout = 10000
                setRequestProperty("Authorization", "Bearer ${nativeApiSecret()}")
                setRequestProperty("Cache-Control", "no-store")
            }
            val status = connection.responseCode
            val body = (if (status in 200..299) connection.inputStream else connection.errorStream)
                ?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (status in 200..299) RootResult(0, body)
            else RootResult(1, "无法读取 Core 数据库中的活动配置（HTTP $status）：${body.take(300)}")
        } catch (error: Exception) {
            RootResult(1, "无法读取 Core 数据库中的活动配置：" + (error.message ?: error.javaClass.simpleName))
        } finally {
            connection?.disconnect()
        }
    }

    private fun syncConfigFileFromDatabase(): RootResult {
        val exported = readConfig()
        if (!exported.ok) return exported
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.cacheDir, "config.active.dae")
        return try {
            staged.writeText(exported.output)
            root(
                """
                set -eu
                cp ${q(staged.absolutePath)} '$CONFIG.new'
                chmod 0600 '$CONFIG.new'
                mv -f '$CONFIG.new' '$CONFIG'
                echo '已将 Core 数据库活动配置同步到 config.dae'
                """.trimIndent()
            )
        } catch (error: Exception) {
            RootResult(1, "同步活动配置文件失败：" + (error.message ?: "unknown"))
        }
    }

    /**
     * The configuration import API is opt-in in Honk. Enable its loopback-only
     * administrative endpoint so the app can import the saved -c tree into --store db.
     */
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
        return normalized
    }

    /**\n     * Imports the just-saved -c config tree into Honk's active SQLite revision.
     * The endpoint is loopback-only and enabled by this app's native_api config.
     */
    private fun markConfigSyncComplete(): RootResult =
        root("rm -f '$CONFIG_PENDING'")

    private fun syncConfigDatabase(forceReplace: Boolean = false): RootResult {
        val running = root("pidof honk >/dev/null 2>&1")
        if (!running.ok) {
            return RootResult(0, "配置已保存到文件；Core 当前未运行，已标记为下次启动时导入")
        }
        val pending = root("test -f '$CONFIG_PENDING'")
        val shouldReplace = forceReplace || pending.ok
        if (!shouldReplace) {
            var check: HttpURLConnection? = null
            try {
                check = (URL("http://127.0.0.1:9527/api/v1/config")
                    .openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 1500
                    readTimeout = 4000
                    setRequestProperty("Authorization", "Bearer ${nativeApiSecret()}")
                    setRequestProperty("Cache-Control", "no-store")
                }
                val status = check.responseCode
                val body = (if (status in 200..299) check.inputStream else check.errorStream)
                    ?.bufferedReader()?.use { it.readText() }.orEmpty()
                if (status !in 200..299) {
                    return RootResult(1, "无法确认 Core 配置数据库状态（HTTP $status），为防止覆盖 Doona 配置，已取消导入：${body.take(250)}")
                }
                val store = JSONObject(body).optJSONObject("x-honk")?.optJSONObject("store")
                if (store != null && store.optString("kind") == "db" && store.optBoolean("recorded")) {
                    return RootResult(0, "检测到数据库已有正式活动版本，保留 Doona/Core 配置，不从旧 config.dae 覆盖")
                }
            } catch (error: Exception) {
                return RootResult(1, "无法确认 Core 配置数据库状态，为防止覆盖现有配置，已取消导入：" + (error.message ?: "unknown"))
            } finally {
                check?.disconnect()
            }
        }
        var lastError = "Native API 暂不可用"
        val idempotencyKey = "honk-android-config-${System.currentTimeMillis()}"
        repeat(8) {
            var connection: HttpURLConnection? = null
            try {
                connection = (URL("http://127.0.0.1:9527/api/v1/x-honk/config/import")
                    .openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 1500
                    readTimeout = 5000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("Authorization", "Bearer ${nativeApiSecret()}")
                    setRequestProperty("Idempotency-Key", idempotencyKey)
                }
                connection.outputStream.use { it.write("""{"replace":true}""".toByteArray(Charsets.UTF_8)) }
                val status = connection.responseCode
                val body = (if (status in 200..299) connection.inputStream else connection.errorStream)
                    ?.bufferedReader()?.use { it.readText() }.orEmpty()
                if (status == 202) {
                    val operationId = try { JSONObject(body).optString("operation_id") } catch (_: Exception) { "" }
                    if (operationId.isBlank()) {
                        return RootResult(1, "Core 已接收配置导入，但未返回 operation_id：${body.take(300)}")
                    }
                    repeat(60) {
                        var poll: HttpURLConnection? = null
                        try {
                            poll = (URL("http://127.0.0.1:9527/api/v1/operations/$operationId")
                                .openConnection() as HttpURLConnection).apply {
                                requestMethod = "GET"
                                connectTimeout = 1500
                                readTimeout = 3000
                                setRequestProperty("Authorization", "Bearer ${nativeApiSecret()}")
                            }
                            val pollStatus = poll.responseCode
                            val pollBody = (if (pollStatus in 200..299) poll.inputStream else poll.errorStream)
                                ?.bufferedReader()?.use { it.readText() }.orEmpty()
                            if (pollStatus !in 200..299) {
                                lastError = "操作状态查询 HTTP $pollStatus: ${pollBody.take(250)}"
                            } else {
                                val result = JSONObject(pollBody)
                                when (result.optString("status")) {
                                    "succeeded" -> {
                                        val cleared = markConfigSyncComplete()
                                        return RootResult(cleared.code, "配置已导入并激活到 Core 数据库活动版本" + if (!cleared.ok) "\n清除待导入标记失败：${cleared.output}" else "")
                                    }
                                    "failed" -> {
                                        val error = result.optJSONObject("error")
                                        return RootResult(1, "Core 配置导入失败：${error?.optString("message") ?: pollBody.take(300)}")
                                    }
                                }
                            }
                        } catch (error: Exception) {
                            lastError = error.message ?: error.javaClass.simpleName
                        } finally {
                            poll?.disconnect()
                        }
                        try { Thread.sleep(500) } catch (_: InterruptedException) {
                            Thread.currentThread().interrupt()
                            return RootResult(1, "等待 Core 配置导入完成时被中断")
                        }
                    }
                    return RootResult(1, "Core 已接收配置导入，但等待激活超时：$lastError")
                }
                lastError = "HTTP $status: " + body.take(300)
                if (status in 400..499) return RootResult(1, "配置文件已保存，但 Core 数据库同步被拒绝：$lastError")
            } catch (error: Exception) {
                lastError = error.message ?: error.javaClass.simpleName
            } finally {
                connection?.disconnect()
            }
            try { Thread.sleep(500) } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return RootResult(1, "等待 Core 数据库同步时被中断")
            }
        }
        return RootResult(1, "配置文件已保存，但 Core 数据库尚未同步：$lastError。下次从应用启动服务时会再次同步。")
    }

    fun validateConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val normalized = normalizeConfigContent(content)
            ?: return RootResult(1, "配置校检失败：未找到 global.data_dir，请补充 data_dir 配置")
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

    private fun isNativeApiWriteAuthFailure(message: String): Boolean {
        val lower = message.lowercase()
        return lower.contains("http 401") || lower.contains("http 403") ||
            lower.contains("configuration administration requires") ||
            lower.contains("config_write") ||
            lower.contains("bearer secret") ||
            lower.contains("anonymous loopback is read-only")
    }

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val normalizedContent = normalizeConfigContent(content)
            ?: return RootResult(1, "保存失败：未找到 global.data_dir")
        val validation = validateConfig(normalizedContent)
        if (!validation.ok) {
            return validation.copy(output = "配置校检失败，未修改现有配置：\n" + validation.output)
        }
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(normalizedContent)
            val saved = root(
                """
                set -eu
                if [ -f '$CONFIG' ]; then cp -p '$CONFIG' '$CONFIG.bak'; fi
                cp ${q(staged.absolutePath)} '$CONFIG.new'
                chmod 0600 '$CONFIG.new'
                mv -f '$CONFIG.new' '$CONFIG'
                : > '$CONFIG_PENDING'
                chmod 0600 '$CONFIG_PENDING'
                echo '配置已保存，旧配置备份为 config.dae.bak；已登记数据库同步任务'
                """.trimIndent()
            )
            if (!saved.ok) return saved
            val normalized = normalizeDataDir()
            if (!normalized.ok) return normalized
            var synced = syncConfigDatabase(forceReplace = true)
            var recoveryOutput = ""
            // A running Core may have been started before this app installed its
            // authenticated config_write credentials. Read-only export can still
            // work in that state, while config/import is rejected (401/403).
            // Restart once through boxctl so the persisted bearer secret and
            // config_write=true are loaded, then retry via start()'s pending import.
            if (!synced.ok && isNativeApiWriteAuthFailure(synced.output)) {
                val recovered = restart()
                if (recovered.ok) {
                    synced = RootResult(0, "已补齐 Native API 配置写入授权，并在受控重启后将配置导入活动数据库")
                    recoveryOutput = recovered.output
                } else {
                    recoveryOutput = "自动恢复配置写入授权失败；新配置仍保存在 config.dae，旧配置备份为 config.dae.bak。\n" + recovered.output
                }
            }
            val syncOutput = if (synced.ok) {
                synced.output
            } else {
                synced.output + "\n新配置文件已保存；Core 活动数据库尚未确认更新，未继续重启以避免反复中断网络。"
            }
            RootResult(
                synced.code,
                listOf("配置校检通过", saved.output, normalized.output, syncOutput, recoveryOutput)
                    .filter { it.isNotBlank() }.joinToString("\n")
            )
        } catch (error: Exception) {
            RootResult(1, "保存配置失败：" + (error.message ?: "unknown"))
        }
    }
    fun readWifiSettings(): Pair<RootResult, WifiServiceSettings> {
        val context = appContext ?: return Pair(RootResult(1, "应用运行环境尚未初始化"), WifiServiceSettings())
        return DatabaseBootstrap.readWifiSettings(context, HOME)
    }

    fun saveWifiSettings(settings: WifiServiceSettings): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val saved = DatabaseBootstrap.saveWifiSettings(context, HOME, settings)
        if (!saved.ok) return saved
        val monitor = root("$BOXCTL --home $HOME monitor restart")
        return RootResult(monitor.code, listOf(saved.output, monitor.output).filter { it.isNotBlank() }.joinToString("\n"))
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
}watcher_pid" 2>/dev/null || true
          fi
        fi
        '$BOXCTL' --home '$HOME' --core honk --bin-path '$CORE_ENTRY' --config '$CONFIG' down
        echo 'WAN 接口监控与 Honk 服务已停止'
        """.trimIndent()
    )

    /**
     * While Core is running, read the database-backed active configuration through
     * the authenticated archive export. Never silently show a stale config.dae.
     * When Core is stopped, config.dae is the staged source for the next start.
     */
    fun readConfig(): RootResult {
        val running = root("pidof honk >/dev/null 2>&1")
        if (!running.ok) {
            return root("if [ -f '$CONFIG' ]; then cat '$CONFIG'; else echo '配置文件不存在'; exit 1; fi")
        }
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL("http://127.0.0.1:9527/api/v1/x-honk/config/export?kind=archive")
                .openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 2000
                readTimeout = 10000
                setRequestProperty("Authorization", "Bearer ${nativeApiSecret()}")
                setRequestProperty("Cache-Control", "no-store")
            }
            val status = connection.responseCode
            val body = (if (status in 200..299) connection.inputStream else connection.errorStream)
                ?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (status in 200..299) RootResult(0, body)
            else RootResult(1, "无法读取 Core 数据库中的活动配置（HTTP $status）：${body.take(300)}")
        } catch (error: Exception) {
            RootResult(1, "无法读取 Core 数据库中的活动配置：" + (error.message ?: error.javaClass.simpleName))
        } finally {
            connection?.disconnect()
        }
    }

    private fun syncConfigFileFromDatabase(): RootResult {
        val exported = readConfig()
        if (!exported.ok) return exported
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.cacheDir, "config.active.dae")
        return try {
            staged.writeText(exported.output)
            root(
                """
                set -eu
                cp ${q(staged.absolutePath)} '$CONFIG.new'
                chmod 0600 '$CONFIG.new'
                mv -f '$CONFIG.new' '$CONFIG'
                echo '已将 Core 数据库活动配置同步到 config.dae'
                """.trimIndent()
            )
        } catch (error: Exception) {
            RootResult(1, "同步活动配置文件失败：" + (error.message ?: "unknown"))
        }
    }

    /**
     * The configuration import API is opt-in in Honk. Enable its loopback-only
     * administrative endpoint so the app can import the saved -c tree into --store db.
     */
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
        return normalized
    }

    /**\n     * Imports the just-saved -c config tree into Honk's active SQLite revision.
     * The endpoint is loopback-only and enabled by this app's native_api config.
     */
    private fun markConfigSyncComplete(): RootResult =
        root("rm -f '$CONFIG_PENDING'")

    private fun syncConfigDatabase(forceReplace: Boolean = false): RootResult {
        val running = root("pidof honk >/dev/null 2>&1")
        if (!running.ok) {
            return RootResult(0, "配置已保存到文件；Core 当前未运行，已标记为下次启动时导入")
        }
        val pending = root("test -f '$CONFIG_PENDING'")
        val shouldReplace = forceReplace || pending.ok
        if (!shouldReplace) {
            var check: HttpURLConnection? = null
            try {
                check = (URL("http://127.0.0.1:9527/api/v1/config")
                    .openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 1500
                    readTimeout = 4000
                    setRequestProperty("Authorization", "Bearer ${nativeApiSecret()}")
                    setRequestProperty("Cache-Control", "no-store")
                }
                val status = check.responseCode
                val body = (if (status in 200..299) check.inputStream else check.errorStream)
                    ?.bufferedReader()?.use { it.readText() }.orEmpty()
                if (status !in 200..299) {
                    return RootResult(1, "无法确认 Core 配置数据库状态（HTTP $status），为防止覆盖 Doona 配置，已取消导入：${body.take(250)}")
                }
                val store = JSONObject(body).optJSONObject("x-honk")?.optJSONObject("store")
                if (store != null && store.optString("kind") == "db" && store.optBoolean("recorded")) {
                    return RootResult(0, "检测到数据库已有正式活动版本，保留 Doona/Core 配置，不从旧 config.dae 覆盖")
                }
            } catch (error: Exception) {
                return RootResult(1, "无法确认 Core 配置数据库状态，为防止覆盖现有配置，已取消导入：" + (error.message ?: "unknown"))
            } finally {
                check?.disconnect()
            }
        }
        var lastError = "Native API 暂不可用"
        val idempotencyKey = "honk-android-config-${System.currentTimeMillis()}"
        repeat(8) {
            var connection: HttpURLConnection? = null
            try {
                connection = (URL("http://127.0.0.1:9527/api/v1/x-honk/config/import")
                    .openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 1500
                    readTimeout = 5000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("Authorization", "Bearer ${nativeApiSecret()}")
                    setRequestProperty("Idempotency-Key", idempotencyKey)
                }
                connection.outputStream.use { it.write("""{"replace":true}""".toByteArray(Charsets.UTF_8)) }
                val status = connection.responseCode
                val body = (if (status in 200..299) connection.inputStream else connection.errorStream)
                    ?.bufferedReader()?.use { it.readText() }.orEmpty()
                if (status == 202) {
                    val operationId = try { JSONObject(body).optString("operation_id") } catch (_: Exception) { "" }
                    if (operationId.isBlank()) {
                        return RootResult(1, "Core 已接收配置导入，但未返回 operation_id：${body.take(300)}")
                    }
                    repeat(60) {
                        var poll: HttpURLConnection? = null
                        try {
                            poll = (URL("http://127.0.0.1:9527/api/v1/operations/$operationId")
                                .openConnection() as HttpURLConnection).apply {
                                requestMethod = "GET"
                                connectTimeout = 1500
                                readTimeout = 3000
                                setRequestProperty("Authorization", "Bearer ${nativeApiSecret()}")
                            }
                            val pollStatus = poll.responseCode
                            val pollBody = (if (pollStatus in 200..299) poll.inputStream else poll.errorStream)
                                ?.bufferedReader()?.use { it.readText() }.orEmpty()
                            if (pollStatus !in 200..299) {
                                lastError = "操作状态查询 HTTP $pollStatus: ${pollBody.take(250)}"
                            } else {
                                val result = JSONObject(pollBody)
                                when (result.optString("status")) {
                                    "succeeded" -> {
                                        val cleared = markConfigSyncComplete()
                                        return RootResult(cleared.code, "配置已导入并激活到 Core 数据库活动版本" + if (!cleared.ok) "\n清除待导入标记失败：${cleared.output}" else "")
                                    }
                                    "failed" -> {
                                        val error = result.optJSONObject("error")
                                        return RootResult(1, "Core 配置导入失败：${error?.optString("message") ?: pollBody.take(300)}")
                                    }
                                }
                            }
                        } catch (error: Exception) {
                            lastError = error.message ?: error.javaClass.simpleName
                        } finally {
                            poll?.disconnect()
                        }
                        try { Thread.sleep(500) } catch (_: InterruptedException) {
                            Thread.currentThread().interrupt()
                            return RootResult(1, "等待 Core 配置导入完成时被中断")
                        }
                    }
                    return RootResult(1, "Core 已接收配置导入，但等待激活超时：$lastError")
                }
                lastError = "HTTP $status: " + body.take(300)
                if (status in 400..499) return RootResult(1, "配置文件已保存，但 Core 数据库同步被拒绝：$lastError")
            } catch (error: Exception) {
                lastError = error.message ?: error.javaClass.simpleName
            } finally {
                connection?.disconnect()
            }
            try { Thread.sleep(500) } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return RootResult(1, "等待 Core 数据库同步时被中断")
            }
        }
        return RootResult(1, "配置文件已保存，但 Core 数据库尚未同步：$lastError。下次从应用启动服务时会再次同步。")
    }

    fun validateConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val normalized = normalizeConfigContent(content)
            ?: return RootResult(1, "配置校检失败：未找到 global.data_dir，请补充 data_dir 配置")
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

    private fun isNativeApiWriteAuthFailure(message: String): Boolean {
        val lower = message.lowercase()
        return lower.contains("http 401") || lower.contains("http 403") ||
            lower.contains("configuration administration requires") ||
            lower.contains("config_write") ||
            lower.contains("bearer secret") ||
            lower.contains("anonymous loopback is read-only")
    }

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val normalizedContent = normalizeConfigContent(content)
            ?: return RootResult(1, "保存失败：未找到 global.data_dir")
        val validation = validateConfig(normalizedContent)
        if (!validation.ok) {
            return validation.copy(output = "配置校检失败，未修改现有配置：\n" + validation.output)
        }
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(normalizedContent)
            val saved = root(
                """
                set -eu
                if [ -f '$CONFIG' ]; then cp -p '$CONFIG' '$CONFIG.bak'; fi
                cp ${q(staged.absolutePath)} '$CONFIG.new'
                chmod 0600 '$CONFIG.new'
                mv -f '$CONFIG.new' '$CONFIG'
                : > '$CONFIG_PENDING'
                chmod 0600 '$CONFIG_PENDING'
                echo '配置已保存，旧配置备份为 config.dae.bak；已登记数据库同步任务'
                """.trimIndent()
            )
            if (!saved.ok) return saved
            val normalized = normalizeDataDir()
            if (!normalized.ok) return normalized
            var synced = syncConfigDatabase(forceReplace = true)
            var recoveryOutput = ""
            // A running Core may have been started before this app installed its
            // authenticated config_write credentials. Read-only export can still
            // work in that state, while config/import is rejected (401/403).
            // Restart once through boxctl so the persisted bearer secret and
            // config_write=true are loaded, then retry via start()'s pending import.
            if (!synced.ok && isNativeApiWriteAuthFailure(synced.output)) {
                val recovered = restart()
                if (recovered.ok) {
                    synced = RootResult(0, "已补齐 Native API 配置写入授权，并在受控重启后将配置导入活动数据库")
                    recoveryOutput = recovered.output
                } else {
                    recoveryOutput = "自动恢复配置写入授权失败；新配置仍保存在 config.dae，旧配置备份为 config.dae.bak。\n" + recovered.output
                }
            }
            val syncOutput = if (synced.ok) {
                synced.output
            } else {
                synced.output + "\n新配置文件已保存；Core 活动数据库尚未确认更新，未继续重启以避免反复中断网络。"
            }
            RootResult(
                synced.code,
                listOf("配置校检通过", saved.output, normalized.output, syncOutput, recoveryOutput)
                    .filter { it.isNotBlank() }.joinToString("\n")
            )
        } catch (error: Exception) {
            RootResult(1, "保存配置失败：" + (error.message ?: "unknown"))
        }
    }
    fun readWifiSettings(): Pair<RootResult, WifiServiceSettings> {
        val context = appContext ?: return Pair(RootResult(1, "应用运行环境尚未初始化"), WifiServiceSettings())
        return DatabaseBootstrap.readWifiSettings(context, HOME)
    }

    fun saveWifiSettings(settings: WifiServiceSettings): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val saved = DatabaseBootstrap.saveWifiSettings(context, HOME, settings)
        if (!saved.ok) return saved
        val monitor = root("$BOXCTL --home $HOME monitor restart")
        return RootResult(monitor.code, listOf(saved.output, monitor.output).filter { it.isNotBlank() }.joinToString("\n"))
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
