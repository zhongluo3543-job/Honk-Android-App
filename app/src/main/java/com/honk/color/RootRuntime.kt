package com.honk.color

import android.content.Context
import java.io.File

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
        val runtimeDir = File(context.filesDir, "runtime").apply { mkdirs() }
        val core = File(runtimeDir, "honk-core")
        val boxctl = File(runtimeDir, "boxctl")
        val boxbpf = File(runtimeDir, "boxbpf")
        val config = File(runtimeDir, "config.example.dae")
        try {
            copyAsset(context, "runtime/honk-core", core)
            copyAsset(context, "runtime/boxctl", boxctl)
            copyAsset(context, "runtime/boxbpf", boxbpf)
            val template = context.assets.open("runtime/config.example.dae")
                .bufferedReader().use { it.readText() }
                .replace(
                    Regex("data_dir\\s*:\\s*.*"),
                    "data_dir: '$DATA_DIR'"
                )
            config.writeText(template)
        } catch (error: Exception) {
            return RootResult(1, "APK 内置运行文件缺失：" + (error.message ?: "unknown"))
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
              cp ${q(config.absolutePath)} '$HOME/config.dae.new'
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

        val dataDirMigration = normalizeDataDir()
        if (!dataDirMigration.ok) return dataDirMigration
        // Stop only a legacy process whose argv[0] is this app's old honk-core path.
        val legacyCore = stopLegacyCore()
        if (!legacyCore.ok) return legacyCore
        val database = DatabaseBootstrap.ensure(context, HOME, BIN)
        if (!database.ok) return database
        val legacyCleanup = if (legacyCore.output.contains("legacy_core_stopped=yes")) {
            root("$BOXCTL --home $HOME --core honk --bin-path $CORE_ENTRY --config $CONFIG down")
        } else {
            RootResult(0, "")
        }
        if (!legacyCleanup.ok) return legacyCleanup
        val bootService = installBootService()
        if (!bootService.ok) return bootService
        val monitor = root(
            """
            if awk '!/^[[:space:]]*#/ { sub(/[[:space:]]+#.*/, ""); print }' '$HOME/config.dae' | grep -Eiq 'your-password|your-subscription-url|00000000-0000-0000-0000-000000000000|@(hk|tw|sg|jp|us|cdn)[.]example[.]com'; then
              echo '示例配置尚未替换；已安装开机服务，等待有效 Honk 配置'
              exit 0
            fi
            '$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk' --config '$HOME/config.dae' boot
            """.trimIndent()
        )
        return RootResult(
            monitor.code,
            listOf(deployed.output, dataDirMigration.output, legacyCore.output, database.output, legacyCleanup.output, bootService.output, monitor.output)
                .filter { it.isNotBlank() }.joinToString("\n")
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

    /**
     * Retire only a legacy process launched with this app's old honk-core argv[0].
     * Other Honk installations are left untouched.
     */
    private fun stopLegacyCore(): RootResult {
        val corePath = q(CORE)
        val d = '$'
        return root(
            """
            set -eu
            found=0
            for proc in /proc/[0-9]*; do
              [ -r "${d}proc/cmdline" ] || continue
              pid="${d}{proc##*/}"
              first="${d}(tr '\000' '\n' < "${d}proc/cmdline" 2>/dev/null | head -n 1 || true)"
              [ "${d}first" = $corePath ] || continue
              found=1
              echo "Stopping previous Honk process ${d}pid"
              kill -TERM "${d}pid" 2>/dev/null || true
              n=0
              while [ "${d}n" -lt 30 ]; do
                [ -d "${d}proc" ] || break
                current="${d}(tr '\000' '\n' < "${d}proc/cmdline" 2>/dev/null | head -n 1 || true)"
                [ "${d}current" = $corePath ] || break
                sleep 0.1
                n=${d}((n + 1))
              done
              if [ -d "${d}proc" ]; then
                current="${d}(tr '\000' '\n' < "${d}proc/cmdline" 2>/dev/null | head -n 1 || true)"
                if [ "${d}current" = $corePath ]; then
                  kill -KILL "${d}pid" 2>/dev/null || true
                  sleep 0.1
                  current="${d}(tr '\000' '\n' < "${d}proc/cmdline" 2>/dev/null | head -n 1 || true)"
                  [ "${d}current" != $corePath ] || { echo '无法安全停止旧 Honk Core 进程'; exit 1; }
                fi
              fi
              echo 'legacy_core_stopped=yes'
            done
            if [ "${d}found" -eq 0 ]; then echo 'legacy_core_stopped=no'; fi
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
            "$BOXCTL --home $HOME --core honk --bin-path $CORE_ENTRY --config $CONFIG status && " +
                "$BOXCTL --home $HOME monitor status"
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

    fun start(): RootResult = root(
        """
        test -x '$BIN/boxctl' || { echo 'boxctl 未安装，请重新打开应用部署运行文件'; exit 1; }
        test -x '$BIN/honk-core' || { echo 'honk-core 未安装'; exit 1; }
        test -x '$BIN/boxbpf' || { echo 'boxbpf 未安装，请重新打开应用部署运行文件'; exit 1; }
        test -s '$HOME/config.dae' || { echo '缺少 config.dae'; exit 1; }
        if awk '!/^[[:space:]]*#/ { sub(/[[:space:]]+#.*/, ""); print }' '$HOME/config.dae' | grep -Eiq 'your-password|your-subscription-url|00000000-0000-0000-0000-000000000000|@(hk|tw|sg|jp|us|cdn)[.]example[.]com'; then
          echo '当前仍是示例配置，请先在配置页替换示例节点或订阅信息'
          exit 2
        fi
        '$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk' --config '$HOME/config.dae' boot
        """.trimIndent()
    )

    fun stop(): RootResult = root(
        "$BOXCTL --home $HOME --core honk --bin-path $CORE_ENTRY --config $CONFIG down"
    )

    fun readConfig(): RootResult = root(
        "if [ -f '$CONFIG' ]; then cat '$CONFIG'; else echo '配置文件不存在'; exit 1; fi"
    )

    private fun normalizeConfigContent(content: String): String? {
        val dataDir = Regex("(?m)^([\\t ]*data_dir[\\t ]*:[\\t ]*).*$")
        val match = dataDir.find(content) ?: return null
        val normalizedLine = match.groupValues[1] + "'$DATA_DIR'"
        return content.replaceRange(match.range, normalizedLine)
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
                mkdir -p "${'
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
                echo '配置已保存，旧配置备份为 config.dae.bak'
                """.trimIndent()
            )
            if (!saved.ok) return saved
            val normalized = normalizeDataDir()
            RootResult(
                normalized.code,
                listOf("配置校检通过", saved.output, normalized.output)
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
        return RootResult(monitor.code, listOf(saved.output, monitor.output).filter { it.isNotBlank() }.joinToString("\\n"))
    }

    fun readLogs(): RootResult = root(
        """
        found=0
        for f in '$HOME'/run/*.log '$HOME'/*.log; do
          [ -f "${'$'}f" ] || continue
          found=1
          echo "===== ${'$'}f ====="
          tail -n 250 "${'$'}f"
        done
        if [ "${'$'}found" -eq 0 ]; then echo '暂未找到运行日志'; fi
        """.trimIndent()
    )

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
}RUN_DIR"
                chmod 0700 "${'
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
                echo '配置已保存，旧配置备份为 config.dae.bak'
                """.trimIndent()
            )
            if (!saved.ok) return saved
            val normalized = normalizeDataDir()
            RootResult(
                normalized.code,
                listOf("配置校检通过", saved.output, normalized.output)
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
        return RootResult(monitor.code, listOf(saved.output, monitor.output).filter { it.isNotBlank() }.joinToString("\\n"))
    }

    fun readLogs(): RootResult = root(
        """
        found=0
        for f in '$HOME'/run/*.log '$HOME'/*.log; do
          [ -f "${'$'}f" ] || continue
          found=1
          echo "===== ${'$'}f ====="
          tail -n 250 "${'$'}f"
        done
        if [ "${'$'}found" -eq 0 ]; then echo '暂未找到运行日志'; fi
        """.trimIndent()
    )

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
}RUN_DIR"
                test -d "${'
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
                echo '配置已保存，旧配置备份为 config.dae.bak'
                """.trimIndent()
            )
            if (!saved.ok) return saved
            val normalized = normalizeDataDir()
            RootResult(
                normalized.code,
                listOf("配置校检通过", saved.output, normalized.output)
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
        return RootResult(monitor.code, listOf(saved.output, monitor.output).filter { it.isNotBlank() }.joinToString("\\n"))
    }

    fun readLogs(): RootResult = root(
        """
        found=0
        for f in '$HOME'/run/*.log '$HOME'/*.log; do
          [ -f "${'$'}f" ] || continue
          found=1
          echo "===== ${'$'}f ====="
          tail -n 250 "${'$'}f"
        done
        if [ "${'$'}found" -eq 0 ]; then echo '暂未找到运行日志'; fi
        """.trimIndent()
    )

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
}RUN_DIR" && test -w "${'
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
                echo '配置已保存，旧配置备份为 config.dae.bak'
                """.trimIndent()
            )
            if (!saved.ok) return saved
            val normalized = normalizeDataDir()
            RootResult(
                normalized.code,
                listOf("配置校检通过", saved.output, normalized.output)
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
        return RootResult(monitor.code, listOf(saved.output, monitor.output).filter { it.isNotBlank() }.joinToString("\\n"))
    }

    fun readLogs(): RootResult = root(
        """
        found=0
        for f in '$HOME'/run/*.log '$HOME'/*.log; do
          [ -f "${'$'}f" ] || continue
          found=1
          echo "===== ${'$'}f ====="
          tail -n 250 "${'$'}f"
        done
        if [ "${'$'}found" -eq 0 ]; then echo '暂未找到运行日志'; fi
        """.trimIndent()
    )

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
}RUN_DIR" || { echo "校检临时目录不可写：${'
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
                echo '配置已保存，旧配置备份为 config.dae.bak'
                """.trimIndent()
            )
            if (!saved.ok) return saved
            val normalized = normalizeDataDir()
            RootResult(
                normalized.code,
                listOf("配置校检通过", saved.output, normalized.output)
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
        return RootResult(monitor.code, listOf(saved.output, monitor.output).filter { it.isNotBlank() }.joinToString("\\n"))
    }

    fun readLogs(): RootResult = root(
        """
        found=0
        for f in '$HOME'/run/*.log '$HOME'/*.log; do
          [ -f "${'$'}f" ] || continue
          found=1
          echo "===== ${'$'}f ====="
          tail -n 250 "${'$'}f"
        done
        if [ "${'$'}found" -eq 0 ]; then echo '暂未找到运行日志'; fi
        """.trimIndent()
    )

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
}RUN_DIR"; exit 1; }
                candidate=$(mktemp "${'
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
                echo '配置已保存，旧配置备份为 config.dae.bak'
                """.trimIndent()
            )
            if (!saved.ok) return saved
            val normalized = normalizeDataDir()
            RootResult(
                normalized.code,
                listOf("配置校检通过", saved.output, normalized.output)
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
        return RootResult(monitor.code, listOf(saved.output, monitor.output).filter { it.isNotBlank() }.joinToString("\\n"))
    }

    fun readLogs(): RootResult = root(
        """
        found=0
        for f in '$HOME'/run/*.log '$HOME'/*.log; do
          [ -f "${'$'}f" ] || continue
          found=1
          echo "===== ${'$'}f ====="
          tail -n 250 "${'$'}f"
        done
        if [ "${'$'}found" -eq 0 ]; then echo '暂未找到运行日志'; fi
        """.trimIndent()
    )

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
}RUN_DIR/config-check.XXXXXX")
                trap 'rm -f "${'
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
                echo '配置已保存，旧配置备份为 config.dae.bak'
                """.trimIndent()
            )
            if (!saved.ok) return saved
            val normalized = normalizeDataDir()
            RootResult(
                normalized.code,
                listOf("配置校检通过", saved.output, normalized.output)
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
        return RootResult(monitor.code, listOf(saved.output, monitor.output).filter { it.isNotBlank() }.joinToString("\\n"))
    }

    fun readLogs(): RootResult = root(
        """
        found=0
        for f in '$HOME'/run/*.log '$HOME'/*.log; do
          [ -f "${'$'}f" ] || continue
          found=1
          echo "===== ${'$'}f ====="
          tail -n 250 "${'$'}f"
        done
        if [ "${'$'}found" -eq 0 ]; then echo '暂未找到运行日志'; fi
        """.trimIndent()
    )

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
}candidate"' EXIT
                cp ${q(staged.absolutePath)} "${'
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
                echo '配置已保存，旧配置备份为 config.dae.bak'
                """.trimIndent()
            )
            if (!saved.ok) return saved
            val normalized = normalizeDataDir()
            RootResult(
                normalized.code,
                listOf("配置校检通过", saved.output, normalized.output)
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
        return RootResult(monitor.code, listOf(saved.output, monitor.output).filter { it.isNotBlank() }.joinToString("\\n"))
    }

    fun readLogs(): RootResult = root(
        """
        found=0
        for f in '$HOME'/run/*.log '$HOME'/*.log; do
          [ -f "${'$'}f" ] || continue
          found=1
          echo "===== ${'$'}f ====="
          tail -n 250 "${'$'}f"
        done
        if [ "${'$'}found" -eq 0 ]; then echo '暂未找到运行日志'; fi
        """.trimIndent()
    )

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
}candidate"
                chmod 0600 "${'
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
                echo '配置已保存，旧配置备份为 config.dae.bak'
                """.trimIndent()
            )
            if (!saved.ok) return saved
            val normalized = normalizeDataDir()
            RootResult(
                normalized.code,
                listOf("配置校检通过", saved.output, normalized.output)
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
        return RootResult(monitor.code, listOf(saved.output, monitor.output).filter { it.isNotBlank() }.joinToString("\\n"))
    }

    fun readLogs(): RootResult = root(
        """
        found=0
        for f in '$HOME'/run/*.log '$HOME'/*.log; do
          [ -f "${'$'}f" ] || continue
          found=1
          echo "===== ${'$'}f ====="
          tail -n 250 "${'$'}f"
        done
        if [ "${'$'}found" -eq 0 ]; then echo '暂未找到运行日志'; fi
        """.trimIndent()
    )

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
}candidate"
                set +e
                HONK_RUN_DIR='/data/adb/honk-only/run' HONK_RECORD_ALWAYS=1 SSL_CERT_DIR='/apex/com.android.conscrypt/cacerts' '$CORE' -t -d '/data/adb/honk-only/honk' -f "${'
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
                echo '配置已保存，旧配置备份为 config.dae.bak'
                """.trimIndent()
            )
            if (!saved.ok) return saved
            val normalized = normalizeDataDir()
            RootResult(
                normalized.code,
                listOf("配置校检通过", saved.output, normalized.output)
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
        return RootResult(monitor.code, listOf(saved.output, monitor.output).filter { it.isNotBlank() }.joinToString("\\n"))
    }

    fun readLogs(): RootResult = root(
        """
        found=0
        for f in '$HOME'/run/*.log '$HOME'/*.log; do
          [ -f "${'$'}f" ] || continue
          found=1
          echo "===== ${'$'}f ====="
          tail -n 250 "${'$'}f"
        done
        if [ "${'$'}found" -eq 0 ]; then echo '暂未找到运行日志'; fi
        """.trimIndent()
    )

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
}candidate"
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
                echo '配置已保存，旧配置备份为 config.dae.bak'
                """.trimIndent()
            )
            if (!saved.ok) return saved
            val normalized = normalizeDataDir()
            RootResult(
                normalized.code,
                listOf("配置校检通过", saved.output, normalized.output)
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
        return RootResult(monitor.code, listOf(saved.output, monitor.output).filter { it.isNotBlank() }.joinToString("\\n"))
    }

    fun readLogs(): RootResult = root(
        """
        found=0
        for f in '$HOME'/run/*.log '$HOME'/*.log; do
          [ -f "${'$'}f" ] || continue
          found=1
          echo "===== ${'$'}f ====="
          tail -n 250 "${'$'}f"
        done
        if [ "${'$'}found" -eq 0 ]; then echo '暂未找到运行日志'; fi
        """.trimIndent()
    )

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
