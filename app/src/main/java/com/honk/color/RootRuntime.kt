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
        return started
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

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val normalizedContent = normalizeConfigContent(content)
            ?: return RootResult(1, "保存失败：未找到 global.data_dir")
        val validation = validateConfig(normalizedContent)
        if (!validation.ok) {
            return validation.copy(output = "配置校检失败，未修改现有配置：\n" + validation.output)
        }

        val previousProcess = root("pidof honk")
        val previousPids = if (previousProcess.ok) previousProcess.output.trim().split(Regex("\\s+")).filter { it.isNotBlank() }.toSet() else emptySet()
        val wasRunning = previousPids.isNotEmpty()
        val staged = File(context.filesDir, "config.dae")
        val rollbackPath = "$CONFIG.rollback"
        return try {
            staged.writeText(normalizedContent)

            // Keep both a user-visible backup and a transaction snapshot. The
            // latter survives start()'s Native API normalization and is used
            // only if the candidate cannot be started.
            val prepared = root(
                """
                set -eu
                test -s '$CONFIG' || { echo '当前 config.dae 不存在'; exit 1; }
                cp -p '$CONFIG' '$CONFIG.bak'
                cp -p '$CONFIG' '$rollbackPath'
                cp ${q(staged.absolutePath)} '$CONFIG.new'
                chmod 0600 '$CONFIG.new'
                echo '新配置已校检并暂存'
                """.trimIndent()
            )
            if (!prepared.ok) return prepared

            if (wasRunning) {
                val stopped = stop()
                if (!stopped.ok) {
                    root("rm -f '$CONFIG.new' '$rollbackPath'")
                    return RootResult(stopped.code, "停止现有 Core 失败，配置未替换：\n" + stopped.output)
                }
            }

            val installed = root(
                """
                set -eu
                mv -f '$CONFIG.new' '$CONFIG'
                chmod 0600 '$CONFIG'
                """.trimIndent()
            )
            if (!installed.ok) {
                root("rm -f '$CONFIG.new'")
                if (wasRunning) start()
                root("rm -f '$rollbackPath'")
                return installed
            }

            val normalized = normalizeDataDir()
            if (!normalized.ok) {
                val restored = root(
                    """
                    set -eu
                    cp -p '$rollbackPath' '$CONFIG.restore.new'
                    chmod 0600 '$CONFIG.restore.new'
                    mv -f '$CONFIG.restore.new' '$CONFIG'
                    rm -f '$rollbackPath'
                    """.trimIndent()
                )
                val restarted = if (wasRunning && restored.ok) start() else RootResult(0, "")
                return RootResult(
                    1,
                    "新配置处理失败，" + if (restored.ok && (!wasRunning || restarted.ok)) {
                        "已恢复旧配置" + if (wasRunning) "并重新启动 Core" else ""
                    } else {
                        "旧配置恢复或重新启动失败，请检查运行日志"
                    } + "\n" + normalized.output + "\n" + restored.output + "\n" + restarted.output
                )
            }

            if (wasRunning) {
                val started = start()
                val verification = if (started.ok) verifyAppliedProcess(previousPids) else RootResult(1, "Core 启动命令失败")
                val applied = if (!started.ok) started else if (!verification.ok) {
                    RootResult(1, "Core 启动命令返回成功，但未能确认新配置对应的进程已启动：\n" + verification.output)
                } else {
                    RootResult(0, listOf(started.output, verification.output).filter { it.isNotBlank() }.joinToString("\n"))
                }
                if (!applied.ok) {
                    // A failed candidate must never leave the service stopped
                    // with an unverified config. Restore the previous file and
                    // make one attempt to bring the previous runtime back.
                    stop()
                    if (root("pidof honk >/dev/null 2>&1").ok) {
                        return RootResult(
                            1,
                            "新配置启动失败，且 Core 未能确认停止；为避免覆盖正在运行的配置，保留当前文件。请检查运行日志。\n" +
                                applied.output
                        )
                    }
                    val restored = root(
                        """
                        set -eu
                        cp -p '$rollbackPath' '$CONFIG.restore.new'
                        chmod 0600 '$CONFIG.restore.new'
                        mv -f '$CONFIG.restore.new' '$CONFIG'
                        rm -f '$rollbackPath'
                        """.trimIndent()
                    )
                    val restarted = if (restored.ok) start() else RootResult(1, "旧配置恢复失败")
                    return RootResult(
                        1,
                        if (restored.ok && restarted.ok) {
                            "新配置启动失败，已恢复旧配置并重新启动 Core。\n" + applied.output
                        } else {
                            "新配置启动失败，旧配置恢复或重新启动失败，请检查运行日志。\n" +
                                applied.output + "\n" + restored.output + "\n" + restarted.output
                        }
                    )
                }
                root("rm -f '$rollbackPath'")
                RootResult(
                    0,
                    listOf("配置校检通过", "配置已保存并应用", normalized.output, applied.output)
                        .filter { it.isNotBlank() }.joinToString("\n")
                )
            } else {
                root("rm -f '$rollbackPath'")
                RootResult(
                    0,
                    listOf("配置校检通过", "配置已保存；Core 当前未运行，下次启动将直接读取 config.dae", normalized.output)
                        .filter { it.isNotBlank() }.joinToString("\n")
                )
            }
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
              pid="$(pidof honk 2>/dev/null || true)"
              if [ -n "${'$'}pid" ]; then
                set -- ${'$'}pid
                [ "${'$'}#" -eq 1 ] || { echo "检测到多个 Honk 进程：${'$'}pid"; exit 1; }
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
