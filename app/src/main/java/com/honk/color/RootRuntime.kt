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
        val config = File(runtimeDir, "config.example.dae")
        try {
            copyAsset(context, "runtime/honk-core", core)
            copyAsset(context, "runtime/boxctl", boxctl)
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
            # boxctl validates /proc process identity as "honk"; launch through this alias.
            ln -sfn honk-core '$BIN/honk'
            if [ ! -s '$HOME/config.dae' ]; then
              cp ${q(config.absolutePath)} '$HOME/config.dae.new'
              chmod 0600 '$HOME/config.dae.new'
              mv -f '$HOME/config.dae.new' '$HOME/config.dae'
            fi
            printf '%s\n' 'Honk 运行文件已部署'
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
     * One-time migration for processes launched by earlier builds using
     * bin/honk-core directly. boxctl identifies this core as "honk", so
     * leave unrelated Honk installations untouched and stop only this exact argv[0].
     */
    private fun stopLegacyCore(): RootResult {
        val corePath = q(CORE)
        return root(
            """
            set -eu
            found=0
            for proc in /proc/[0-9]*; do
              [ -r "${'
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

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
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
            normalized.copy(
                output = listOf(saved.output, normalized.output)
                    .filter { it.isNotBlank() }.joinToString("\n")
            )
        } catch (error: Exception) {
            RootResult(1, "保存配置失败：" + (error.message ?: "unknown"))
        }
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
}proc/cmdline" ] || continue
              pid="${'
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

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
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
            normalized.copy(
                output = listOf(saved.output, normalized.output)
                    .filter { it.isNotBlank() }.joinToString("\n")
            )
        } catch (error: Exception) {
            RootResult(1, "保存配置失败：" + (error.message ?: "unknown"))
        }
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
}{proc##*/}"
              first="${'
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

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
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
            normalized.copy(
                output = listOf(saved.output, normalized.output)
                    .filter { it.isNotBlank() }.joinToString("\n")
            )
        } catch (error: Exception) {
            RootResult(1, "保存配置失败：" + (error.message ?: "unknown"))
        }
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
}(tr '\\000' '\\n' < "${'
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

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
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
            normalized.copy(
                output = listOf(saved.output, normalized.output)
                    .filter { it.isNotBlank() }.joinToString("\n")
            )
        } catch (error: Exception) {
            RootResult(1, "保存配置失败：" + (error.message ?: "unknown"))
        }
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
}proc/cmdline" 2>/dev/null | head -n 1 || true)"
              [ "${'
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

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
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
            normalized.copy(
                output = listOf(saved.output, normalized.output)
                    .filter { it.isNotBlank() }.joinToString("\n")
            )
        } catch (error: Exception) {
            RootResult(1, "保存配置失败：" + (error.message ?: "unknown"))
        }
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
}first" = $corePath ] || continue
              found=1
              echo "Stopping previous Honk process ${'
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

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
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
            normalized.copy(
                output = listOf(saved.output, normalized.output)
                    .filter { it.isNotBlank() }.joinToString("\n")
            )
        } catch (error: Exception) {
            RootResult(1, "保存配置失败：" + (error.message ?: "unknown"))
        }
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
}pid"
              kill -TERM "${'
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

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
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
            normalized.copy(
                output = listOf(saved.output, normalized.output)
                    .filter { it.isNotBlank() }.joinToString("\n")
            )
        } catch (error: Exception) {
            RootResult(1, "保存配置失败：" + (error.message ?: "unknown"))
        }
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
}pid" 2>/dev/null || true
              n=0
              while [ "${'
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

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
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
            normalized.copy(
                output = listOf(saved.output, normalized.output)
                    .filter { it.isNotBlank() }.joinToString("\n")
            )
        } catch (error: Exception) {
            RootResult(1, "保存配置失败：" + (error.message ?: "unknown"))
        }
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
}n" -lt 30 ]; do
                [ -d "${'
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

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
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
            normalized.copy(
                output = listOf(saved.output, normalized.output)
                    .filter { it.isNotBlank() }.joinToString("\n")
            )
        } catch (error: Exception) {
            RootResult(1, "保存配置失败：" + (error.message ?: "unknown"))
        }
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
}proc" ] || break
                current="${'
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

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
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
            normalized.copy(
                output = listOf(saved.output, normalized.output)
                    .filter { it.isNotBlank() }.joinToString("\n")
            )
        } catch (error: Exception) {
            RootResult(1, "保存配置失败：" + (error.message ?: "unknown"))
        }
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
}(tr '\\000' '\\n' < "${'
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

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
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
            normalized.copy(
                output = listOf(saved.output, normalized.output)
                    .filter { it.isNotBlank() }.joinToString("\n")
            )
        } catch (error: Exception) {
            RootResult(1, "保存配置失败：" + (error.message ?: "unknown"))
        }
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
}proc/cmdline" 2>/dev/null | head -n 1 || true)"
                [ "${'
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

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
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
            normalized.copy(
                output = listOf(saved.output, normalized.output)
                    .filter { it.isNotBlank() }.joinToString("\n")
            )
        } catch (error: Exception) {
            RootResult(1, "保存配置失败：" + (error.message ?: "unknown"))
        }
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
}current" = $corePath ] || break
                sleep 0.1
                n=${'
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

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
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
            normalized.copy(
                output = listOf(saved.output, normalized.output)
                    .filter { it.isNotBlank() }.joinToString("\n")
            )
        } catch (error: Exception) {
            RootResult(1, "保存配置失败：" + (error.message ?: "unknown"))
        }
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
}((n + 1))
              done
              if [ -d "${'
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

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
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
            normalized.copy(
                output = listOf(saved.output, normalized.output)
                    .filter { it.isNotBlank() }.joinToString("\n")
            )
        } catch (error: Exception) {
            RootResult(1, "保存配置失败：" + (error.message ?: "unknown"))
        }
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
}proc" ]; then
                current="${'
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

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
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
            normalized.copy(
                output = listOf(saved.output, normalized.output)
                    .filter { it.isNotBlank() }.joinToString("\n")
            )
        } catch (error: Exception) {
            RootResult(1, "保存配置失败：" + (error.message ?: "unknown"))
        }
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
}(tr '\\000' '\\n' < "${'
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

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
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
            normalized.copy(
                output = listOf(saved.output, normalized.output)
                    .filter { it.isNotBlank() }.joinToString("\n")
            )
        } catch (error: Exception) {
            RootResult(1, "保存配置失败：" + (error.message ?: "unknown"))
        }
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
}proc/cmdline" 2>/dev/null | head -n 1 || true)"
                if [ "${'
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

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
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
            normalized.copy(
                output = listOf(saved.output, normalized.output)
                    .filter { it.isNotBlank() }.joinToString("\n")
            )
        } catch (error: Exception) {
            RootResult(1, "保存配置失败：" + (error.message ?: "unknown"))
        }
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
}current" = $corePath ]; then kill -KILL "${'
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

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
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
            normalized.copy(
                output = listOf(saved.output, normalized.output)
                    .filter { it.isNotBlank() }.joinToString("\n")
            )
        } catch (error: Exception) {
            RootResult(1, "保存配置失败：" + (error.message ?: "unknown"))
        }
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
}pid" 2>/dev/null || true; fi
              fi
              echo 'legacy_core_stopped=yes'
            done
            if [ "${'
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

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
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
            normalized.copy(
                output = listOf(saved.output, normalized.output)
                    .filter { it.isNotBlank() }.joinToString("\n")
            )
        } catch (error: Exception) {
            RootResult(1, "保存配置失败：" + (error.message ?: "unknown"))
        }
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
}found" -eq 0 ]; then echo 'legacy_core_stopped=no'; fi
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

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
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
            normalized.copy(
                output = listOf(saved.output, normalized.output)
                    .filter { it.isNotBlank() }.joinToString("\n")
            )
        } catch (error: Exception) {
            RootResult(1, "保存配置失败：" + (error.message ?: "unknown"))
        }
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
