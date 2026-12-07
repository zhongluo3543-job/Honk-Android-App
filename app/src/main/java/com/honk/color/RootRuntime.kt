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
                    Regex("data_dir\\s*:\\s*'[^']*'"),
                    "data_dir: '$HOME/data'"
                )
            config.writeText(template)
        } catch (error: Exception) {
            return RootResult(1, "APK 内置运行文件缺失：" + (error.message ?: "unknown"))
        }

        val script = """
            set -eu
            mkdir -p '$HOME/bin' '$HOME/run' '$HOME/data'
            chmod 0700 '$HOME' '$HOME/run' '$HOME/data'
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
            if [ ! -s '$HOME/config.dae' ]; then
              cp ${q(config.absolutePath)} '$HOME/config.dae.new'
              chmod 0600 '$HOME/config.dae.new'
              mv -f '$HOME/config.dae.new' '$HOME/config.dae'
            fi
            printf '%s\n' 'Honk 运行文件已部署'
        """.trimIndent()
        val deployed = root(script)
        if (!deployed.ok) return deployed
        val database = DatabaseBootstrap.ensure(context, HOME, BIN)
        if (!database.ok) return database
        val bootService = installBootService()
        if (!bootService.ok) return bootService
        val monitor = root(
            """
            if awk '!/^[[:space:]]*#/ { sub(/[[:space:]]+#.*/, ""); print }' '$HOME/config.dae' | grep -Eiq 'your-password|your-subscription-url|00000000-0000-0000-0000-000000000000|@(hk|tw|sg|jp|us|cdn)[.]example[.]com'; then
              echo '示例配置尚未替换；已安装开机服务，等待有效 Honk 配置'
              exit 0
            fi
            '$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' boot
            """.trimIndent()
        )
        return RootResult(
            monitor.code,
            listOf(deployed.output, database.output, bootService.output, monitor.output)
                .filter { it.isNotBlank() }.joinToString("\n")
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
        /data/adb/honk-only/bin/boxctl --home /data/adb/honk-only --core honk --bin-path /data/adb/honk-only/bin/honk-core --config /data/adb/honk-only/config.dae boot >> /data/adb/honk-only/run/boot.log 2>&1
        HONK_BOOT_EOF
        chmod 0755 '$BOOT_SERVICE.new'
        mv -f '$BOOT_SERVICE.new' '$BOOT_SERVICE'
        echo '已安装开机自动服务控制入口'
        """.trimIndent()
    )

    fun status(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' status && " +
            "'$BIN/boxctl' --home '$HOME' monitor status"
    )

    fun start(): RootResult = root(
        """
        test -x '$BIN/boxctl' || { echo 'boxctl 未安装，请重新打开应用部署运行文件'; exit 1; }
        test -x '$BIN/honk-core' || { echo 'honk-core 未安装'; exit 1; }
        test -s '$HOME/config.dae' || { echo '缺少 config.dae'; exit 1; }
        if awk '!/^[[:space:]]*#/ { sub(/[[:space:]]+#.*/, ""); print }' '$HOME/config.dae' | grep -Eiq 'your-password|your-subscription-url|00000000-0000-0000-0000-000000000000|@(hk|tw|sg|jp|us|cdn)[.]example[.]com'; then
          echo '当前仍是示例配置，请先在配置页替换示例节点或订阅信息'
          exit 2
        fi
        '$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' boot
        """.trimIndent()
    )

    fun stop(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' down"
    )

    fun readConfig(): RootResult = root(
        "if [ -f '$HOME/config.dae' ]; then cat '$HOME/config.dae'; else echo '配置文件不存在'; exit 1; fi"
    )

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
            root(
                "if [ -f '$HOME/config.dae' ]; then cp '$HOME/config.dae' '$HOME/config.dae.bak'; fi; " +
                    "cp ${q(staged.absolutePath)} '$HOME/config.dae.new'; " +
                    "chmod 0600 '$HOME/config.dae.new'; mv -f '$HOME/config.dae.new' '$HOME/config.dae'; " +
                    "echo '配置已保存，旧配置备份为 config.dae.bak'"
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
 }H/bin/boxctl"
        [ -x "${'$' }B" ] || exit 0
        while [ "${'$' }(getprop sys.boot_completed)" != "1" ]; do sleep 2; done
        sleep 2
        mkdir -p "${'$' }H/run"
        "${'$' }B" --home "$H" --core honk --bin-path "${'$' }H/bin/honk-core" --config "${'$' }H/config.dae" boot >> "${'$' }H/run/boot.log" 2>&1
        HONK_BOOT_EOF
        chmod 0755 '$BOOT_SERVICE.new'
        mv -f '$BOOT_SERVICE.new' '$BOOT_SERVICE'
        echo '已安装开机自动服务控制入口'
        """.trimIndent()
    )

    fun status(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' status && " +
            "'$BIN/boxctl' --home '$HOME' monitor status"
    )

    fun start(): RootResult = root(
        """
        test -x '$BIN/boxctl' || { echo 'boxctl 未安装，请重新打开应用部署运行文件'; exit 1; }
        test -x '$BIN/honk-core' || { echo 'honk-core 未安装'; exit 1; }
        test -s '$HOME/config.dae' || { echo '缺少 config.dae'; exit 1; }
        if awk '!/^[[:space:]]*#/ { sub(/[[:space:]]+#.*/, ""); print }' '$HOME/config.dae' | grep -Eiq 'your-password|your-subscription-url|00000000-0000-0000-0000-000000000000|@(hk|tw|sg|jp|us|cdn)[.]example[.]com'; then
          echo '当前仍是示例配置，请先在配置页替换示例节点或订阅信息'
          exit 2
        fi
        '$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' boot
        """.trimIndent()
    )

    fun stop(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' down"
    )

    fun readConfig(): RootResult = root(
        "if [ -f '$HOME/config.dae' ]; then cat '$HOME/config.dae'; else echo '配置文件不存在'; exit 1; fi"
    )

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
            root(
                "if [ -f '$HOME/config.dae' ]; then cp '$HOME/config.dae' '$HOME/config.dae.bak'; fi; " +
                    "cp ${q(staged.absolutePath)} '$HOME/config.dae.new'; " +
                    "chmod 0600 '$HOME/config.dae.new'; mv -f '$HOME/config.dae.new' '$HOME/config.dae'; " +
                    "echo '配置已保存，旧配置备份为 config.dae.bak'"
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
 }H" --core honk --bin-path "${'$' }H/bin/honk-core" --config "${'$' }H/config.dae" boot >> "${'$' }H/run/boot.log" 2>&1
        HONK_BOOT_EOF
        chmod 0755 '$BOOT_SERVICE.new'
        mv -f '$BOOT_SERVICE.new' '$BOOT_SERVICE'
        echo '已安装开机自动服务控制入口'
        """.trimIndent()
    )

    fun status(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' status && " +
            "'$BIN/boxctl' --home '$HOME' monitor status"
    )

    fun start(): RootResult = root(
        """
        test -x '$BIN/boxctl' || { echo 'boxctl 未安装，请重新打开应用部署运行文件'; exit 1; }
        test -x '$BIN/honk-core' || { echo 'honk-core 未安装'; exit 1; }
        test -s '$HOME/config.dae' || { echo '缺少 config.dae'; exit 1; }
        if awk '!/^[[:space:]]*#/ { sub(/[[:space:]]+#.*/, ""); print }' '$HOME/config.dae' | grep -Eiq 'your-password|your-subscription-url|00000000-0000-0000-0000-000000000000|@(hk|tw|sg|jp|us|cdn)[.]example[.]com'; then
          echo '当前仍是示例配置，请先在配置页替换示例节点或订阅信息'
          exit 2
        fi
        '$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' boot
        """.trimIndent()
    )

    fun stop(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' down"
    )

    fun readConfig(): RootResult = root(
        "if [ -f '$HOME/config.dae' ]; then cat '$HOME/config.dae'; else echo '配置文件不存在'; exit 1; fi"
    )

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
            root(
                "if [ -f '$HOME/config.dae' ]; then cp '$HOME/config.dae' '$HOME/config.dae.bak'; fi; " +
                    "cp ${q(staged.absolutePath)} '$HOME/config.dae.new'; " +
                    "chmod 0600 '$HOME/config.dae.new'; mv -f '$HOME/config.dae.new' '$HOME/config.dae'; " +
                    "echo '配置已保存，旧配置备份为 config.dae.bak'"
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
 }H/bin/boxctl"
        [ -x "${'$' }B" ] || exit 0
        while [ "${'$' }(getprop sys.boot_completed)" != "1" ]; do sleep 2; done
        sleep 2
        mkdir -p "${'$' }H/run"
        "${'$' }B" --home "$H" --core honk --bin-path "${'$' }H/bin/honk-core" --config "${'$' }H/config.dae" boot >> "${'$' }H/run/boot.log" 2>&1
        HONK_BOOT_EOF
        chmod 0755 '$BOOT_SERVICE.new'
        mv -f '$BOOT_SERVICE.new' '$BOOT_SERVICE'
        echo '已安装开机自动服务控制入口'
        """.trimIndent()
    )

    fun status(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' status && " +
            "'$BIN/boxctl' --home '$HOME' monitor status"
    )

    fun start(): RootResult = root(
        """
        test -x '$BIN/boxctl' || { echo 'boxctl 未安装，请重新打开应用部署运行文件'; exit 1; }
        test -x '$BIN/honk-core' || { echo 'honk-core 未安装'; exit 1; }
        test -s '$HOME/config.dae' || { echo '缺少 config.dae'; exit 1; }
        if awk '!/^[[:space:]]*#/ { sub(/[[:space:]]+#.*/, ""); print }' '$HOME/config.dae' | grep -Eiq 'your-password|your-subscription-url|00000000-0000-0000-0000-000000000000|@(hk|tw|sg|jp|us|cdn)[.]example[.]com'; then
          echo '当前仍是示例配置，请先在配置页替换示例节点或订阅信息'
          exit 2
        fi
        '$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' boot
        """.trimIndent()
    )

    fun stop(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' down"
    )

    fun readConfig(): RootResult = root(
        "if [ -f '$HOME/config.dae' ]; then cat '$HOME/config.dae'; else echo '配置文件不存在'; exit 1; fi"
    )

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
            root(
                "if [ -f '$HOME/config.dae' ]; then cp '$HOME/config.dae' '$HOME/config.dae.bak'; fi; " +
                    "cp ${q(staged.absolutePath)} '$HOME/config.dae.new'; " +
                    "chmod 0600 '$HOME/config.dae.new'; mv -f '$HOME/config.dae.new' '$HOME/config.dae'; " +
                    "echo '配置已保存，旧配置备份为 config.dae.bak'"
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
}B" ] || exit 0
        while [ "${'(getprop sys.boot_completed)" != "1" ]; do sleep 2; done
        sleep 2
        mkdir -p "${'$' }H/run"
        "${'$' }B" --home "${' --bin-path "${'$' }H/bin/honk-core" --config "${'$' }H/config.dae" boot >> "${'$' }H/run/boot.log" 2>&1
        HONK_BOOT_EOF
        chmod 0755 '$BOOT_SERVICE.new'
        mv -f '$BOOT_SERVICE.new' '$BOOT_SERVICE'
        echo '已安装开机自动服务控制入口'
        """.trimIndent()
    )

    fun status(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' status && " +
            "'$BIN/boxctl' --home '$HOME' monitor status"
    )

    fun start(): RootResult = root(
        """
        test -x '$BIN/boxctl' || { echo 'boxctl 未安装，请重新打开应用部署运行文件'; exit 1; }
        test -x '$BIN/honk-core' || { echo 'honk-core 未安装'; exit 1; }
        test -s '$HOME/config.dae' || { echo '缺少 config.dae'; exit 1; }
        if awk '!/^[[:space:]]*#/ { sub(/[[:space:]]+#.*/, ""); print }' '$HOME/config.dae' | grep -Eiq 'your-password|your-subscription-url|00000000-0000-0000-0000-000000000000|@(hk|tw|sg|jp|us|cdn)[.]example[.]com'; then
          echo '当前仍是示例配置，请先在配置页替换示例节点或订阅信息'
          exit 2
        fi
        '$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' boot
        """.trimIndent()
    )

    fun stop(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' down"
    )

    fun readConfig(): RootResult = root(
        "if [ -f '$HOME/config.dae' ]; then cat '$HOME/config.dae'; else echo '配置文件不存在'; exit 1; fi"
    )

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
            root(
                "if [ -f '$HOME/config.dae' ]; then cp '$HOME/config.dae' '$HOME/config.dae.bak'; fi; " +
                    "cp ${q(staged.absolutePath)} '$HOME/config.dae.new'; " +
                    "chmod 0600 '$HOME/config.dae.new'; mv -f '$HOME/config.dae.new' '$HOME/config.dae'; " +
                    "echo '配置已保存，旧配置备份为 config.dae.bak'"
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
 }H/bin/boxctl"
        [ -x "${'$' }B" ] || exit 0
        while [ "${'$' }(getprop sys.boot_completed)" != "1" ]; do sleep 2; done
        sleep 2
        mkdir -p "${'$' }H/run"
        "${'$' }B" --home "$H" --core honk --bin-path "${'$' }H/bin/honk-core" --config "${'$' }H/config.dae" boot >> "${'$' }H/run/boot.log" 2>&1
        HONK_BOOT_EOF
        chmod 0755 '$BOOT_SERVICE.new'
        mv -f '$BOOT_SERVICE.new' '$BOOT_SERVICE'
        echo '已安装开机自动服务控制入口'
        """.trimIndent()
    )

    fun status(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' status && " +
            "'$BIN/boxctl' --home '$HOME' monitor status"
    )

    fun start(): RootResult = root(
        """
        test -x '$BIN/boxctl' || { echo 'boxctl 未安装，请重新打开应用部署运行文件'; exit 1; }
        test -x '$BIN/honk-core' || { echo 'honk-core 未安装'; exit 1; }
        test -s '$HOME/config.dae' || { echo '缺少 config.dae'; exit 1; }
        if awk '!/^[[:space:]]*#/ { sub(/[[:space:]]+#.*/, ""); print }' '$HOME/config.dae' | grep -Eiq 'your-password|your-subscription-url|00000000-0000-0000-0000-000000000000|@(hk|tw|sg|jp|us|cdn)[.]example[.]com'; then
          echo '当前仍是示例配置，请先在配置页替换示例节点或订阅信息'
          exit 2
        fi
        '$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' boot
        """.trimIndent()
    )

    fun stop(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' down"
    )

    fun readConfig(): RootResult = root(
        "if [ -f '$HOME/config.dae' ]; then cat '$HOME/config.dae'; else echo '配置文件不存在'; exit 1; fi"
    )

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
            root(
                "if [ -f '$HOME/config.dae' ]; then cp '$HOME/config.dae' '$HOME/config.dae.bak'; fi; " +
                    "cp ${q(staged.absolutePath)} '$HOME/config.dae.new'; " +
                    "chmod 0600 '$HOME/config.dae.new'; mv -f '$HOME/config.dae.new' '$HOME/config.dae'; " +
                    "echo '配置已保存，旧配置备份为 config.dae.bak'"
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
 }H" --core honk --bin-path "${'$' }H/bin/honk-core" --config "${'$' }H/config.dae" boot >> "${'$' }H/run/boot.log" 2>&1
        HONK_BOOT_EOF
        chmod 0755 '$BOOT_SERVICE.new'
        mv -f '$BOOT_SERVICE.new' '$BOOT_SERVICE'
        echo '已安装开机自动服务控制入口'
        """.trimIndent()
    )

    fun status(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' status && " +
            "'$BIN/boxctl' --home '$HOME' monitor status"
    )

    fun start(): RootResult = root(
        """
        test -x '$BIN/boxctl' || { echo 'boxctl 未安装，请重新打开应用部署运行文件'; exit 1; }
        test -x '$BIN/honk-core' || { echo 'honk-core 未安装'; exit 1; }
        test -s '$HOME/config.dae' || { echo '缺少 config.dae'; exit 1; }
        if awk '!/^[[:space:]]*#/ { sub(/[[:space:]]+#.*/, ""); print }' '$HOME/config.dae' | grep -Eiq 'your-password|your-subscription-url|00000000-0000-0000-0000-000000000000|@(hk|tw|sg|jp|us|cdn)[.]example[.]com'; then
          echo '当前仍是示例配置，请先在配置页替换示例节点或订阅信息'
          exit 2
        fi
        '$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' boot
        """.trimIndent()
    )

    fun stop(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' down"
    )

    fun readConfig(): RootResult = root(
        "if [ -f '$HOME/config.dae' ]; then cat '$HOME/config.dae'; else echo '配置文件不存在'; exit 1; fi"
    )

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
            root(
                "if [ -f '$HOME/config.dae' ]; then cp '$HOME/config.dae' '$HOME/config.dae.bak'; fi; " +
                    "cp ${q(staged.absolutePath)} '$HOME/config.dae.new'; " +
                    "chmod 0600 '$HOME/config.dae.new'; mv -f '$HOME/config.dae.new' '$HOME/config.dae'; " +
                    "echo '配置已保存，旧配置备份为 config.dae.bak'"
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
 }H/bin/boxctl"
        [ -x "${'$' }B" ] || exit 0
        while [ "${'$' }(getprop sys.boot_completed)" != "1" ]; do sleep 2; done
        sleep 2
        mkdir -p "${'$' }H/run"
        "${'$' }B" --home "$H" --core honk --bin-path "${'$' }H/bin/honk-core" --config "${'$' }H/config.dae" boot >> "${'$' }H/run/boot.log" 2>&1
        HONK_BOOT_EOF
        chmod 0755 '$BOOT_SERVICE.new'
        mv -f '$BOOT_SERVICE.new' '$BOOT_SERVICE'
        echo '已安装开机自动服务控制入口'
        """.trimIndent()
    )

    fun status(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' status && " +
            "'$BIN/boxctl' --home '$HOME' monitor status"
    )

    fun start(): RootResult = root(
        """
        test -x '$BIN/boxctl' || { echo 'boxctl 未安装，请重新打开应用部署运行文件'; exit 1; }
        test -x '$BIN/honk-core' || { echo 'honk-core 未安装'; exit 1; }
        test -s '$HOME/config.dae' || { echo '缺少 config.dae'; exit 1; }
        if awk '!/^[[:space:]]*#/ { sub(/[[:space:]]+#.*/, ""); print }' '$HOME/config.dae' | grep -Eiq 'your-password|your-subscription-url|00000000-0000-0000-0000-000000000000|@(hk|tw|sg|jp|us|cdn)[.]example[.]com'; then
          echo '当前仍是示例配置，请先在配置页替换示例节点或订阅信息'
          exit 2
        fi
        '$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' boot
        """.trimIndent()
    )

    fun stop(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' down"
    )

    fun readConfig(): RootResult = root(
        "if [ -f '$HOME/config.dae' ]; then cat '$HOME/config.dae'; else echo '配置文件不存在'; exit 1; fi"
    )

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
            root(
                "if [ -f '$HOME/config.dae' ]; then cp '$HOME/config.dae' '$HOME/config.dae.bak'; fi; " +
                    "cp ${q(staged.absolutePath)} '$HOME/config.dae.new'; " +
                    "chmod 0600 '$HOME/config.dae.new'; mv -f '$HOME/config.dae.new' '$HOME/config.dae'; " +
                    "echo '配置已保存，旧配置备份为 config.dae.bak'"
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
}(getprop sys.boot_completed)" != "1" ]; do sleep 2; done
        sleep 2
        mkdir -p "${'H/run"
        "${'$' }B" --home "${' --bin-path "${'$' }H/bin/honk-core" --config "${'$' }H/config.dae" boot >> "${'$' }H/run/boot.log" 2>&1
        HONK_BOOT_EOF
        chmod 0755 '$BOOT_SERVICE.new'
        mv -f '$BOOT_SERVICE.new' '$BOOT_SERVICE'
        echo '已安装开机自动服务控制入口'
        """.trimIndent()
    )

    fun status(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' status && " +
            "'$BIN/boxctl' --home '$HOME' monitor status"
    )

    fun start(): RootResult = root(
        """
        test -x '$BIN/boxctl' || { echo 'boxctl 未安装，请重新打开应用部署运行文件'; exit 1; }
        test -x '$BIN/honk-core' || { echo 'honk-core 未安装'; exit 1; }
        test -s '$HOME/config.dae' || { echo '缺少 config.dae'; exit 1; }
        if awk '!/^[[:space:]]*#/ { sub(/[[:space:]]+#.*/, ""); print }' '$HOME/config.dae' | grep -Eiq 'your-password|your-subscription-url|00000000-0000-0000-0000-000000000000|@(hk|tw|sg|jp|us|cdn)[.]example[.]com'; then
          echo '当前仍是示例配置，请先在配置页替换示例节点或订阅信息'
          exit 2
        fi
        '$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' boot
        """.trimIndent()
    )

    fun stop(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' down"
    )

    fun readConfig(): RootResult = root(
        "if [ -f '$HOME/config.dae' ]; then cat '$HOME/config.dae'; else echo '配置文件不存在'; exit 1; fi"
    )

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
            root(
                "if [ -f '$HOME/config.dae' ]; then cp '$HOME/config.dae' '$HOME/config.dae.bak'; fi; " +
                    "cp ${q(staged.absolutePath)} '$HOME/config.dae.new'; " +
                    "chmod 0600 '$HOME/config.dae.new'; mv -f '$HOME/config.dae.new' '$HOME/config.dae'; " +
                    "echo '配置已保存，旧配置备份为 config.dae.bak'"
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
 }H/bin/boxctl"
        [ -x "${'$' }B" ] || exit 0
        while [ "${'$' }(getprop sys.boot_completed)" != "1" ]; do sleep 2; done
        sleep 2
        mkdir -p "${'$' }H/run"
        "${'$' }B" --home "$H" --core honk --bin-path "${'$' }H/bin/honk-core" --config "${'$' }H/config.dae" boot >> "${'$' }H/run/boot.log" 2>&1
        HONK_BOOT_EOF
        chmod 0755 '$BOOT_SERVICE.new'
        mv -f '$BOOT_SERVICE.new' '$BOOT_SERVICE'
        echo '已安装开机自动服务控制入口'
        """.trimIndent()
    )

    fun status(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' status && " +
            "'$BIN/boxctl' --home '$HOME' monitor status"
    )

    fun start(): RootResult = root(
        """
        test -x '$BIN/boxctl' || { echo 'boxctl 未安装，请重新打开应用部署运行文件'; exit 1; }
        test -x '$BIN/honk-core' || { echo 'honk-core 未安装'; exit 1; }
        test -s '$HOME/config.dae' || { echo '缺少 config.dae'; exit 1; }
        if awk '!/^[[:space:]]*#/ { sub(/[[:space:]]+#.*/, ""); print }' '$HOME/config.dae' | grep -Eiq 'your-password|your-subscription-url|00000000-0000-0000-0000-000000000000|@(hk|tw|sg|jp|us|cdn)[.]example[.]com'; then
          echo '当前仍是示例配置，请先在配置页替换示例节点或订阅信息'
          exit 2
        fi
        '$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' boot
        """.trimIndent()
    )

    fun stop(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' down"
    )

    fun readConfig(): RootResult = root(
        "if [ -f '$HOME/config.dae' ]; then cat '$HOME/config.dae'; else echo '配置文件不存在'; exit 1; fi"
    )

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
            root(
                "if [ -f '$HOME/config.dae' ]; then cp '$HOME/config.dae' '$HOME/config.dae.bak'; fi; " +
                    "cp ${q(staged.absolutePath)} '$HOME/config.dae.new'; " +
                    "chmod 0600 '$HOME/config.dae.new'; mv -f '$HOME/config.dae.new' '$HOME/config.dae'; " +
                    "echo '配置已保存，旧配置备份为 config.dae.bak'"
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
 }H" --core honk --bin-path "${'$' }H/bin/honk-core" --config "${'$' }H/config.dae" boot >> "${'$' }H/run/boot.log" 2>&1
        HONK_BOOT_EOF
        chmod 0755 '$BOOT_SERVICE.new'
        mv -f '$BOOT_SERVICE.new' '$BOOT_SERVICE'
        echo '已安装开机自动服务控制入口'
        """.trimIndent()
    )

    fun status(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' status && " +
            "'$BIN/boxctl' --home '$HOME' monitor status"
    )

    fun start(): RootResult = root(
        """
        test -x '$BIN/boxctl' || { echo 'boxctl 未安装，请重新打开应用部署运行文件'; exit 1; }
        test -x '$BIN/honk-core' || { echo 'honk-core 未安装'; exit 1; }
        test -s '$HOME/config.dae' || { echo '缺少 config.dae'; exit 1; }
        if awk '!/^[[:space:]]*#/ { sub(/[[:space:]]+#.*/, ""); print }' '$HOME/config.dae' | grep -Eiq 'your-password|your-subscription-url|00000000-0000-0000-0000-000000000000|@(hk|tw|sg|jp|us|cdn)[.]example[.]com'; then
          echo '当前仍是示例配置，请先在配置页替换示例节点或订阅信息'
          exit 2
        fi
        '$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' boot
        """.trimIndent()
    )

    fun stop(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' down"
    )

    fun readConfig(): RootResult = root(
        "if [ -f '$HOME/config.dae' ]; then cat '$HOME/config.dae'; else echo '配置文件不存在'; exit 1; fi"
    )

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
            root(
                "if [ -f '$HOME/config.dae' ]; then cp '$HOME/config.dae' '$HOME/config.dae.bak'; fi; " +
                    "cp ${q(staged.absolutePath)} '$HOME/config.dae.new'; " +
                    "chmod 0600 '$HOME/config.dae.new'; mv -f '$HOME/config.dae.new' '$HOME/config.dae'; " +
                    "echo '配置已保存，旧配置备份为 config.dae.bak'"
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
 }H/bin/boxctl"
        [ -x "${'$' }B" ] || exit 0
        while [ "${'$' }(getprop sys.boot_completed)" != "1" ]; do sleep 2; done
        sleep 2
        mkdir -p "${'$' }H/run"
        "${'$' }B" --home "$H" --core honk --bin-path "${'$' }H/bin/honk-core" --config "${'$' }H/config.dae" boot >> "${'$' }H/run/boot.log" 2>&1
        HONK_BOOT_EOF
        chmod 0755 '$BOOT_SERVICE.new'
        mv -f '$BOOT_SERVICE.new' '$BOOT_SERVICE'
        echo '已安装开机自动服务控制入口'
        """.trimIndent()
    )

    fun status(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' status && " +
            "'$BIN/boxctl' --home '$HOME' monitor status"
    )

    fun start(): RootResult = root(
        """
        test -x '$BIN/boxctl' || { echo 'boxctl 未安装，请重新打开应用部署运行文件'; exit 1; }
        test -x '$BIN/honk-core' || { echo 'honk-core 未安装'; exit 1; }
        test -s '$HOME/config.dae' || { echo '缺少 config.dae'; exit 1; }
        if awk '!/^[[:space:]]*#/ { sub(/[[:space:]]+#.*/, ""); print }' '$HOME/config.dae' | grep -Eiq 'your-password|your-subscription-url|00000000-0000-0000-0000-000000000000|@(hk|tw|sg|jp|us|cdn)[.]example[.]com'; then
          echo '当前仍是示例配置，请先在配置页替换示例节点或订阅信息'
          exit 2
        fi
        '$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' boot
        """.trimIndent()
    )

    fun stop(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' down"
    )

    fun readConfig(): RootResult = root(
        "if [ -f '$HOME/config.dae' ]; then cat '$HOME/config.dae'; else echo '配置文件不存在'; exit 1; fi"
    )

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
            root(
                "if [ -f '$HOME/config.dae' ]; then cp '$HOME/config.dae' '$HOME/config.dae.bak'; fi; " +
                    "cp ${q(staged.absolutePath)} '$HOME/config.dae.new'; " +
                    "chmod 0600 '$HOME/config.dae.new'; mv -f '$HOME/config.dae.new' '$HOME/config.dae'; " +
                    "echo '配置已保存，旧配置备份为 config.dae.bak'"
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
}H/run"
        "${'B" --home "${' --bin-path "${'$' }H/bin/honk-core" --config "${'$' }H/config.dae" boot >> "${'$' }H/run/boot.log" 2>&1
        HONK_BOOT_EOF
        chmod 0755 '$BOOT_SERVICE.new'
        mv -f '$BOOT_SERVICE.new' '$BOOT_SERVICE'
        echo '已安装开机自动服务控制入口'
        """.trimIndent()
    )

    fun status(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' status && " +
            "'$BIN/boxctl' --home '$HOME' monitor status"
    )

    fun start(): RootResult = root(
        """
        test -x '$BIN/boxctl' || { echo 'boxctl 未安装，请重新打开应用部署运行文件'; exit 1; }
        test -x '$BIN/honk-core' || { echo 'honk-core 未安装'; exit 1; }
        test -s '$HOME/config.dae' || { echo '缺少 config.dae'; exit 1; }
        if awk '!/^[[:space:]]*#/ { sub(/[[:space:]]+#.*/, ""); print }' '$HOME/config.dae' | grep -Eiq 'your-password|your-subscription-url|00000000-0000-0000-0000-000000000000|@(hk|tw|sg|jp|us|cdn)[.]example[.]com'; then
          echo '当前仍是示例配置，请先在配置页替换示例节点或订阅信息'
          exit 2
        fi
        '$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' boot
        """.trimIndent()
    )

    fun stop(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' down"
    )

    fun readConfig(): RootResult = root(
        "if [ -f '$HOME/config.dae' ]; then cat '$HOME/config.dae'; else echo '配置文件不存在'; exit 1; fi"
    )

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
            root(
                "if [ -f '$HOME/config.dae' ]; then cp '$HOME/config.dae' '$HOME/config.dae.bak'; fi; " +
                    "cp ${q(staged.absolutePath)} '$HOME/config.dae.new'; " +
                    "chmod 0600 '$HOME/config.dae.new'; mv -f '$HOME/config.dae.new' '$HOME/config.dae'; " +
                    "echo '配置已保存，旧配置备份为 config.dae.bak'"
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
 }H/bin/boxctl"
        [ -x "${'$' }B" ] || exit 0
        while [ "${'$' }(getprop sys.boot_completed)" != "1" ]; do sleep 2; done
        sleep 2
        mkdir -p "${'$' }H/run"
        "${'$' }B" --home "$H" --core honk --bin-path "${'$' }H/bin/honk-core" --config "${'$' }H/config.dae" boot >> "${'$' }H/run/boot.log" 2>&1
        HONK_BOOT_EOF
        chmod 0755 '$BOOT_SERVICE.new'
        mv -f '$BOOT_SERVICE.new' '$BOOT_SERVICE'
        echo '已安装开机自动服务控制入口'
        """.trimIndent()
    )

    fun status(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' status && " +
            "'$BIN/boxctl' --home '$HOME' monitor status"
    )

    fun start(): RootResult = root(
        """
        test -x '$BIN/boxctl' || { echo 'boxctl 未安装，请重新打开应用部署运行文件'; exit 1; }
        test -x '$BIN/honk-core' || { echo 'honk-core 未安装'; exit 1; }
        test -s '$HOME/config.dae' || { echo '缺少 config.dae'; exit 1; }
        if awk '!/^[[:space:]]*#/ { sub(/[[:space:]]+#.*/, ""); print }' '$HOME/config.dae' | grep -Eiq 'your-password|your-subscription-url|00000000-0000-0000-0000-000000000000|@(hk|tw|sg|jp|us|cdn)[.]example[.]com'; then
          echo '当前仍是示例配置，请先在配置页替换示例节点或订阅信息'
          exit 2
        fi
        '$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' boot
        """.trimIndent()
    )

    fun stop(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' down"
    )

    fun readConfig(): RootResult = root(
        "if [ -f '$HOME/config.dae' ]; then cat '$HOME/config.dae'; else echo '配置文件不存在'; exit 1; fi"
    )

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
            root(
                "if [ -f '$HOME/config.dae' ]; then cp '$HOME/config.dae' '$HOME/config.dae.bak'; fi; " +
                    "cp ${q(staged.absolutePath)} '$HOME/config.dae.new'; " +
                    "chmod 0600 '$HOME/config.dae.new'; mv -f '$HOME/config.dae.new' '$HOME/config.dae'; " +
                    "echo '配置已保存，旧配置备份为 config.dae.bak'"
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
 }H" --core honk --bin-path "${'$' }H/bin/honk-core" --config "${'$' }H/config.dae" boot >> "${'$' }H/run/boot.log" 2>&1
        HONK_BOOT_EOF
        chmod 0755 '$BOOT_SERVICE.new'
        mv -f '$BOOT_SERVICE.new' '$BOOT_SERVICE'
        echo '已安装开机自动服务控制入口'
        """.trimIndent()
    )

    fun status(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' status && " +
            "'$BIN/boxctl' --home '$HOME' monitor status"
    )

    fun start(): RootResult = root(
        """
        test -x '$BIN/boxctl' || { echo 'boxctl 未安装，请重新打开应用部署运行文件'; exit 1; }
        test -x '$BIN/honk-core' || { echo 'honk-core 未安装'; exit 1; }
        test -s '$HOME/config.dae' || { echo '缺少 config.dae'; exit 1; }
        if awk '!/^[[:space:]]*#/ { sub(/[[:space:]]+#.*/, ""); print }' '$HOME/config.dae' | grep -Eiq 'your-password|your-subscription-url|00000000-0000-0000-0000-000000000000|@(hk|tw|sg|jp|us|cdn)[.]example[.]com'; then
          echo '当前仍是示例配置，请先在配置页替换示例节点或订阅信息'
          exit 2
        fi
        '$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' boot
        """.trimIndent()
    )

    fun stop(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' down"
    )

    fun readConfig(): RootResult = root(
        "if [ -f '$HOME/config.dae' ]; then cat '$HOME/config.dae'; else echo '配置文件不存在'; exit 1; fi"
    )

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
            root(
                "if [ -f '$HOME/config.dae' ]; then cp '$HOME/config.dae' '$HOME/config.dae.bak'; fi; " +
                    "cp ${q(staged.absolutePath)} '$HOME/config.dae.new'; " +
                    "chmod 0600 '$HOME/config.dae.new'; mv -f '$HOME/config.dae.new' '$HOME/config.dae'; " +
                    "echo '配置已保存，旧配置备份为 config.dae.bak'"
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
 }H/bin/boxctl"
        [ -x "${'$' }B" ] || exit 0
        while [ "${'$' }(getprop sys.boot_completed)" != "1" ]; do sleep 2; done
        sleep 2
        mkdir -p "${'$' }H/run"
        "${'$' }B" --home "$H" --core honk --bin-path "${'$' }H/bin/honk-core" --config "${'$' }H/config.dae" boot >> "${'$' }H/run/boot.log" 2>&1
        HONK_BOOT_EOF
        chmod 0755 '$BOOT_SERVICE.new'
        mv -f '$BOOT_SERVICE.new' '$BOOT_SERVICE'
        echo '已安装开机自动服务控制入口'
        """.trimIndent()
    )

    fun status(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' status && " +
            "'$BIN/boxctl' --home '$HOME' monitor status"
    )

    fun start(): RootResult = root(
        """
        test -x '$BIN/boxctl' || { echo 'boxctl 未安装，请重新打开应用部署运行文件'; exit 1; }
        test -x '$BIN/honk-core' || { echo 'honk-core 未安装'; exit 1; }
        test -s '$HOME/config.dae' || { echo '缺少 config.dae'; exit 1; }
        if awk '!/^[[:space:]]*#/ { sub(/[[:space:]]+#.*/, ""); print }' '$HOME/config.dae' | grep -Eiq 'your-password|your-subscription-url|00000000-0000-0000-0000-000000000000|@(hk|tw|sg|jp|us|cdn)[.]example[.]com'; then
          echo '当前仍是示例配置，请先在配置页替换示例节点或订阅信息'
          exit 2
        fi
        '$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' boot
        """.trimIndent()
    )

    fun stop(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' down"
    )

    fun readConfig(): RootResult = root(
        "if [ -f '$HOME/config.dae' ]; then cat '$HOME/config.dae'; else echo '配置文件不存在'; exit 1; fi"
    )

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
            root(
                "if [ -f '$HOME/config.dae' ]; then cp '$HOME/config.dae' '$HOME/config.dae.bak'; fi; " +
                    "cp ${q(staged.absolutePath)} '$HOME/config.dae.new'; " +
                    "chmod 0600 '$HOME/config.dae.new'; mv -f '$HOME/config.dae.new' '$HOME/config.dae'; " +
                    "echo '配置已保存，旧配置备份为 config.dae.bak'"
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
}B" --home "${' --bin-path "${'H/bin/honk-core" --config "${'$' }H/config.dae" boot >> "${'$' }H/run/boot.log" 2>&1
        HONK_BOOT_EOF
        chmod 0755 '$BOOT_SERVICE.new'
        mv -f '$BOOT_SERVICE.new' '$BOOT_SERVICE'
        echo '已安装开机自动服务控制入口'
        """.trimIndent()
    )

    fun status(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' status && " +
            "'$BIN/boxctl' --home '$HOME' monitor status"
    )

    fun start(): RootResult = root(
        """
        test -x '$BIN/boxctl' || { echo 'boxctl 未安装，请重新打开应用部署运行文件'; exit 1; }
        test -x '$BIN/honk-core' || { echo 'honk-core 未安装'; exit 1; }
        test -s '$HOME/config.dae' || { echo '缺少 config.dae'; exit 1; }
        if awk '!/^[[:space:]]*#/ { sub(/[[:space:]]+#.*/, ""); print }' '$HOME/config.dae' | grep -Eiq 'your-password|your-subscription-url|00000000-0000-0000-0000-000000000000|@(hk|tw|sg|jp|us|cdn)[.]example[.]com'; then
          echo '当前仍是示例配置，请先在配置页替换示例节点或订阅信息'
          exit 2
        fi
        '$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' boot
        """.trimIndent()
    )

    fun stop(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' down"
    )

    fun readConfig(): RootResult = root(
        "if [ -f '$HOME/config.dae' ]; then cat '$HOME/config.dae'; else echo '配置文件不存在'; exit 1; fi"
    )

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
            root(
                "if [ -f '$HOME/config.dae' ]; then cp '$HOME/config.dae' '$HOME/config.dae.bak'; fi; " +
                    "cp ${q(staged.absolutePath)} '$HOME/config.dae.new'; " +
                    "chmod 0600 '$HOME/config.dae.new'; mv -f '$HOME/config.dae.new' '$HOME/config.dae'; " +
                    "echo '配置已保存，旧配置备份为 config.dae.bak'"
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
 }H/bin/boxctl"
        [ -x "${'$' }B" ] || exit 0
        while [ "${'$' }(getprop sys.boot_completed)" != "1" ]; do sleep 2; done
        sleep 2
        mkdir -p "${'$' }H/run"
        "${'$' }B" --home "$H" --core honk --bin-path "${'$' }H/bin/honk-core" --config "${'$' }H/config.dae" boot >> "${'$' }H/run/boot.log" 2>&1
        HONK_BOOT_EOF
        chmod 0755 '$BOOT_SERVICE.new'
        mv -f '$BOOT_SERVICE.new' '$BOOT_SERVICE'
        echo '已安装开机自动服务控制入口'
        """.trimIndent()
    )

    fun status(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' status && " +
            "'$BIN/boxctl' --home '$HOME' monitor status"
    )

    fun start(): RootResult = root(
        """
        test -x '$BIN/boxctl' || { echo 'boxctl 未安装，请重新打开应用部署运行文件'; exit 1; }
        test -x '$BIN/honk-core' || { echo 'honk-core 未安装'; exit 1; }
        test -s '$HOME/config.dae' || { echo '缺少 config.dae'; exit 1; }
        if awk '!/^[[:space:]]*#/ { sub(/[[:space:]]+#.*/, ""); print }' '$HOME/config.dae' | grep -Eiq 'your-password|your-subscription-url|00000000-0000-0000-0000-000000000000|@(hk|tw|sg|jp|us|cdn)[.]example[.]com'; then
          echo '当前仍是示例配置，请先在配置页替换示例节点或订阅信息'
          exit 2
        fi
        '$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' boot
        """.trimIndent()
    )

    fun stop(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' down"
    )

    fun readConfig(): RootResult = root(
        "if [ -f '$HOME/config.dae' ]; then cat '$HOME/config.dae'; else echo '配置文件不存在'; exit 1; fi"
    )

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
            root(
                "if [ -f '$HOME/config.dae' ]; then cp '$HOME/config.dae' '$HOME/config.dae.bak'; fi; " +
                    "cp ${q(staged.absolutePath)} '$HOME/config.dae.new'; " +
                    "chmod 0600 '$HOME/config.dae.new'; mv -f '$HOME/config.dae.new' '$HOME/config.dae'; " +
                    "echo '配置已保存，旧配置备份为 config.dae.bak'"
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
 }H" --core honk --bin-path "${'$' }H/bin/honk-core" --config "${'$' }H/config.dae" boot >> "${'$' }H/run/boot.log" 2>&1
        HONK_BOOT_EOF
        chmod 0755 '$BOOT_SERVICE.new'
        mv -f '$BOOT_SERVICE.new' '$BOOT_SERVICE'
        echo '已安装开机自动服务控制入口'
        """.trimIndent()
    )

    fun status(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' status && " +
            "'$BIN/boxctl' --home '$HOME' monitor status"
    )

    fun start(): RootResult = root(
        """
        test -x '$BIN/boxctl' || { echo 'boxctl 未安装，请重新打开应用部署运行文件'; exit 1; }
        test -x '$BIN/honk-core' || { echo 'honk-core 未安装'; exit 1; }
        test -s '$HOME/config.dae' || { echo '缺少 config.dae'; exit 1; }
        if awk '!/^[[:space:]]*#/ { sub(/[[:space:]]+#.*/, ""); print }' '$HOME/config.dae' | grep -Eiq 'your-password|your-subscription-url|00000000-0000-0000-0000-000000000000|@(hk|tw|sg|jp|us|cdn)[.]example[.]com'; then
          echo '当前仍是示例配置，请先在配置页替换示例节点或订阅信息'
          exit 2
        fi
        '$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' boot
        """.trimIndent()
    )

    fun stop(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' down"
    )

    fun readConfig(): RootResult = root(
        "if [ -f '$HOME/config.dae' ]; then cat '$HOME/config.dae'; else echo '配置文件不存在'; exit 1; fi"
    )

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
            root(
                "if [ -f '$HOME/config.dae' ]; then cp '$HOME/config.dae' '$HOME/config.dae.bak'; fi; " +
                    "cp ${q(staged.absolutePath)} '$HOME/config.dae.new'; " +
                    "chmod 0600 '$HOME/config.dae.new'; mv -f '$HOME/config.dae.new' '$HOME/config.dae'; " +
                    "echo '配置已保存，旧配置备份为 config.dae.bak'"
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
 }H/bin/boxctl"
        [ -x "${'$' }B" ] || exit 0
        while [ "${'$' }(getprop sys.boot_completed)" != "1" ]; do sleep 2; done
        sleep 2
        mkdir -p "${'$' }H/run"
        "${'$' }B" --home "$H" --core honk --bin-path "${'$' }H/bin/honk-core" --config "${'$' }H/config.dae" boot >> "${'$' }H/run/boot.log" 2>&1
        HONK_BOOT_EOF
        chmod 0755 '$BOOT_SERVICE.new'
        mv -f '$BOOT_SERVICE.new' '$BOOT_SERVICE'
        echo '已安装开机自动服务控制入口'
        """.trimIndent()
    )

    fun status(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' status && " +
            "'$BIN/boxctl' --home '$HOME' monitor status"
    )

    fun start(): RootResult = root(
        """
        test -x '$BIN/boxctl' || { echo 'boxctl 未安装，请重新打开应用部署运行文件'; exit 1; }
        test -x '$BIN/honk-core' || { echo 'honk-core 未安装'; exit 1; }
        test -s '$HOME/config.dae' || { echo '缺少 config.dae'; exit 1; }
        if awk '!/^[[:space:]]*#/ { sub(/[[:space:]]+#.*/, ""); print }' '$HOME/config.dae' | grep -Eiq 'your-password|your-subscription-url|00000000-0000-0000-0000-000000000000|@(hk|tw|sg|jp|us|cdn)[.]example[.]com'; then
          echo '当前仍是示例配置，请先在配置页替换示例节点或订阅信息'
          exit 2
        fi
        '$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' boot
        """.trimIndent()
    )

    fun stop(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' down"
    )

    fun readConfig(): RootResult = root(
        "if [ -f '$HOME/config.dae' ]; then cat '$HOME/config.dae'; else echo '配置文件不存在'; exit 1; fi"
    )

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
            root(
                "if [ -f '$HOME/config.dae' ]; then cp '$HOME/config.dae' '$HOME/config.dae.bak'; fi; " +
                    "cp ${q(staged.absolutePath)} '$HOME/config.dae.new'; " +
                    "chmod 0600 '$HOME/config.dae.new'; mv -f '$HOME/config.dae.new' '$HOME/config.dae'; " +
                    "echo '配置已保存，旧配置备份为 config.dae.bak'"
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
}H/bin/honk-core" --config "${'H/config.dae" boot >> "${'$' }H/run/boot.log" 2>&1
        HONK_BOOT_EOF
        chmod 0755 '$BOOT_SERVICE.new'
        mv -f '$BOOT_SERVICE.new' '$BOOT_SERVICE'
        echo '已安装开机自动服务控制入口'
        """.trimIndent()
    )

    fun status(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' status && " +
            "'$BIN/boxctl' --home '$HOME' monitor status"
    )

    fun start(): RootResult = root(
        """
        test -x '$BIN/boxctl' || { echo 'boxctl 未安装，请重新打开应用部署运行文件'; exit 1; }
        test -x '$BIN/honk-core' || { echo 'honk-core 未安装'; exit 1; }
        test -s '$HOME/config.dae' || { echo '缺少 config.dae'; exit 1; }
        if awk '!/^[[:space:]]*#/ { sub(/[[:space:]]+#.*/, ""); print }' '$HOME/config.dae' | grep -Eiq 'your-password|your-subscription-url|00000000-0000-0000-0000-000000000000|@(hk|tw|sg|jp|us|cdn)[.]example[.]com'; then
          echo '当前仍是示例配置，请先在配置页替换示例节点或订阅信息'
          exit 2
        fi
        '$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' boot
        """.trimIndent()
    )

    fun stop(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' down"
    )

    fun readConfig(): RootResult = root(
        "if [ -f '$HOME/config.dae' ]; then cat '$HOME/config.dae'; else echo '配置文件不存在'; exit 1; fi"
    )

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
            root(
                "if [ -f '$HOME/config.dae' ]; then cp '$HOME/config.dae' '$HOME/config.dae.bak'; fi; " +
                    "cp ${q(staged.absolutePath)} '$HOME/config.dae.new'; " +
                    "chmod 0600 '$HOME/config.dae.new'; mv -f '$HOME/config.dae.new' '$HOME/config.dae'; " +
                    "echo '配置已保存，旧配置备份为 config.dae.bak'"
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
 }H/bin/boxctl"
        [ -x "${'$' }B" ] || exit 0
        while [ "${'$' }(getprop sys.boot_completed)" != "1" ]; do sleep 2; done
        sleep 2
        mkdir -p "${'$' }H/run"
        "${'$' }B" --home "$H" --core honk --bin-path "${'$' }H/bin/honk-core" --config "${'$' }H/config.dae" boot >> "${'$' }H/run/boot.log" 2>&1
        HONK_BOOT_EOF
        chmod 0755 '$BOOT_SERVICE.new'
        mv -f '$BOOT_SERVICE.new' '$BOOT_SERVICE'
        echo '已安装开机自动服务控制入口'
        """.trimIndent()
    )

    fun status(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' status && " +
            "'$BIN/boxctl' --home '$HOME' monitor status"
    )

    fun start(): RootResult = root(
        """
        test -x '$BIN/boxctl' || { echo 'boxctl 未安装，请重新打开应用部署运行文件'; exit 1; }
        test -x '$BIN/honk-core' || { echo 'honk-core 未安装'; exit 1; }
        test -s '$HOME/config.dae' || { echo '缺少 config.dae'; exit 1; }
        if awk '!/^[[:space:]]*#/ { sub(/[[:space:]]+#.*/, ""); print }' '$HOME/config.dae' | grep -Eiq 'your-password|your-subscription-url|00000000-0000-0000-0000-000000000000|@(hk|tw|sg|jp|us|cdn)[.]example[.]com'; then
          echo '当前仍是示例配置，请先在配置页替换示例节点或订阅信息'
          exit 2
        fi
        '$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' boot
        """.trimIndent()
    )

    fun stop(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' down"
    )

    fun readConfig(): RootResult = root(
        "if [ -f '$HOME/config.dae' ]; then cat '$HOME/config.dae'; else echo '配置文件不存在'; exit 1; fi"
    )

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
            root(
                "if [ -f '$HOME/config.dae' ]; then cp '$HOME/config.dae' '$HOME/config.dae.bak'; fi; " +
                    "cp ${q(staged.absolutePath)} '$HOME/config.dae.new'; " +
                    "chmod 0600 '$HOME/config.dae.new'; mv -f '$HOME/config.dae.new' '$HOME/config.dae'; " +
                    "echo '配置已保存，旧配置备份为 config.dae.bak'"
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
 }H" --core honk --bin-path "${'$' }H/bin/honk-core" --config "${'$' }H/config.dae" boot >> "${'$' }H/run/boot.log" 2>&1
        HONK_BOOT_EOF
        chmod 0755 '$BOOT_SERVICE.new'
        mv -f '$BOOT_SERVICE.new' '$BOOT_SERVICE'
        echo '已安装开机自动服务控制入口'
        """.trimIndent()
    )

    fun status(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' status && " +
            "'$BIN/boxctl' --home '$HOME' monitor status"
    )

    fun start(): RootResult = root(
        """
        test -x '$BIN/boxctl' || { echo 'boxctl 未安装，请重新打开应用部署运行文件'; exit 1; }
        test -x '$BIN/honk-core' || { echo 'honk-core 未安装'; exit 1; }
        test -s '$HOME/config.dae' || { echo '缺少 config.dae'; exit 1; }
        if awk '!/^[[:space:]]*#/ { sub(/[[:space:]]+#.*/, ""); print }' '$HOME/config.dae' | grep -Eiq 'your-password|your-subscription-url|00000000-0000-0000-0000-000000000000|@(hk|tw|sg|jp|us|cdn)[.]example[.]com'; then
          echo '当前仍是示例配置，请先在配置页替换示例节点或订阅信息'
          exit 2
        fi
        '$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' boot
        """.trimIndent()
    )

    fun stop(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' down"
    )

    fun readConfig(): RootResult = root(
        "if [ -f '$HOME/config.dae' ]; then cat '$HOME/config.dae'; else echo '配置文件不存在'; exit 1; fi"
    )

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
            root(
                "if [ -f '$HOME/config.dae' ]; then cp '$HOME/config.dae' '$HOME/config.dae.bak'; fi; " +
                    "cp ${q(staged.absolutePath)} '$HOME/config.dae.new'; " +
                    "chmod 0600 '$HOME/config.dae.new'; mv -f '$HOME/config.dae.new' '$HOME/config.dae'; " +
                    "echo '配置已保存，旧配置备份为 config.dae.bak'"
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
 }H/bin/boxctl"
        [ -x "${'$' }B" ] || exit 0
        while [ "${'$' }(getprop sys.boot_completed)" != "1" ]; do sleep 2; done
        sleep 2
        mkdir -p "${'$' }H/run"
        "${'$' }B" --home "$H" --core honk --bin-path "${'$' }H/bin/honk-core" --config "${'$' }H/config.dae" boot >> "${'$' }H/run/boot.log" 2>&1
        HONK_BOOT_EOF
        chmod 0755 '$BOOT_SERVICE.new'
        mv -f '$BOOT_SERVICE.new' '$BOOT_SERVICE'
        echo '已安装开机自动服务控制入口'
        """.trimIndent()
    )

    fun status(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' status && " +
            "'$BIN/boxctl' --home '$HOME' monitor status"
    )

    fun start(): RootResult = root(
        """
        test -x '$BIN/boxctl' || { echo 'boxctl 未安装，请重新打开应用部署运行文件'; exit 1; }
        test -x '$BIN/honk-core' || { echo 'honk-core 未安装'; exit 1; }
        test -s '$HOME/config.dae' || { echo '缺少 config.dae'; exit 1; }
        if awk '!/^[[:space:]]*#/ { sub(/[[:space:]]+#.*/, ""); print }' '$HOME/config.dae' | grep -Eiq 'your-password|your-subscription-url|00000000-0000-0000-0000-000000000000|@(hk|tw|sg|jp|us|cdn)[.]example[.]com'; then
          echo '当前仍是示例配置，请先在配置页替换示例节点或订阅信息'
          exit 2
        fi
        '$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' boot
        """.trimIndent()
    )

    fun stop(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' down"
    )

    fun readConfig(): RootResult = root(
        "if [ -f '$HOME/config.dae' ]; then cat '$HOME/config.dae'; else echo '配置文件不存在'; exit 1; fi"
    )

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
            root(
                "if [ -f '$HOME/config.dae' ]; then cp '$HOME/config.dae' '$HOME/config.dae.bak'; fi; " +
                    "cp ${q(staged.absolutePath)} '$HOME/config.dae.new'; " +
                    "chmod 0600 '$HOME/config.dae.new'; mv -f '$HOME/config.dae.new' '$HOME/config.dae'; " +
                    "echo '配置已保存，旧配置备份为 config.dae.bak'"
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
}H/config.dae" boot >> "${'H/run/boot.log" 2>&1
        HONK_BOOT_EOF
        chmod 0755 '$BOOT_SERVICE.new'
        mv -f '$BOOT_SERVICE.new' '$BOOT_SERVICE'
        echo '已安装开机自动服务控制入口'
        """.trimIndent()
    )

    fun status(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' status && " +
            "'$BIN/boxctl' --home '$HOME' monitor status"
    )

    fun start(): RootResult = root(
        """
        test -x '$BIN/boxctl' || { echo 'boxctl 未安装，请重新打开应用部署运行文件'; exit 1; }
        test -x '$BIN/honk-core' || { echo 'honk-core 未安装'; exit 1; }
        test -s '$HOME/config.dae' || { echo '缺少 config.dae'; exit 1; }
        if awk '!/^[[:space:]]*#/ { sub(/[[:space:]]+#.*/, ""); print }' '$HOME/config.dae' | grep -Eiq 'your-password|your-subscription-url|00000000-0000-0000-0000-000000000000|@(hk|tw|sg|jp|us|cdn)[.]example[.]com'; then
          echo '当前仍是示例配置，请先在配置页替换示例节点或订阅信息'
          exit 2
        fi
        '$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' boot
        """.trimIndent()
    )

    fun stop(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' down"
    )

    fun readConfig(): RootResult = root(
        "if [ -f '$HOME/config.dae' ]; then cat '$HOME/config.dae'; else echo '配置文件不存在'; exit 1; fi"
    )

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
            root(
                "if [ -f '$HOME/config.dae' ]; then cp '$HOME/config.dae' '$HOME/config.dae.bak'; fi; " +
                    "cp ${q(staged.absolutePath)} '$HOME/config.dae.new'; " +
                    "chmod 0600 '$HOME/config.dae.new'; mv -f '$HOME/config.dae.new' '$HOME/config.dae'; " +
                    "echo '配置已保存，旧配置备份为 config.dae.bak'"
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
 }H/bin/boxctl"
        [ -x "${'$' }B" ] || exit 0
        while [ "${'$' }(getprop sys.boot_completed)" != "1" ]; do sleep 2; done
        sleep 2
        mkdir -p "${'$' }H/run"
        "${'$' }B" --home "$H" --core honk --bin-path "${'$' }H/bin/honk-core" --config "${'$' }H/config.dae" boot >> "${'$' }H/run/boot.log" 2>&1
        HONK_BOOT_EOF
        chmod 0755 '$BOOT_SERVICE.new'
        mv -f '$BOOT_SERVICE.new' '$BOOT_SERVICE'
        echo '已安装开机自动服务控制入口'
        """.trimIndent()
    )

    fun status(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' status && " +
            "'$BIN/boxctl' --home '$HOME' monitor status"
    )

    fun start(): RootResult = root(
        """
        test -x '$BIN/boxctl' || { echo 'boxctl 未安装，请重新打开应用部署运行文件'; exit 1; }
        test -x '$BIN/honk-core' || { echo 'honk-core 未安装'; exit 1; }
        test -s '$HOME/config.dae' || { echo '缺少 config.dae'; exit 1; }
        if awk '!/^[[:space:]]*#/ { sub(/[[:space:]]+#.*/, ""); print }' '$HOME/config.dae' | grep -Eiq 'your-password|your-subscription-url|00000000-0000-0000-0000-000000000000|@(hk|tw|sg|jp|us|cdn)[.]example[.]com'; then
          echo '当前仍是示例配置，请先在配置页替换示例节点或订阅信息'
          exit 2
        fi
        '$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' boot
        """.trimIndent()
    )

    fun stop(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' down"
    )

    fun readConfig(): RootResult = root(
        "if [ -f '$HOME/config.dae' ]; then cat '$HOME/config.dae'; else echo '配置文件不存在'; exit 1; fi"
    )

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
            root(
                "if [ -f '$HOME/config.dae' ]; then cp '$HOME/config.dae' '$HOME/config.dae.bak'; fi; " +
                    "cp ${q(staged.absolutePath)} '$HOME/config.dae.new'; " +
                    "chmod 0600 '$HOME/config.dae.new'; mv -f '$HOME/config.dae.new' '$HOME/config.dae'; " +
                    "echo '配置已保存，旧配置备份为 config.dae.bak'"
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
 }H" --core honk --bin-path "${'$' }H/bin/honk-core" --config "${'$' }H/config.dae" boot >> "${'$' }H/run/boot.log" 2>&1
        HONK_BOOT_EOF
        chmod 0755 '$BOOT_SERVICE.new'
        mv -f '$BOOT_SERVICE.new' '$BOOT_SERVICE'
        echo '已安装开机自动服务控制入口'
        """.trimIndent()
    )

    fun status(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' status && " +
            "'$BIN/boxctl' --home '$HOME' monitor status"
    )

    fun start(): RootResult = root(
        """
        test -x '$BIN/boxctl' || { echo 'boxctl 未安装，请重新打开应用部署运行文件'; exit 1; }
        test -x '$BIN/honk-core' || { echo 'honk-core 未安装'; exit 1; }
        test -s '$HOME/config.dae' || { echo '缺少 config.dae'; exit 1; }
        if awk '!/^[[:space:]]*#/ { sub(/[[:space:]]+#.*/, ""); print }' '$HOME/config.dae' | grep -Eiq 'your-password|your-subscription-url|00000000-0000-0000-0000-000000000000|@(hk|tw|sg|jp|us|cdn)[.]example[.]com'; then
          echo '当前仍是示例配置，请先在配置页替换示例节点或订阅信息'
          exit 2
        fi
        '$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' boot
        """.trimIndent()
    )

    fun stop(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' down"
    )

    fun readConfig(): RootResult = root(
        "if [ -f '$HOME/config.dae' ]; then cat '$HOME/config.dae'; else echo '配置文件不存在'; exit 1; fi"
    )

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
            root(
                "if [ -f '$HOME/config.dae' ]; then cp '$HOME/config.dae' '$HOME/config.dae.bak'; fi; " +
                    "cp ${q(staged.absolutePath)} '$HOME/config.dae.new'; " +
                    "chmod 0600 '$HOME/config.dae.new'; mv -f '$HOME/config.dae.new' '$HOME/config.dae'; " +
                    "echo '配置已保存，旧配置备份为 config.dae.bak'"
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
 }H/bin/boxctl"
        [ -x "${'$' }B" ] || exit 0
        while [ "${'$' }(getprop sys.boot_completed)" != "1" ]; do sleep 2; done
        sleep 2
        mkdir -p "${'$' }H/run"
        "${'$' }B" --home "$H" --core honk --bin-path "${'$' }H/bin/honk-core" --config "${'$' }H/config.dae" boot >> "${'$' }H/run/boot.log" 2>&1
        HONK_BOOT_EOF
        chmod 0755 '$BOOT_SERVICE.new'
        mv -f '$BOOT_SERVICE.new' '$BOOT_SERVICE'
        echo '已安装开机自动服务控制入口'
        """.trimIndent()
    )

    fun status(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' status && " +
            "'$BIN/boxctl' --home '$HOME' monitor status"
    )

    fun start(): RootResult = root(
        """
        test -x '$BIN/boxctl' || { echo 'boxctl 未安装，请重新打开应用部署运行文件'; exit 1; }
        test -x '$BIN/honk-core' || { echo 'honk-core 未安装'; exit 1; }
        test -s '$HOME/config.dae' || { echo '缺少 config.dae'; exit 1; }
        if awk '!/^[[:space:]]*#/ { sub(/[[:space:]]+#.*/, ""); print }' '$HOME/config.dae' | grep -Eiq 'your-password|your-subscription-url|00000000-0000-0000-0000-000000000000|@(hk|tw|sg|jp|us|cdn)[.]example[.]com'; then
          echo '当前仍是示例配置，请先在配置页替换示例节点或订阅信息'
          exit 2
        fi
        '$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' boot
        """.trimIndent()
    )

    fun stop(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' down"
    )

    fun readConfig(): RootResult = root(
        "if [ -f '$HOME/config.dae' ]; then cat '$HOME/config.dae'; else echo '配置文件不存在'; exit 1; fi"
    )

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
            root(
                "if [ -f '$HOME/config.dae' ]; then cp '$HOME/config.dae' '$HOME/config.dae.bak'; fi; " +
                    "cp ${q(staged.absolutePath)} '$HOME/config.dae.new'; " +
                    "chmod 0600 '$HOME/config.dae.new'; mv -f '$HOME/config.dae.new' '$HOME/config.dae'; " +
                    "echo '配置已保存，旧配置备份为 config.dae.bak'"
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
}H/run/boot.log" 2>&1
        HONK_BOOT_EOF
        chmod 0755 '$BOOT_SERVICE.new'
        mv -f '$BOOT_SERVICE.new' '$BOOT_SERVICE'
        echo '已安装开机自动服务控制入口'
        """.trimIndent()
    )

    fun status(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' status && " +
            "'$BIN/boxctl' --home '$HOME' monitor status"
    )

    fun start(): RootResult = root(
        """
        test -x '$BIN/boxctl' || { echo 'boxctl 未安装，请重新打开应用部署运行文件'; exit 1; }
        test -x '$BIN/honk-core' || { echo 'honk-core 未安装'; exit 1; }
        test -s '$HOME/config.dae' || { echo '缺少 config.dae'; exit 1; }
        if awk '!/^[[:space:]]*#/ { sub(/[[:space:]]+#.*/, ""); print }' '$HOME/config.dae' | grep -Eiq 'your-password|your-subscription-url|00000000-0000-0000-0000-000000000000|@(hk|tw|sg|jp|us|cdn)[.]example[.]com'; then
          echo '当前仍是示例配置，请先在配置页替换示例节点或订阅信息'
          exit 2
        fi
        '$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' boot
        """.trimIndent()
    )

    fun stop(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' down"
    )

    fun readConfig(): RootResult = root(
        "if [ -f '$HOME/config.dae' ]; then cat '$HOME/config.dae'; else echo '配置文件不存在'; exit 1; fi"
    )

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
            root(
                "if [ -f '$HOME/config.dae' ]; then cp '$HOME/config.dae' '$HOME/config.dae.bak'; fi; " +
                    "cp ${q(staged.absolutePath)} '$HOME/config.dae.new'; " +
                    "chmod 0600 '$HOME/config.dae.new'; mv -f '$HOME/config.dae.new' '$HOME/config.dae'; " +
                    "echo '配置已保存，旧配置备份为 config.dae.bak'"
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
 }H/bin/boxctl"
        [ -x "${'B" ] || exit 0
        while [ "${'$' }(getprop sys.boot_completed)" != "1" ]; do sleep 2; done
        sleep 2
        mkdir -p "${'$' }H/run"
        "${'$' }B" --home "$H" --core honk --bin-path "${'$' }H/bin/honk-core" --config "${'$' }H/config.dae" boot >> "${'$' }H/run/boot.log" 2>&1
        HONK_BOOT_EOF
        chmod 0755 '$BOOT_SERVICE.new'
        mv -f '$BOOT_SERVICE.new' '$BOOT_SERVICE'
        echo '已安装开机自动服务控制入口'
        """.trimIndent()
    )

    fun status(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' status && " +
            "'$BIN/boxctl' --home '$HOME' monitor status"
    )

    fun start(): RootResult = root(
        """
        test -x '$BIN/boxctl' || { echo 'boxctl 未安装，请重新打开应用部署运行文件'; exit 1; }
        test -x '$BIN/honk-core' || { echo 'honk-core 未安装'; exit 1; }
        test -s '$HOME/config.dae' || { echo '缺少 config.dae'; exit 1; }
        if awk '!/^[[:space:]]*#/ { sub(/[[:space:]]+#.*/, ""); print }' '$HOME/config.dae' | grep -Eiq 'your-password|your-subscription-url|00000000-0000-0000-0000-000000000000|@(hk|tw|sg|jp|us|cdn)[.]example[.]com'; then
          echo '当前仍是示例配置，请先在配置页替换示例节点或订阅信息'
          exit 2
        fi
        '$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' boot
        """.trimIndent()
    )

    fun stop(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' down"
    )

    fun readConfig(): RootResult = root(
        "if [ -f '$HOME/config.dae' ]; then cat '$HOME/config.dae'; else echo '配置文件不存在'; exit 1; fi"
    )

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
            root(
                "if [ -f '$HOME/config.dae' ]; then cp '$HOME/config.dae' '$HOME/config.dae.bak'; fi; " +
                    "cp ${q(staged.absolutePath)} '$HOME/config.dae.new'; " +
                    "chmod 0600 '$HOME/config.dae.new'; mv -f '$HOME/config.dae.new' '$HOME/config.dae'; " +
                    "echo '配置已保存，旧配置备份为 config.dae.bak'"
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
 }H" --core honk --bin-path "${'$' }H/bin/honk-core" --config "${'$' }H/config.dae" boot >> "${'$' }H/run/boot.log" 2>&1
        HONK_BOOT_EOF
        chmod 0755 '$BOOT_SERVICE.new'
        mv -f '$BOOT_SERVICE.new' '$BOOT_SERVICE'
        echo '已安装开机自动服务控制入口'
        """.trimIndent()
    )

    fun status(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' status && " +
            "'$BIN/boxctl' --home '$HOME' monitor status"
    )

    fun start(): RootResult = root(
        """
        test -x '$BIN/boxctl' || { echo 'boxctl 未安装，请重新打开应用部署运行文件'; exit 1; }
        test -x '$BIN/honk-core' || { echo 'honk-core 未安装'; exit 1; }
        test -s '$HOME/config.dae' || { echo '缺少 config.dae'; exit 1; }
        if awk '!/^[[:space:]]*#/ { sub(/[[:space:]]+#.*/, ""); print }' '$HOME/config.dae' | grep -Eiq 'your-password|your-subscription-url|00000000-0000-0000-0000-000000000000|@(hk|tw|sg|jp|us|cdn)[.]example[.]com'; then
          echo '当前仍是示例配置，请先在配置页替换示例节点或订阅信息'
          exit 2
        fi
        '$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' boot
        """.trimIndent()
    )

    fun stop(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' down"
    )

    fun readConfig(): RootResult = root(
        "if [ -f '$HOME/config.dae' ]; then cat '$HOME/config.dae'; else echo '配置文件不存在'; exit 1; fi"
    )

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
            root(
                "if [ -f '$HOME/config.dae' ]; then cp '$HOME/config.dae' '$HOME/config.dae.bak'; fi; " +
                    "cp ${q(staged.absolutePath)} '$HOME/config.dae.new'; " +
                    "chmod 0600 '$HOME/config.dae.new'; mv -f '$HOME/config.dae.new' '$HOME/config.dae'; " +
                    "echo '配置已保存，旧配置备份为 config.dae.bak'"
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
 }H/bin/boxctl"
        [ -x "${'$' }B" ] || exit 0
        while [ "${'$' }(getprop sys.boot_completed)" != "1" ]; do sleep 2; done
        sleep 2
        mkdir -p "${'$' }H/run"
        "${'$' }B" --home "$H" --core honk --bin-path "${'$' }H/bin/honk-core" --config "${'$' }H/config.dae" boot >> "${'$' }H/run/boot.log" 2>&1
        HONK_BOOT_EOF
        chmod 0755 '$BOOT_SERVICE.new'
        mv -f '$BOOT_SERVICE.new' '$BOOT_SERVICE'
        echo '已安装开机自动服务控制入口'
        """.trimIndent()
    )

    fun status(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' status && " +
            "'$BIN/boxctl' --home '$HOME' monitor status"
    )

    fun start(): RootResult = root(
        """
        test -x '$BIN/boxctl' || { echo 'boxctl 未安装，请重新打开应用部署运行文件'; exit 1; }
        test -x '$BIN/honk-core' || { echo 'honk-core 未安装'; exit 1; }
        test -s '$HOME/config.dae' || { echo '缺少 config.dae'; exit 1; }
        if awk '!/^[[:space:]]*#/ { sub(/[[:space:]]+#.*/, ""); print }' '$HOME/config.dae' | grep -Eiq 'your-password|your-subscription-url|00000000-0000-0000-0000-000000000000|@(hk|tw|sg|jp|us|cdn)[.]example[.]com'; then
          echo '当前仍是示例配置，请先在配置页替换示例节点或订阅信息'
          exit 2
        fi
        '$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' boot
        """.trimIndent()
    )

    fun stop(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' down"
    )

    fun readConfig(): RootResult = root(
        "if [ -f '$HOME/config.dae' ]; then cat '$HOME/config.dae'; else echo '配置文件不存在'; exit 1; fi"
    )

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
            root(
                "if [ -f '$HOME/config.dae' ]; then cp '$HOME/config.dae' '$HOME/config.dae.bak'; fi; " +
                    "cp ${q(staged.absolutePath)} '$HOME/config.dae.new'; " +
                    "chmod 0600 '$HOME/config.dae.new'; mv -f '$HOME/config.dae.new' '$HOME/config.dae'; " +
                    "echo '配置已保存，旧配置备份为 config.dae.bak'"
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
}B" ] || exit 0
        while [ "${'(getprop sys.boot_completed)" != "1" ]; do sleep 2; done
        sleep 2
        mkdir -p "${'$' }H/run"
        "${'$' }B" --home "$H" --core honk --bin-path "${'$' }H/bin/honk-core" --config "${'$' }H/config.dae" boot >> "${'$' }H/run/boot.log" 2>&1
        HONK_BOOT_EOF
        chmod 0755 '$BOOT_SERVICE.new'
        mv -f '$BOOT_SERVICE.new' '$BOOT_SERVICE'
        echo '已安装开机自动服务控制入口'
        """.trimIndent()
    )

    fun status(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' status && " +
            "'$BIN/boxctl' --home '$HOME' monitor status"
    )

    fun start(): RootResult = root(
        """
        test -x '$BIN/boxctl' || { echo 'boxctl 未安装，请重新打开应用部署运行文件'; exit 1; }
        test -x '$BIN/honk-core' || { echo 'honk-core 未安装'; exit 1; }
        test -s '$HOME/config.dae' || { echo '缺少 config.dae'; exit 1; }
        if awk '!/^[[:space:]]*#/ { sub(/[[:space:]]+#.*/, ""); print }' '$HOME/config.dae' | grep -Eiq 'your-password|your-subscription-url|00000000-0000-0000-0000-000000000000|@(hk|tw|sg|jp|us|cdn)[.]example[.]com'; then
          echo '当前仍是示例配置，请先在配置页替换示例节点或订阅信息'
          exit 2
        fi
        '$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' boot
        """.trimIndent()
    )

    fun stop(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' down"
    )

    fun readConfig(): RootResult = root(
        "if [ -f '$HOME/config.dae' ]; then cat '$HOME/config.dae'; else echo '配置文件不存在'; exit 1; fi"
    )

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
            root(
                "if [ -f '$HOME/config.dae' ]; then cp '$HOME/config.dae' '$HOME/config.dae.bak'; fi; " +
                    "cp ${q(staged.absolutePath)} '$HOME/config.dae.new'; " +
                    "chmod 0600 '$HOME/config.dae.new'; mv -f '$HOME/config.dae.new' '$HOME/config.dae'; " +
                    "echo '配置已保存，旧配置备份为 config.dae.bak'"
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
 }H" --core honk --bin-path "${'$' }H/bin/honk-core" --config "${'$' }H/config.dae" boot >> "${'$' }H/run/boot.log" 2>&1
        HONK_BOOT_EOF
        chmod 0755 '$BOOT_SERVICE.new'
        mv -f '$BOOT_SERVICE.new' '$BOOT_SERVICE'
        echo '已安装开机自动服务控制入口'
        """.trimIndent()
    )

    fun status(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' status && " +
            "'$BIN/boxctl' --home '$HOME' monitor status"
    )

    fun start(): RootResult = root(
        """
        test -x '$BIN/boxctl' || { echo 'boxctl 未安装，请重新打开应用部署运行文件'; exit 1; }
        test -x '$BIN/honk-core' || { echo 'honk-core 未安装'; exit 1; }
        test -s '$HOME/config.dae' || { echo '缺少 config.dae'; exit 1; }
        if awk '!/^[[:space:]]*#/ { sub(/[[:space:]]+#.*/, ""); print }' '$HOME/config.dae' | grep -Eiq 'your-password|your-subscription-url|00000000-0000-0000-0000-000000000000|@(hk|tw|sg|jp|us|cdn)[.]example[.]com'; then
          echo '当前仍是示例配置，请先在配置页替换示例节点或订阅信息'
          exit 2
        fi
        '$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' boot
        """.trimIndent()
    )

    fun stop(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' down"
    )

    fun readConfig(): RootResult = root(
        "if [ -f '$HOME/config.dae' ]; then cat '$HOME/config.dae'; else echo '配置文件不存在'; exit 1; fi"
    )

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
            root(
                "if [ -f '$HOME/config.dae' ]; then cp '$HOME/config.dae' '$HOME/config.dae.bak'; fi; " +
                    "cp ${q(staged.absolutePath)} '$HOME/config.dae.new'; " +
                    "chmod 0600 '$HOME/config.dae.new'; mv -f '$HOME/config.dae.new' '$HOME/config.dae'; " +
                    "echo '配置已保存，旧配置备份为 config.dae.bak'"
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
 }H/bin/boxctl"
        [ -x "${'$' }B" ] || exit 0
        while [ "${'$' }(getprop sys.boot_completed)" != "1" ]; do sleep 2; done
        sleep 2
        mkdir -p "${'$' }H/run"
        "${'$' }B" --home "$H" --core honk --bin-path "${'$' }H/bin/honk-core" --config "${'$' }H/config.dae" boot >> "${'$' }H/run/boot.log" 2>&1
        HONK_BOOT_EOF
        chmod 0755 '$BOOT_SERVICE.new'
        mv -f '$BOOT_SERVICE.new' '$BOOT_SERVICE'
        echo '已安装开机自动服务控制入口'
        """.trimIndent()
    )

    fun status(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' status && " +
            "'$BIN/boxctl' --home '$HOME' monitor status"
    )

    fun start(): RootResult = root(
        """
        test -x '$BIN/boxctl' || { echo 'boxctl 未安装，请重新打开应用部署运行文件'; exit 1; }
        test -x '$BIN/honk-core' || { echo 'honk-core 未安装'; exit 1; }
        test -s '$HOME/config.dae' || { echo '缺少 config.dae'; exit 1; }
        if awk '!/^[[:space:]]*#/ { sub(/[[:space:]]+#.*/, ""); print }' '$HOME/config.dae' | grep -Eiq 'your-password|your-subscription-url|00000000-0000-0000-0000-000000000000|@(hk|tw|sg|jp|us|cdn)[.]example[.]com'; then
          echo '当前仍是示例配置，请先在配置页替换示例节点或订阅信息'
          exit 2
        fi
        '$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' boot
        """.trimIndent()
    )

    fun stop(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' down"
    )

    fun readConfig(): RootResult = root(
        "if [ -f '$HOME/config.dae' ]; then cat '$HOME/config.dae'; else echo '配置文件不存在'; exit 1; fi"
    )

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
            root(
                "if [ -f '$HOME/config.dae' ]; then cp '$HOME/config.dae' '$HOME/config.dae.bak'; fi; " +
                    "cp ${q(staged.absolutePath)} '$HOME/config.dae.new'; " +
                    "chmod 0600 '$HOME/config.dae.new'; mv -f '$HOME/config.dae.new' '$HOME/config.dae'; " +
                    "echo '配置已保存，旧配置备份为 config.dae.bak'"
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
}(getprop sys.boot_completed)" != "1" ]; do sleep 2; done
        sleep 2
        mkdir -p "${'H/run"
        "${'$' }B" --home "$H" --core honk --bin-path "${'$' }H/bin/honk-core" --config "${'$' }H/config.dae" boot >> "${'$' }H/run/boot.log" 2>&1
        HONK_BOOT_EOF
        chmod 0755 '$BOOT_SERVICE.new'
        mv -f '$BOOT_SERVICE.new' '$BOOT_SERVICE'
        echo '已安装开机自动服务控制入口'
        """.trimIndent()
    )

    fun status(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' status && " +
            "'$BIN/boxctl' --home '$HOME' monitor status"
    )

    fun start(): RootResult = root(
        """
        test -x '$BIN/boxctl' || { echo 'boxctl 未安装，请重新打开应用部署运行文件'; exit 1; }
        test -x '$BIN/honk-core' || { echo 'honk-core 未安装'; exit 1; }
        test -s '$HOME/config.dae' || { echo '缺少 config.dae'; exit 1; }
        if awk '!/^[[:space:]]*#/ { sub(/[[:space:]]+#.*/, ""); print }' '$HOME/config.dae' | grep -Eiq 'your-password|your-subscription-url|00000000-0000-0000-0000-000000000000|@(hk|tw|sg|jp|us|cdn)[.]example[.]com'; then
          echo '当前仍是示例配置，请先在配置页替换示例节点或订阅信息'
          exit 2
        fi
        '$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' boot
        """.trimIndent()
    )

    fun stop(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' down"
    )

    fun readConfig(): RootResult = root(
        "if [ -f '$HOME/config.dae' ]; then cat '$HOME/config.dae'; else echo '配置文件不存在'; exit 1; fi"
    )

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
            root(
                "if [ -f '$HOME/config.dae' ]; then cp '$HOME/config.dae' '$HOME/config.dae.bak'; fi; " +
                    "cp ${q(staged.absolutePath)} '$HOME/config.dae.new'; " +
                    "chmod 0600 '$HOME/config.dae.new'; mv -f '$HOME/config.dae.new' '$HOME/config.dae'; " +
                    "echo '配置已保存，旧配置备份为 config.dae.bak'"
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
 }H" --core honk --bin-path "${'$' }H/bin/honk-core" --config "${'$' }H/config.dae" boot >> "${'$' }H/run/boot.log" 2>&1
        HONK_BOOT_EOF
        chmod 0755 '$BOOT_SERVICE.new'
        mv -f '$BOOT_SERVICE.new' '$BOOT_SERVICE'
        echo '已安装开机自动服务控制入口'
        """.trimIndent()
    )

    fun status(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' status && " +
            "'$BIN/boxctl' --home '$HOME' monitor status"
    )

    fun start(): RootResult = root(
        """
        test -x '$BIN/boxctl' || { echo 'boxctl 未安装，请重新打开应用部署运行文件'; exit 1; }
        test -x '$BIN/honk-core' || { echo 'honk-core 未安装'; exit 1; }
        test -s '$HOME/config.dae' || { echo '缺少 config.dae'; exit 1; }
        if awk '!/^[[:space:]]*#/ { sub(/[[:space:]]+#.*/, ""); print }' '$HOME/config.dae' | grep -Eiq 'your-password|your-subscription-url|00000000-0000-0000-0000-000000000000|@(hk|tw|sg|jp|us|cdn)[.]example[.]com'; then
          echo '当前仍是示例配置，请先在配置页替换示例节点或订阅信息'
          exit 2
        fi
        '$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' boot
        """.trimIndent()
    )

    fun stop(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' down"
    )

    fun readConfig(): RootResult = root(
        "if [ -f '$HOME/config.dae' ]; then cat '$HOME/config.dae'; else echo '配置文件不存在'; exit 1; fi"
    )

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
            root(
                "if [ -f '$HOME/config.dae' ]; then cp '$HOME/config.dae' '$HOME/config.dae.bak'; fi; " +
                    "cp ${q(staged.absolutePath)} '$HOME/config.dae.new'; " +
                    "chmod 0600 '$HOME/config.dae.new'; mv -f '$HOME/config.dae.new' '$HOME/config.dae'; " +
                    "echo '配置已保存，旧配置备份为 config.dae.bak'"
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
 }H/bin/boxctl"
        [ -x "${'$' }B" ] || exit 0
        while [ "${'$' }(getprop sys.boot_completed)" != "1" ]; do sleep 2; done
        sleep 2
        mkdir -p "${'$' }H/run"
        "${'$' }B" --home "$H" --core honk --bin-path "${'$' }H/bin/honk-core" --config "${'$' }H/config.dae" boot >> "${'$' }H/run/boot.log" 2>&1
        HONK_BOOT_EOF
        chmod 0755 '$BOOT_SERVICE.new'
        mv -f '$BOOT_SERVICE.new' '$BOOT_SERVICE'
        echo '已安装开机自动服务控制入口'
        """.trimIndent()
    )

    fun status(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' status && " +
            "'$BIN/boxctl' --home '$HOME' monitor status"
    )

    fun start(): RootResult = root(
        """
        test -x '$BIN/boxctl' || { echo 'boxctl 未安装，请重新打开应用部署运行文件'; exit 1; }
        test -x '$BIN/honk-core' || { echo 'honk-core 未安装'; exit 1; }
        test -s '$HOME/config.dae' || { echo '缺少 config.dae'; exit 1; }
        if awk '!/^[[:space:]]*#/ { sub(/[[:space:]]+#.*/, ""); print }' '$HOME/config.dae' | grep -Eiq 'your-password|your-subscription-url|00000000-0000-0000-0000-000000000000|@(hk|tw|sg|jp|us|cdn)[.]example[.]com'; then
          echo '当前仍是示例配置，请先在配置页替换示例节点或订阅信息'
          exit 2
        fi
        '$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' boot
        """.trimIndent()
    )

    fun stop(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' down"
    )

    fun readConfig(): RootResult = root(
        "if [ -f '$HOME/config.dae' ]; then cat '$HOME/config.dae'; else echo '配置文件不存在'; exit 1; fi"
    )

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
            root(
                "if [ -f '$HOME/config.dae' ]; then cp '$HOME/config.dae' '$HOME/config.dae.bak'; fi; " +
                    "cp ${q(staged.absolutePath)} '$HOME/config.dae.new'; " +
                    "chmod 0600 '$HOME/config.dae.new'; mv -f '$HOME/config.dae.new' '$HOME/config.dae'; " +
                    "echo '配置已保存，旧配置备份为 config.dae.bak'"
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
}H/run"
        "${'B" --home "$H" --core honk --bin-path "${'$' }H/bin/honk-core" --config "${'$' }H/config.dae" boot >> "${'$' }H/run/boot.log" 2>&1
        HONK_BOOT_EOF
        chmod 0755 '$BOOT_SERVICE.new'
        mv -f '$BOOT_SERVICE.new' '$BOOT_SERVICE'
        echo '已安装开机自动服务控制入口'
        """.trimIndent()
    )

    fun status(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' status && " +
            "'$BIN/boxctl' --home '$HOME' monitor status"
    )

    fun start(): RootResult = root(
        """
        test -x '$BIN/boxctl' || { echo 'boxctl 未安装，请重新打开应用部署运行文件'; exit 1; }
        test -x '$BIN/honk-core' || { echo 'honk-core 未安装'; exit 1; }
        test -s '$HOME/config.dae' || { echo '缺少 config.dae'; exit 1; }
        if awk '!/^[[:space:]]*#/ { sub(/[[:space:]]+#.*/, ""); print }' '$HOME/config.dae' | grep -Eiq 'your-password|your-subscription-url|00000000-0000-0000-0000-000000000000|@(hk|tw|sg|jp|us|cdn)[.]example[.]com'; then
          echo '当前仍是示例配置，请先在配置页替换示例节点或订阅信息'
          exit 2
        fi
        '$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' boot
        """.trimIndent()
    )

    fun stop(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' down"
    )

    fun readConfig(): RootResult = root(
        "if [ -f '$HOME/config.dae' ]; then cat '$HOME/config.dae'; else echo '配置文件不存在'; exit 1; fi"
    )

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
            root(
                "if [ -f '$HOME/config.dae' ]; then cp '$HOME/config.dae' '$HOME/config.dae.bak'; fi; " +
                    "cp ${q(staged.absolutePath)} '$HOME/config.dae.new'; " +
                    "chmod 0600 '$HOME/config.dae.new'; mv -f '$HOME/config.dae.new' '$HOME/config.dae'; " +
                    "echo '配置已保存，旧配置备份为 config.dae.bak'"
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
 }H" --core honk --bin-path "${'$' }H/bin/honk-core" --config "${'$' }H/config.dae" boot >> "${'$' }H/run/boot.log" 2>&1
        HONK_BOOT_EOF
        chmod 0755 '$BOOT_SERVICE.new'
        mv -f '$BOOT_SERVICE.new' '$BOOT_SERVICE'
        echo '已安装开机自动服务控制入口'
        """.trimIndent()
    )

    fun status(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' status && " +
            "'$BIN/boxctl' --home '$HOME' monitor status"
    )

    fun start(): RootResult = root(
        """
        test -x '$BIN/boxctl' || { echo 'boxctl 未安装，请重新打开应用部署运行文件'; exit 1; }
        test -x '$BIN/honk-core' || { echo 'honk-core 未安装'; exit 1; }
        test -s '$HOME/config.dae' || { echo '缺少 config.dae'; exit 1; }
        if awk '!/^[[:space:]]*#/ { sub(/[[:space:]]+#.*/, ""); print }' '$HOME/config.dae' | grep -Eiq 'your-password|your-subscription-url|00000000-0000-0000-0000-000000000000|@(hk|tw|sg|jp|us|cdn)[.]example[.]com'; then
          echo '当前仍是示例配置，请先在配置页替换示例节点或订阅信息'
          exit 2
        fi
        '$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' boot
        """.trimIndent()
    )

    fun stop(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' down"
    )

    fun readConfig(): RootResult = root(
        "if [ -f '$HOME/config.dae' ]; then cat '$HOME/config.dae'; else echo '配置文件不存在'; exit 1; fi"
    )

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
            root(
                "if [ -f '$HOME/config.dae' ]; then cp '$HOME/config.dae' '$HOME/config.dae.bak'; fi; " +
                    "cp ${q(staged.absolutePath)} '$HOME/config.dae.new'; " +
                    "chmod 0600 '$HOME/config.dae.new'; mv -f '$HOME/config.dae.new' '$HOME/config.dae'; " +
                    "echo '配置已保存，旧配置备份为 config.dae.bak'"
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
 }H/bin/boxctl"
        [ -x "${'$' }B" ] || exit 0
        while [ "${'$' }(getprop sys.boot_completed)" != "1" ]; do sleep 2; done
        sleep 2
        mkdir -p "${'$' }H/run"
        "${'$' }B" --home "$H" --core honk --bin-path "${'$' }H/bin/honk-core" --config "${'$' }H/config.dae" boot >> "${'$' }H/run/boot.log" 2>&1
        HONK_BOOT_EOF
        chmod 0755 '$BOOT_SERVICE.new'
        mv -f '$BOOT_SERVICE.new' '$BOOT_SERVICE'
        echo '已安装开机自动服务控制入口'
        """.trimIndent()
    )

    fun status(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' status && " +
            "'$BIN/boxctl' --home '$HOME' monitor status"
    )

    fun start(): RootResult = root(
        """
        test -x '$BIN/boxctl' || { echo 'boxctl 未安装，请重新打开应用部署运行文件'; exit 1; }
        test -x '$BIN/honk-core' || { echo 'honk-core 未安装'; exit 1; }
        test -s '$HOME/config.dae' || { echo '缺少 config.dae'; exit 1; }
        if awk '!/^[[:space:]]*#/ { sub(/[[:space:]]+#.*/, ""); print }' '$HOME/config.dae' | grep -Eiq 'your-password|your-subscription-url|00000000-0000-0000-0000-000000000000|@(hk|tw|sg|jp|us|cdn)[.]example[.]com'; then
          echo '当前仍是示例配置，请先在配置页替换示例节点或订阅信息'
          exit 2
        fi
        '$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' boot
        """.trimIndent()
    )

    fun stop(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' down"
    )

    fun readConfig(): RootResult = root(
        "if [ -f '$HOME/config.dae' ]; then cat '$HOME/config.dae'; else echo '配置文件不存在'; exit 1; fi"
    )

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
            root(
                "if [ -f '$HOME/config.dae' ]; then cp '$HOME/config.dae' '$HOME/config.dae.bak'; fi; " +
                    "cp ${q(staged.absolutePath)} '$HOME/config.dae.new'; " +
                    "chmod 0600 '$HOME/config.dae.new'; mv -f '$HOME/config.dae.new' '$HOME/config.dae'; " +
                    "echo '配置已保存，旧配置备份为 config.dae.bak'"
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
}B" --home "$H" --core honk --bin-path "${'H/bin/honk-core" --config "${'$' }H/config.dae" boot >> "${'$' }H/run/boot.log" 2>&1
        HONK_BOOT_EOF
        chmod 0755 '$BOOT_SERVICE.new'
        mv -f '$BOOT_SERVICE.new' '$BOOT_SERVICE'
        echo '已安装开机自动服务控制入口'
        """.trimIndent()
    )

    fun status(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' status && " +
            "'$BIN/boxctl' --home '$HOME' monitor status"
    )

    fun start(): RootResult = root(
        """
        test -x '$BIN/boxctl' || { echo 'boxctl 未安装，请重新打开应用部署运行文件'; exit 1; }
        test -x '$BIN/honk-core' || { echo 'honk-core 未安装'; exit 1; }
        test -s '$HOME/config.dae' || { echo '缺少 config.dae'; exit 1; }
        if awk '!/^[[:space:]]*#/ { sub(/[[:space:]]+#.*/, ""); print }' '$HOME/config.dae' | grep -Eiq 'your-password|your-subscription-url|00000000-0000-0000-0000-000000000000|@(hk|tw|sg|jp|us|cdn)[.]example[.]com'; then
          echo '当前仍是示例配置，请先在配置页替换示例节点或订阅信息'
          exit 2
        fi
        '$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' boot
        """.trimIndent()
    )

    fun stop(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' down"
    )

    fun readConfig(): RootResult = root(
        "if [ -f '$HOME/config.dae' ]; then cat '$HOME/config.dae'; else echo '配置文件不存在'; exit 1; fi"
    )

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
            root(
                "if [ -f '$HOME/config.dae' ]; then cp '$HOME/config.dae' '$HOME/config.dae.bak'; fi; " +
                    "cp ${q(staged.absolutePath)} '$HOME/config.dae.new'; " +
                    "chmod 0600 '$HOME/config.dae.new'; mv -f '$HOME/config.dae.new' '$HOME/config.dae'; " +
                    "echo '配置已保存，旧配置备份为 config.dae.bak'"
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
 }H" --core honk --bin-path "${'$' }H/bin/honk-core" --config "${'$' }H/config.dae" boot >> "${'$' }H/run/boot.log" 2>&1
        HONK_BOOT_EOF
        chmod 0755 '$BOOT_SERVICE.new'
        mv -f '$BOOT_SERVICE.new' '$BOOT_SERVICE'
        echo '已安装开机自动服务控制入口'
        """.trimIndent()
    )

    fun status(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' status && " +
            "'$BIN/boxctl' --home '$HOME' monitor status"
    )

    fun start(): RootResult = root(
        """
        test -x '$BIN/boxctl' || { echo 'boxctl 未安装，请重新打开应用部署运行文件'; exit 1; }
        test -x '$BIN/honk-core' || { echo 'honk-core 未安装'; exit 1; }
        test -s '$HOME/config.dae' || { echo '缺少 config.dae'; exit 1; }
        if awk '!/^[[:space:]]*#/ { sub(/[[:space:]]+#.*/, ""); print }' '$HOME/config.dae' | grep -Eiq 'your-password|your-subscription-url|00000000-0000-0000-0000-000000000000|@(hk|tw|sg|jp|us|cdn)[.]example[.]com'; then
          echo '当前仍是示例配置，请先在配置页替换示例节点或订阅信息'
          exit 2
        fi
        '$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' boot
        """.trimIndent()
    )

    fun stop(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' down"
    )

    fun readConfig(): RootResult = root(
        "if [ -f '$HOME/config.dae' ]; then cat '$HOME/config.dae'; else echo '配置文件不存在'; exit 1; fi"
    )

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
            root(
                "if [ -f '$HOME/config.dae' ]; then cp '$HOME/config.dae' '$HOME/config.dae.bak'; fi; " +
                    "cp ${q(staged.absolutePath)} '$HOME/config.dae.new'; " +
                    "chmod 0600 '$HOME/config.dae.new'; mv -f '$HOME/config.dae.new' '$HOME/config.dae'; " +
                    "echo '配置已保存，旧配置备份为 config.dae.bak'"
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
 }H/bin/boxctl"
        [ -x "${'$' }B" ] || exit 0
        while [ "${'$' }(getprop sys.boot_completed)" != "1" ]; do sleep 2; done
        sleep 2
        mkdir -p "${'$' }H/run"
        "${'$' }B" --home "$H" --core honk --bin-path "${'$' }H/bin/honk-core" --config "${'$' }H/config.dae" boot >> "${'$' }H/run/boot.log" 2>&1
        HONK_BOOT_EOF
        chmod 0755 '$BOOT_SERVICE.new'
        mv -f '$BOOT_SERVICE.new' '$BOOT_SERVICE'
        echo '已安装开机自动服务控制入口'
        """.trimIndent()
    )

    fun status(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' status && " +
            "'$BIN/boxctl' --home '$HOME' monitor status"
    )

    fun start(): RootResult = root(
        """
        test -x '$BIN/boxctl' || { echo 'boxctl 未安装，请重新打开应用部署运行文件'; exit 1; }
        test -x '$BIN/honk-core' || { echo 'honk-core 未安装'; exit 1; }
        test -s '$HOME/config.dae' || { echo '缺少 config.dae'; exit 1; }
        if awk '!/^[[:space:]]*#/ { sub(/[[:space:]]+#.*/, ""); print }' '$HOME/config.dae' | grep -Eiq 'your-password|your-subscription-url|00000000-0000-0000-0000-000000000000|@(hk|tw|sg|jp|us|cdn)[.]example[.]com'; then
          echo '当前仍是示例配置，请先在配置页替换示例节点或订阅信息'
          exit 2
        fi
        '$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' boot
        """.trimIndent()
    )

    fun stop(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' down"
    )

    fun readConfig(): RootResult = root(
        "if [ -f '$HOME/config.dae' ]; then cat '$HOME/config.dae'; else echo '配置文件不存在'; exit 1; fi"
    )

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
            root(
                "if [ -f '$HOME/config.dae' ]; then cp '$HOME/config.dae' '$HOME/config.dae.bak'; fi; " +
                    "cp ${q(staged.absolutePath)} '$HOME/config.dae.new'; " +
                    "chmod 0600 '$HOME/config.dae.new'; mv -f '$HOME/config.dae.new' '$HOME/config.dae'; " +
                    "echo '配置已保存，旧配置备份为 config.dae.bak'"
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
}H/bin/honk-core" --config "${'H/config.dae" boot >> "${'$' }H/run/boot.log" 2>&1
        HONK_BOOT_EOF
        chmod 0755 '$BOOT_SERVICE.new'
        mv -f '$BOOT_SERVICE.new' '$BOOT_SERVICE'
        echo '已安装开机自动服务控制入口'
        """.trimIndent()
    )

    fun status(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' status && " +
            "'$BIN/boxctl' --home '$HOME' monitor status"
    )

    fun start(): RootResult = root(
        """
        test -x '$BIN/boxctl' || { echo 'boxctl 未安装，请重新打开应用部署运行文件'; exit 1; }
        test -x '$BIN/honk-core' || { echo 'honk-core 未安装'; exit 1; }
        test -s '$HOME/config.dae' || { echo '缺少 config.dae'; exit 1; }
        if awk '!/^[[:space:]]*#/ { sub(/[[:space:]]+#.*/, ""); print }' '$HOME/config.dae' | grep -Eiq 'your-password|your-subscription-url|00000000-0000-0000-0000-000000000000|@(hk|tw|sg|jp|us|cdn)[.]example[.]com'; then
          echo '当前仍是示例配置，请先在配置页替换示例节点或订阅信息'
          exit 2
        fi
        '$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' boot
        """.trimIndent()
    )

    fun stop(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' down"
    )

    fun readConfig(): RootResult = root(
        "if [ -f '$HOME/config.dae' ]; then cat '$HOME/config.dae'; else echo '配置文件不存在'; exit 1; fi"
    )

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
            root(
                "if [ -f '$HOME/config.dae' ]; then cp '$HOME/config.dae' '$HOME/config.dae.bak'; fi; " +
                    "cp ${q(staged.absolutePath)} '$HOME/config.dae.new'; " +
                    "chmod 0600 '$HOME/config.dae.new'; mv -f '$HOME/config.dae.new' '$HOME/config.dae'; " +
                    "echo '配置已保存，旧配置备份为 config.dae.bak'"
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
 }H" --core honk --bin-path "${'$' }H/bin/honk-core" --config "${'$' }H/config.dae" boot >> "${'$' }H/run/boot.log" 2>&1
        HONK_BOOT_EOF
        chmod 0755 '$BOOT_SERVICE.new'
        mv -f '$BOOT_SERVICE.new' '$BOOT_SERVICE'
        echo '已安装开机自动服务控制入口'
        """.trimIndent()
    )

    fun status(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' status && " +
            "'$BIN/boxctl' --home '$HOME' monitor status"
    )

    fun start(): RootResult = root(
        """
        test -x '$BIN/boxctl' || { echo 'boxctl 未安装，请重新打开应用部署运行文件'; exit 1; }
        test -x '$BIN/honk-core' || { echo 'honk-core 未安装'; exit 1; }
        test -s '$HOME/config.dae' || { echo '缺少 config.dae'; exit 1; }
        if awk '!/^[[:space:]]*#/ { sub(/[[:space:]]+#.*/, ""); print }' '$HOME/config.dae' | grep -Eiq 'your-password|your-subscription-url|00000000-0000-0000-0000-000000000000|@(hk|tw|sg|jp|us|cdn)[.]example[.]com'; then
          echo '当前仍是示例配置，请先在配置页替换示例节点或订阅信息'
          exit 2
        fi
        '$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' boot
        """.trimIndent()
    )

    fun stop(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' down"
    )

    fun readConfig(): RootResult = root(
        "if [ -f '$HOME/config.dae' ]; then cat '$HOME/config.dae'; else echo '配置文件不存在'; exit 1; fi"
    )

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
            root(
                "if [ -f '$HOME/config.dae' ]; then cp '$HOME/config.dae' '$HOME/config.dae.bak'; fi; " +
                    "cp ${q(staged.absolutePath)} '$HOME/config.dae.new'; " +
                    "chmod 0600 '$HOME/config.dae.new'; mv -f '$HOME/config.dae.new' '$HOME/config.dae'; " +
                    "echo '配置已保存，旧配置备份为 config.dae.bak'"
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
 }H/bin/boxctl"
        [ -x "${'$' }B" ] || exit 0
        while [ "${'$' }(getprop sys.boot_completed)" != "1" ]; do sleep 2; done
        sleep 2
        mkdir -p "${'$' }H/run"
        "${'$' }B" --home "$H" --core honk --bin-path "${'$' }H/bin/honk-core" --config "${'$' }H/config.dae" boot >> "${'$' }H/run/boot.log" 2>&1
        HONK_BOOT_EOF
        chmod 0755 '$BOOT_SERVICE.new'
        mv -f '$BOOT_SERVICE.new' '$BOOT_SERVICE'
        echo '已安装开机自动服务控制入口'
        """.trimIndent()
    )

    fun status(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' status && " +
            "'$BIN/boxctl' --home '$HOME' monitor status"
    )

    fun start(): RootResult = root(
        """
        test -x '$BIN/boxctl' || { echo 'boxctl 未安装，请重新打开应用部署运行文件'; exit 1; }
        test -x '$BIN/honk-core' || { echo 'honk-core 未安装'; exit 1; }
        test -s '$HOME/config.dae' || { echo '缺少 config.dae'; exit 1; }
        if awk '!/^[[:space:]]*#/ { sub(/[[:space:]]+#.*/, ""); print }' '$HOME/config.dae' | grep -Eiq 'your-password|your-subscription-url|00000000-0000-0000-0000-000000000000|@(hk|tw|sg|jp|us|cdn)[.]example[.]com'; then
          echo '当前仍是示例配置，请先在配置页替换示例节点或订阅信息'
          exit 2
        fi
        '$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' boot
        """.trimIndent()
    )

    fun stop(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' down"
    )

    fun readConfig(): RootResult = root(
        "if [ -f '$HOME/config.dae' ]; then cat '$HOME/config.dae'; else echo '配置文件不存在'; exit 1; fi"
    )

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
            root(
                "if [ -f '$HOME/config.dae' ]; then cp '$HOME/config.dae' '$HOME/config.dae.bak'; fi; " +
                    "cp ${q(staged.absolutePath)} '$HOME/config.dae.new'; " +
                    "chmod 0600 '$HOME/config.dae.new'; mv -f '$HOME/config.dae.new' '$HOME/config.dae'; " +
                    "echo '配置已保存，旧配置备份为 config.dae.bak'"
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
}H/config.dae" boot >> "${'H/run/boot.log" 2>&1
        HONK_BOOT_EOF
        chmod 0755 '$BOOT_SERVICE.new'
        mv -f '$BOOT_SERVICE.new' '$BOOT_SERVICE'
        echo '已安装开机自动服务控制入口'
        """.trimIndent()
    )

    fun status(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' status && " +
            "'$BIN/boxctl' --home '$HOME' monitor status"
    )

    fun start(): RootResult = root(
        """
        test -x '$BIN/boxctl' || { echo 'boxctl 未安装，请重新打开应用部署运行文件'; exit 1; }
        test -x '$BIN/honk-core' || { echo 'honk-core 未安装'; exit 1; }
        test -s '$HOME/config.dae' || { echo '缺少 config.dae'; exit 1; }
        if awk '!/^[[:space:]]*#/ { sub(/[[:space:]]+#.*/, ""); print }' '$HOME/config.dae' | grep -Eiq 'your-password|your-subscription-url|00000000-0000-0000-0000-000000000000|@(hk|tw|sg|jp|us|cdn)[.]example[.]com'; then
          echo '当前仍是示例配置，请先在配置页替换示例节点或订阅信息'
          exit 2
        fi
        '$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' boot
        """.trimIndent()
    )

    fun stop(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' down"
    )

    fun readConfig(): RootResult = root(
        "if [ -f '$HOME/config.dae' ]; then cat '$HOME/config.dae'; else echo '配置文件不存在'; exit 1; fi"
    )

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
            root(
                "if [ -f '$HOME/config.dae' ]; then cp '$HOME/config.dae' '$HOME/config.dae.bak'; fi; " +
                    "cp ${q(staged.absolutePath)} '$HOME/config.dae.new'; " +
                    "chmod 0600 '$HOME/config.dae.new'; mv -f '$HOME/config.dae.new' '$HOME/config.dae'; " +
                    "echo '配置已保存，旧配置备份为 config.dae.bak'"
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
 }H" --core honk --bin-path "${'$' }H/bin/honk-core" --config "${'$' }H/config.dae" boot >> "${'$' }H/run/boot.log" 2>&1
        HONK_BOOT_EOF
        chmod 0755 '$BOOT_SERVICE.new'
        mv -f '$BOOT_SERVICE.new' '$BOOT_SERVICE'
        echo '已安装开机自动服务控制入口'
        """.trimIndent()
    )

    fun status(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' status && " +
            "'$BIN/boxctl' --home '$HOME' monitor status"
    )

    fun start(): RootResult = root(
        """
        test -x '$BIN/boxctl' || { echo 'boxctl 未安装，请重新打开应用部署运行文件'; exit 1; }
        test -x '$BIN/honk-core' || { echo 'honk-core 未安装'; exit 1; }
        test -s '$HOME/config.dae' || { echo '缺少 config.dae'; exit 1; }
        if awk '!/^[[:space:]]*#/ { sub(/[[:space:]]+#.*/, ""); print }' '$HOME/config.dae' | grep -Eiq 'your-password|your-subscription-url|00000000-0000-0000-0000-000000000000|@(hk|tw|sg|jp|us|cdn)[.]example[.]com'; then
          echo '当前仍是示例配置，请先在配置页替换示例节点或订阅信息'
          exit 2
        fi
        '$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' boot
        """.trimIndent()
    )

    fun stop(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' down"
    )

    fun readConfig(): RootResult = root(
        "if [ -f '$HOME/config.dae' ]; then cat '$HOME/config.dae'; else echo '配置文件不存在'; exit 1; fi"
    )

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
            root(
                "if [ -f '$HOME/config.dae' ]; then cp '$HOME/config.dae' '$HOME/config.dae.bak'; fi; " +
                    "cp ${q(staged.absolutePath)} '$HOME/config.dae.new'; " +
                    "chmod 0600 '$HOME/config.dae.new'; mv -f '$HOME/config.dae.new' '$HOME/config.dae'; " +
                    "echo '配置已保存，旧配置备份为 config.dae.bak'"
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
 }H/bin/boxctl"
        [ -x "${'$' }B" ] || exit 0
        while [ "${'$' }(getprop sys.boot_completed)" != "1" ]; do sleep 2; done
        sleep 2
        mkdir -p "${'$' }H/run"
        "${'$' }B" --home "$H" --core honk --bin-path "${'$' }H/bin/honk-core" --config "${'$' }H/config.dae" boot >> "${'$' }H/run/boot.log" 2>&1
        HONK_BOOT_EOF
        chmod 0755 '$BOOT_SERVICE.new'
        mv -f '$BOOT_SERVICE.new' '$BOOT_SERVICE'
        echo '已安装开机自动服务控制入口'
        """.trimIndent()
    )

    fun status(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' status && " +
            "'$BIN/boxctl' --home '$HOME' monitor status"
    )

    fun start(): RootResult = root(
        """
        test -x '$BIN/boxctl' || { echo 'boxctl 未安装，请重新打开应用部署运行文件'; exit 1; }
        test -x '$BIN/honk-core' || { echo 'honk-core 未安装'; exit 1; }
        test -s '$HOME/config.dae' || { echo '缺少 config.dae'; exit 1; }
        if awk '!/^[[:space:]]*#/ { sub(/[[:space:]]+#.*/, ""); print }' '$HOME/config.dae' | grep -Eiq 'your-password|your-subscription-url|00000000-0000-0000-0000-000000000000|@(hk|tw|sg|jp|us|cdn)[.]example[.]com'; then
          echo '当前仍是示例配置，请先在配置页替换示例节点或订阅信息'
          exit 2
        fi
        '$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' boot
        """.trimIndent()
    )

    fun stop(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' down"
    )

    fun readConfig(): RootResult = root(
        "if [ -f '$HOME/config.dae' ]; then cat '$HOME/config.dae'; else echo '配置文件不存在'; exit 1; fi"
    )

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
            root(
                "if [ -f '$HOME/config.dae' ]; then cp '$HOME/config.dae' '$HOME/config.dae.bak'; fi; " +
                    "cp ${q(staged.absolutePath)} '$HOME/config.dae.new'; " +
                    "chmod 0600 '$HOME/config.dae.new'; mv -f '$HOME/config.dae.new' '$HOME/config.dae'; " +
                    "echo '配置已保存，旧配置备份为 config.dae.bak'"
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
}H/run/boot.log" 2>&1
        HONK_BOOT_EOF
        chmod 0755 '$BOOT_SERVICE.new'
        mv -f '$BOOT_SERVICE.new' '$BOOT_SERVICE'
        echo '已安装开机自动服务控制入口'
        """.trimIndent()
    )

    fun status(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' status && " +
            "'$BIN/boxctl' --home '$HOME' monitor status"
    )

    fun start(): RootResult = root(
        """
        test -x '$BIN/boxctl' || { echo 'boxctl 未安装，请重新打开应用部署运行文件'; exit 1; }
        test -x '$BIN/honk-core' || { echo 'honk-core 未安装'; exit 1; }
        test -s '$HOME/config.dae' || { echo '缺少 config.dae'; exit 1; }
        if awk '!/^[[:space:]]*#/ { sub(/[[:space:]]+#.*/, ""); print }' '$HOME/config.dae' | grep -Eiq 'your-password|your-subscription-url|00000000-0000-0000-0000-000000000000|@(hk|tw|sg|jp|us|cdn)[.]example[.]com'; then
          echo '当前仍是示例配置，请先在配置页替换示例节点或订阅信息'
          exit 2
        fi
        '$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' boot
        """.trimIndent()
    )

    fun stop(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' down"
    )

    fun readConfig(): RootResult = root(
        "if [ -f '$HOME/config.dae' ]; then cat '$HOME/config.dae'; else echo '配置文件不存在'; exit 1; fi"
    )

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
            root(
                "if [ -f '$HOME/config.dae' ]; then cp '$HOME/config.dae' '$HOME/config.dae.bak'; fi; " +
                    "cp ${q(staged.absolutePath)} '$HOME/config.dae.new'; " +
                    "chmod 0600 '$HOME/config.dae.new'; mv -f '$HOME/config.dae.new' '$HOME/config.dae'; " +
                    "echo '配置已保存，旧配置备份为 config.dae.bak'"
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
 }H" --core honk --bin-path "${'H/bin/honk-core" --config "${'$' }H/config.dae" boot >> "${'$' }H/run/boot.log" 2>&1
        HONK_BOOT_EOF
        chmod 0755 '$BOOT_SERVICE.new'
        mv -f '$BOOT_SERVICE.new' '$BOOT_SERVICE'
        echo '已安装开机自动服务控制入口'
        """.trimIndent()
    )

    fun status(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' status && " +
            "'$BIN/boxctl' --home '$HOME' monitor status"
    )

    fun start(): RootResult = root(
        """
        test -x '$BIN/boxctl' || { echo 'boxctl 未安装，请重新打开应用部署运行文件'; exit 1; }
        test -x '$BIN/honk-core' || { echo 'honk-core 未安装'; exit 1; }
        test -s '$HOME/config.dae' || { echo '缺少 config.dae'; exit 1; }
        if awk '!/^[[:space:]]*#/ { sub(/[[:space:]]+#.*/, ""); print }' '$HOME/config.dae' | grep -Eiq 'your-password|your-subscription-url|00000000-0000-0000-0000-000000000000|@(hk|tw|sg|jp|us|cdn)[.]example[.]com'; then
          echo '当前仍是示例配置，请先在配置页替换示例节点或订阅信息'
          exit 2
        fi
        '$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' boot
        """.trimIndent()
    )

    fun stop(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' down"
    )

    fun readConfig(): RootResult = root(
        "if [ -f '$HOME/config.dae' ]; then cat '$HOME/config.dae'; else echo '配置文件不存在'; exit 1; fi"
    )

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
            root(
                "if [ -f '$HOME/config.dae' ]; then cp '$HOME/config.dae' '$HOME/config.dae.bak'; fi; " +
                    "cp ${q(staged.absolutePath)} '$HOME/config.dae.new'; " +
                    "chmod 0600 '$HOME/config.dae.new'; mv -f '$HOME/config.dae.new' '$HOME/config.dae'; " +
                    "echo '配置已保存，旧配置备份为 config.dae.bak'"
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
 }H/bin/boxctl"
        [ -x "${'$' }B" ] || exit 0
        while [ "${'$' }(getprop sys.boot_completed)" != "1" ]; do sleep 2; done
        sleep 2
        mkdir -p "${'$' }H/run"
        "${'$' }B" --home "$H" --core honk --bin-path "${'$' }H/bin/honk-core" --config "${'$' }H/config.dae" boot >> "${'$' }H/run/boot.log" 2>&1
        HONK_BOOT_EOF
        chmod 0755 '$BOOT_SERVICE.new'
        mv -f '$BOOT_SERVICE.new' '$BOOT_SERVICE'
        echo '已安装开机自动服务控制入口'
        """.trimIndent()
    )

    fun status(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' status && " +
            "'$BIN/boxctl' --home '$HOME' monitor status"
    )

    fun start(): RootResult = root(
        """
        test -x '$BIN/boxctl' || { echo 'boxctl 未安装，请重新打开应用部署运行文件'; exit 1; }
        test -x '$BIN/honk-core' || { echo 'honk-core 未安装'; exit 1; }
        test -s '$HOME/config.dae' || { echo '缺少 config.dae'; exit 1; }
        if awk '!/^[[:space:]]*#/ { sub(/[[:space:]]+#.*/, ""); print }' '$HOME/config.dae' | grep -Eiq 'your-password|your-subscription-url|00000000-0000-0000-0000-000000000000|@(hk|tw|sg|jp|us|cdn)[.]example[.]com'; then
          echo '当前仍是示例配置，请先在配置页替换示例节点或订阅信息'
          exit 2
        fi
        '$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' boot
        """.trimIndent()
    )

    fun stop(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' down"
    )

    fun readConfig(): RootResult = root(
        "if [ -f '$HOME/config.dae' ]; then cat '$HOME/config.dae'; else echo '配置文件不存在'; exit 1; fi"
    )

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
            root(
                "if [ -f '$HOME/config.dae' ]; then cp '$HOME/config.dae' '$HOME/config.dae.bak'; fi; " +
                    "cp ${q(staged.absolutePath)} '$HOME/config.dae.new'; " +
                    "chmod 0600 '$HOME/config.dae.new'; mv -f '$HOME/config.dae.new' '$HOME/config.dae'; " +
                    "echo '配置已保存，旧配置备份为 config.dae.bak'"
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
}H/bin/honk-core" --config "${'H/config.dae" boot >> "${'$' }H/run/boot.log" 2>&1
        HONK_BOOT_EOF
        chmod 0755 '$BOOT_SERVICE.new'
        mv -f '$BOOT_SERVICE.new' '$BOOT_SERVICE'
        echo '已安装开机自动服务控制入口'
        """.trimIndent()
    )

    fun status(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' status && " +
            "'$BIN/boxctl' --home '$HOME' monitor status"
    )

    fun start(): RootResult = root(
        """
        test -x '$BIN/boxctl' || { echo 'boxctl 未安装，请重新打开应用部署运行文件'; exit 1; }
        test -x '$BIN/honk-core' || { echo 'honk-core 未安装'; exit 1; }
        test -s '$HOME/config.dae' || { echo '缺少 config.dae'; exit 1; }
        if awk '!/^[[:space:]]*#/ { sub(/[[:space:]]+#.*/, ""); print }' '$HOME/config.dae' | grep -Eiq 'your-password|your-subscription-url|00000000-0000-0000-0000-000000000000|@(hk|tw|sg|jp|us|cdn)[.]example[.]com'; then
          echo '当前仍是示例配置，请先在配置页替换示例节点或订阅信息'
          exit 2
        fi
        '$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' boot
        """.trimIndent()
    )

    fun stop(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' down"
    )

    fun readConfig(): RootResult = root(
        "if [ -f '$HOME/config.dae' ]; then cat '$HOME/config.dae'; else echo '配置文件不存在'; exit 1; fi"
    )

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
            root(
                "if [ -f '$HOME/config.dae' ]; then cp '$HOME/config.dae' '$HOME/config.dae.bak'; fi; " +
                    "cp ${q(staged.absolutePath)} '$HOME/config.dae.new'; " +
                    "chmod 0600 '$HOME/config.dae.new'; mv -f '$HOME/config.dae.new' '$HOME/config.dae'; " +
                    "echo '配置已保存，旧配置备份为 config.dae.bak'"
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
 }H/bin/boxctl"
        [ -x "${'$' }B" ] || exit 0
        while [ "${'$' }(getprop sys.boot_completed)" != "1" ]; do sleep 2; done
        sleep 2
        mkdir -p "${'$' }H/run"
        "${'$' }B" --home "$H" --core honk --bin-path "${'$' }H/bin/honk-core" --config "${'$' }H/config.dae" boot >> "${'$' }H/run/boot.log" 2>&1
        HONK_BOOT_EOF
        chmod 0755 '$BOOT_SERVICE.new'
        mv -f '$BOOT_SERVICE.new' '$BOOT_SERVICE'
        echo '已安装开机自动服务控制入口'
        """.trimIndent()
    )

    fun status(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' status && " +
            "'$BIN/boxctl' --home '$HOME' monitor status"
    )

    fun start(): RootResult = root(
        """
        test -x '$BIN/boxctl' || { echo 'boxctl 未安装，请重新打开应用部署运行文件'; exit 1; }
        test -x '$BIN/honk-core' || { echo 'honk-core 未安装'; exit 1; }
        test -s '$HOME/config.dae' || { echo '缺少 config.dae'; exit 1; }
        if awk '!/^[[:space:]]*#/ { sub(/[[:space:]]+#.*/, ""); print }' '$HOME/config.dae' | grep -Eiq 'your-password|your-subscription-url|00000000-0000-0000-0000-000000000000|@(hk|tw|sg|jp|us|cdn)[.]example[.]com'; then
          echo '当前仍是示例配置，请先在配置页替换示例节点或订阅信息'
          exit 2
        fi
        '$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' boot
        """.trimIndent()
    )

    fun stop(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' down"
    )

    fun readConfig(): RootResult = root(
        "if [ -f '$HOME/config.dae' ]; then cat '$HOME/config.dae'; else echo '配置文件不存在'; exit 1; fi"
    )

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
            root(
                "if [ -f '$HOME/config.dae' ]; then cp '$HOME/config.dae' '$HOME/config.dae.bak'; fi; " +
                    "cp ${q(staged.absolutePath)} '$HOME/config.dae.new'; " +
                    "chmod 0600 '$HOME/config.dae.new'; mv -f '$HOME/config.dae.new' '$HOME/config.dae'; " +
                    "echo '配置已保存，旧配置备份为 config.dae.bak'"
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
}H/config.dae" boot >> "${'H/run/boot.log" 2>&1
        HONK_BOOT_EOF
        chmod 0755 '$BOOT_SERVICE.new'
        mv -f '$BOOT_SERVICE.new' '$BOOT_SERVICE'
        echo '已安装开机自动服务控制入口'
        """.trimIndent()
    )

    fun status(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' status && " +
            "'$BIN/boxctl' --home '$HOME' monitor status"
    )

    fun start(): RootResult = root(
        """
        test -x '$BIN/boxctl' || { echo 'boxctl 未安装，请重新打开应用部署运行文件'; exit 1; }
        test -x '$BIN/honk-core' || { echo 'honk-core 未安装'; exit 1; }
        test -s '$HOME/config.dae' || { echo '缺少 config.dae'; exit 1; }
        if awk '!/^[[:space:]]*#/ { sub(/[[:space:]]+#.*/, ""); print }' '$HOME/config.dae' | grep -Eiq 'your-password|your-subscription-url|00000000-0000-0000-0000-000000000000|@(hk|tw|sg|jp|us|cdn)[.]example[.]com'; then
          echo '当前仍是示例配置，请先在配置页替换示例节点或订阅信息'
          exit 2
        fi
        '$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' boot
        """.trimIndent()
    )

    fun stop(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' down"
    )

    fun readConfig(): RootResult = root(
        "if [ -f '$HOME/config.dae' ]; then cat '$HOME/config.dae'; else echo '配置文件不存在'; exit 1; fi"
    )

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
            root(
                "if [ -f '$HOME/config.dae' ]; then cp '$HOME/config.dae' '$HOME/config.dae.bak'; fi; " +
                    "cp ${q(staged.absolutePath)} '$HOME/config.dae.new'; " +
                    "chmod 0600 '$HOME/config.dae.new'; mv -f '$HOME/config.dae.new' '$HOME/config.dae'; " +
                    "echo '配置已保存，旧配置备份为 config.dae.bak'"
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
 }H/bin/boxctl"
        [ -x "${'$' }B" ] || exit 0
        while [ "${'$' }(getprop sys.boot_completed)" != "1" ]; do sleep 2; done
        sleep 2
        mkdir -p "${'$' }H/run"
        "${'$' }B" --home "$H" --core honk --bin-path "${'$' }H/bin/honk-core" --config "${'$' }H/config.dae" boot >> "${'$' }H/run/boot.log" 2>&1
        HONK_BOOT_EOF
        chmod 0755 '$BOOT_SERVICE.new'
        mv -f '$BOOT_SERVICE.new' '$BOOT_SERVICE'
        echo '已安装开机自动服务控制入口'
        """.trimIndent()
    )

    fun status(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' status && " +
            "'$BIN/boxctl' --home '$HOME' monitor status"
    )

    fun start(): RootResult = root(
        """
        test -x '$BIN/boxctl' || { echo 'boxctl 未安装，请重新打开应用部署运行文件'; exit 1; }
        test -x '$BIN/honk-core' || { echo 'honk-core 未安装'; exit 1; }
        test -s '$HOME/config.dae' || { echo '缺少 config.dae'; exit 1; }
        if awk '!/^[[:space:]]*#/ { sub(/[[:space:]]+#.*/, ""); print }' '$HOME/config.dae' | grep -Eiq 'your-password|your-subscription-url|00000000-0000-0000-0000-000000000000|@(hk|tw|sg|jp|us|cdn)[.]example[.]com'; then
          echo '当前仍是示例配置，请先在配置页替换示例节点或订阅信息'
          exit 2
        fi
        '$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' boot
        """.trimIndent()
    )

    fun stop(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' down"
    )

    fun readConfig(): RootResult = root(
        "if [ -f '$HOME/config.dae' ]; then cat '$HOME/config.dae'; else echo '配置文件不存在'; exit 1; fi"
    )

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
            root(
                "if [ -f '$HOME/config.dae' ]; then cp '$HOME/config.dae' '$HOME/config.dae.bak'; fi; " +
                    "cp ${q(staged.absolutePath)} '$HOME/config.dae.new'; " +
                    "chmod 0600 '$HOME/config.dae.new'; mv -f '$HOME/config.dae.new' '$HOME/config.dae'; " +
                    "echo '配置已保存，旧配置备份为 config.dae.bak'"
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
}H/run/boot.log" 2>&1
        HONK_BOOT_EOF
        chmod 0755 '$BOOT_SERVICE.new'
        mv -f '$BOOT_SERVICE.new' '$BOOT_SERVICE'
        echo '已安装开机自动服务控制入口'
        """.trimIndent()
    )

    fun status(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' status && " +
            "'$BIN/boxctl' --home '$HOME' monitor status"
    )

    fun start(): RootResult = root(
        """
        test -x '$BIN/boxctl' || { echo 'boxctl 未安装，请重新打开应用部署运行文件'; exit 1; }
        test -x '$BIN/honk-core' || { echo 'honk-core 未安装'; exit 1; }
        test -s '$HOME/config.dae' || { echo '缺少 config.dae'; exit 1; }
        if awk '!/^[[:space:]]*#/ { sub(/[[:space:]]+#.*/, ""); print }' '$HOME/config.dae' | grep -Eiq 'your-password|your-subscription-url|00000000-0000-0000-0000-000000000000|@(hk|tw|sg|jp|us|cdn)[.]example[.]com'; then
          echo '当前仍是示例配置，请先在配置页替换示例节点或订阅信息'
          exit 2
        fi
        '$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' boot
        """.trimIndent()
    )

    fun stop(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' down"
    )

    fun readConfig(): RootResult = root(
        "if [ -f '$HOME/config.dae' ]; then cat '$HOME/config.dae'; else echo '配置文件不存在'; exit 1; fi"
    )

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
            root(
                "if [ -f '$HOME/config.dae' ]; then cp '$HOME/config.dae' '$HOME/config.dae.bak'; fi; " +
                    "cp ${q(staged.absolutePath)} '$HOME/config.dae.new'; " +
                    "chmod 0600 '$HOME/config.dae.new'; mv -f '$HOME/config.dae.new' '$HOME/config.dae'; " +
                    "echo '配置已保存，旧配置备份为 config.dae.bak'"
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
 }H/bin/boxctl"
        [ -x "${'B" ] || exit 0
        while [ "${'$' }(getprop sys.boot_completed)" != "1" ]; do sleep 2; done
        sleep 2
        mkdir -p "${'$' }H/run"
        "${'$' }B" --home "$H" --core honk --bin-path "${'$' }H/bin/honk-core" --config "${'$' }H/config.dae" boot >> "${'$' }H/run/boot.log" 2>&1
        HONK_BOOT_EOF
        chmod 0755 '$BOOT_SERVICE.new'
        mv -f '$BOOT_SERVICE.new' '$BOOT_SERVICE'
        echo '已安装开机自动服务控制入口'
        """.trimIndent()
    )

    fun status(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' status && " +
            "'$BIN/boxctl' --home '$HOME' monitor status"
    )

    fun start(): RootResult = root(
        """
        test -x '$BIN/boxctl' || { echo 'boxctl 未安装，请重新打开应用部署运行文件'; exit 1; }
        test -x '$BIN/honk-core' || { echo 'honk-core 未安装'; exit 1; }
        test -s '$HOME/config.dae' || { echo '缺少 config.dae'; exit 1; }
        if awk '!/^[[:space:]]*#/ { sub(/[[:space:]]+#.*/, ""); print }' '$HOME/config.dae' | grep -Eiq 'your-password|your-subscription-url|00000000-0000-0000-0000-000000000000|@(hk|tw|sg|jp|us|cdn)[.]example[.]com'; then
          echo '当前仍是示例配置，请先在配置页替换示例节点或订阅信息'
          exit 2
        fi
        '$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' boot
        """.trimIndent()
    )

    fun stop(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' down"
    )

    fun readConfig(): RootResult = root(
        "if [ -f '$HOME/config.dae' ]; then cat '$HOME/config.dae'; else echo '配置文件不存在'; exit 1; fi"
    )

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
            root(
                "if [ -f '$HOME/config.dae' ]; then cp '$HOME/config.dae' '$HOME/config.dae.bak'; fi; " +
                    "cp ${q(staged.absolutePath)} '$HOME/config.dae.new'; " +
                    "chmod 0600 '$HOME/config.dae.new'; mv -f '$HOME/config.dae.new' '$HOME/config.dae'; " +
                    "echo '配置已保存，旧配置备份为 config.dae.bak'"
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
}B" ] || exit 0
        while [ "${'(getprop sys.boot_completed)" != "1" ]; do sleep 2; done
        sleep 2
        mkdir -p "${'$' }H/run"
        "${'$' }B" --home "$H" --core honk --bin-path "${'$' }H/bin/honk-core" --config "${'$' }H/config.dae" boot >> "${'$' }H/run/boot.log" 2>&1
        HONK_BOOT_EOF
        chmod 0755 '$BOOT_SERVICE.new'
        mv -f '$BOOT_SERVICE.new' '$BOOT_SERVICE'
        echo '已安装开机自动服务控制入口'
        """.trimIndent()
    )

    fun status(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' status && " +
            "'$BIN/boxctl' --home '$HOME' monitor status"
    )

    fun start(): RootResult = root(
        """
        test -x '$BIN/boxctl' || { echo 'boxctl 未安装，请重新打开应用部署运行文件'; exit 1; }
        test -x '$BIN/honk-core' || { echo 'honk-core 未安装'; exit 1; }
        test -s '$HOME/config.dae' || { echo '缺少 config.dae'; exit 1; }
        if awk '!/^[[:space:]]*#/ { sub(/[[:space:]]+#.*/, ""); print }' '$HOME/config.dae' | grep -Eiq 'your-password|your-subscription-url|00000000-0000-0000-0000-000000000000|@(hk|tw|sg|jp|us|cdn)[.]example[.]com'; then
          echo '当前仍是示例配置，请先在配置页替换示例节点或订阅信息'
          exit 2
        fi
        '$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' boot
        """.trimIndent()
    )

    fun stop(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' down"
    )

    fun readConfig(): RootResult = root(
        "if [ -f '$HOME/config.dae' ]; then cat '$HOME/config.dae'; else echo '配置文件不存在'; exit 1; fi"
    )

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
            root(
                "if [ -f '$HOME/config.dae' ]; then cp '$HOME/config.dae' '$HOME/config.dae.bak'; fi; " +
                    "cp ${q(staged.absolutePath)} '$HOME/config.dae.new'; " +
                    "chmod 0600 '$HOME/config.dae.new'; mv -f '$HOME/config.dae.new' '$HOME/config.dae'; " +
                    "echo '配置已保存，旧配置备份为 config.dae.bak'"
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
}(getprop sys.boot_completed)" != "1" ]; do sleep 2; done
        sleep 2
        mkdir -p "${'H/run"
        "${'$' }B" --home "$H" --core honk --bin-path "${'$' }H/bin/honk-core" --config "${'$' }H/config.dae" boot >> "${'$' }H/run/boot.log" 2>&1
        HONK_BOOT_EOF
        chmod 0755 '$BOOT_SERVICE.new'
        mv -f '$BOOT_SERVICE.new' '$BOOT_SERVICE'
        echo '已安装开机自动服务控制入口'
        """.trimIndent()
    )

    fun status(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' status && " +
            "'$BIN/boxctl' --home '$HOME' monitor status"
    )

    fun start(): RootResult = root(
        """
        test -x '$BIN/boxctl' || { echo 'boxctl 未安装，请重新打开应用部署运行文件'; exit 1; }
        test -x '$BIN/honk-core' || { echo 'honk-core 未安装'; exit 1; }
        test -s '$HOME/config.dae' || { echo '缺少 config.dae'; exit 1; }
        if awk '!/^[[:space:]]*#/ { sub(/[[:space:]]+#.*/, ""); print }' '$HOME/config.dae' | grep -Eiq 'your-password|your-subscription-url|00000000-0000-0000-0000-000000000000|@(hk|tw|sg|jp|us|cdn)[.]example[.]com'; then
          echo '当前仍是示例配置，请先在配置页替换示例节点或订阅信息'
          exit 2
        fi
        '$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' boot
        """.trimIndent()
    )

    fun stop(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' down"
    )

    fun readConfig(): RootResult = root(
        "if [ -f '$HOME/config.dae' ]; then cat '$HOME/config.dae'; else echo '配置文件不存在'; exit 1; fi"
    )

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
            root(
                "if [ -f '$HOME/config.dae' ]; then cp '$HOME/config.dae' '$HOME/config.dae.bak'; fi; " +
                    "cp ${q(staged.absolutePath)} '$HOME/config.dae.new'; " +
                    "chmod 0600 '$HOME/config.dae.new'; mv -f '$HOME/config.dae.new' '$HOME/config.dae'; " +
                    "echo '配置已保存，旧配置备份为 config.dae.bak'"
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
}H/run"
        "${'B" --home "$H" --core honk --bin-path "${'$' }H/bin/honk-core" --config "${'$' }H/config.dae" boot >> "${'$' }H/run/boot.log" 2>&1
        HONK_BOOT_EOF
        chmod 0755 '$BOOT_SERVICE.new'
        mv -f '$BOOT_SERVICE.new' '$BOOT_SERVICE'
        echo '已安装开机自动服务控制入口'
        """.trimIndent()
    )

    fun status(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' status && " +
            "'$BIN/boxctl' --home '$HOME' monitor status"
    )

    fun start(): RootResult = root(
        """
        test -x '$BIN/boxctl' || { echo 'boxctl 未安装，请重新打开应用部署运行文件'; exit 1; }
        test -x '$BIN/honk-core' || { echo 'honk-core 未安装'; exit 1; }
        test -s '$HOME/config.dae' || { echo '缺少 config.dae'; exit 1; }
        if awk '!/^[[:space:]]*#/ { sub(/[[:space:]]+#.*/, ""); print }' '$HOME/config.dae' | grep -Eiq 'your-password|your-subscription-url|00000000-0000-0000-0000-000000000000|@(hk|tw|sg|jp|us|cdn)[.]example[.]com'; then
          echo '当前仍是示例配置，请先在配置页替换示例节点或订阅信息'
          exit 2
        fi
        '$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' boot
        """.trimIndent()
    )

    fun stop(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' down"
    )

    fun readConfig(): RootResult = root(
        "if [ -f '$HOME/config.dae' ]; then cat '$HOME/config.dae'; else echo '配置文件不存在'; exit 1; fi"
    )

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
            root(
                "if [ -f '$HOME/config.dae' ]; then cp '$HOME/config.dae' '$HOME/config.dae.bak'; fi; " +
                    "cp ${q(staged.absolutePath)} '$HOME/config.dae.new'; " +
                    "chmod 0600 '$HOME/config.dae.new'; mv -f '$HOME/config.dae.new' '$HOME/config.dae'; " +
                    "echo '配置已保存，旧配置备份为 config.dae.bak'"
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
}B" --home "$H" --core honk --bin-path "${'H/bin/honk-core" --config "${'$' }H/config.dae" boot >> "${'$' }H/run/boot.log" 2>&1
        HONK_BOOT_EOF
        chmod 0755 '$BOOT_SERVICE.new'
        mv -f '$BOOT_SERVICE.new' '$BOOT_SERVICE'
        echo '已安装开机自动服务控制入口'
        """.trimIndent()
    )

    fun status(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' status && " +
            "'$BIN/boxctl' --home '$HOME' monitor status"
    )

    fun start(): RootResult = root(
        """
        test -x '$BIN/boxctl' || { echo 'boxctl 未安装，请重新打开应用部署运行文件'; exit 1; }
        test -x '$BIN/honk-core' || { echo 'honk-core 未安装'; exit 1; }
        test -s '$HOME/config.dae' || { echo '缺少 config.dae'; exit 1; }
        if awk '!/^[[:space:]]*#/ { sub(/[[:space:]]+#.*/, ""); print }' '$HOME/config.dae' | grep -Eiq 'your-password|your-subscription-url|00000000-0000-0000-0000-000000000000|@(hk|tw|sg|jp|us|cdn)[.]example[.]com'; then
          echo '当前仍是示例配置，请先在配置页替换示例节点或订阅信息'
          exit 2
        fi
        '$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' boot
        """.trimIndent()
    )

    fun stop(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' down"
    )

    fun readConfig(): RootResult = root(
        "if [ -f '$HOME/config.dae' ]; then cat '$HOME/config.dae'; else echo '配置文件不存在'; exit 1; fi"
    )

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
            root(
                "if [ -f '$HOME/config.dae' ]; then cp '$HOME/config.dae' '$HOME/config.dae.bak'; fi; " +
                    "cp ${q(staged.absolutePath)} '$HOME/config.dae.new'; " +
                    "chmod 0600 '$HOME/config.dae.new'; mv -f '$HOME/config.dae.new' '$HOME/config.dae'; " +
                    "echo '配置已保存，旧配置备份为 config.dae.bak'"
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
}H/bin/honk-core" --config "${'H/config.dae" boot >> "${'$' }H/run/boot.log" 2>&1
        HONK_BOOT_EOF
        chmod 0755 '$BOOT_SERVICE.new'
        mv -f '$BOOT_SERVICE.new' '$BOOT_SERVICE'
        echo '已安装开机自动服务控制入口'
        """.trimIndent()
    )

    fun status(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' status && " +
            "'$BIN/boxctl' --home '$HOME' monitor status"
    )

    fun start(): RootResult = root(
        """
        test -x '$BIN/boxctl' || { echo 'boxctl 未安装，请重新打开应用部署运行文件'; exit 1; }
        test -x '$BIN/honk-core' || { echo 'honk-core 未安装'; exit 1; }
        test -s '$HOME/config.dae' || { echo '缺少 config.dae'; exit 1; }
        if awk '!/^[[:space:]]*#/ { sub(/[[:space:]]+#.*/, ""); print }' '$HOME/config.dae' | grep -Eiq 'your-password|your-subscription-url|00000000-0000-0000-0000-000000000000|@(hk|tw|sg|jp|us|cdn)[.]example[.]com'; then
          echo '当前仍是示例配置，请先在配置页替换示例节点或订阅信息'
          exit 2
        fi
        '$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' boot
        """.trimIndent()
    )

    fun stop(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' down"
    )

    fun readConfig(): RootResult = root(
        "if [ -f '$HOME/config.dae' ]; then cat '$HOME/config.dae'; else echo '配置文件不存在'; exit 1; fi"
    )

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
            root(
                "if [ -f '$HOME/config.dae' ]; then cp '$HOME/config.dae' '$HOME/config.dae.bak'; fi; " +
                    "cp ${q(staged.absolutePath)} '$HOME/config.dae.new'; " +
                    "chmod 0600 '$HOME/config.dae.new'; mv -f '$HOME/config.dae.new' '$HOME/config.dae'; " +
                    "echo '配置已保存，旧配置备份为 config.dae.bak'"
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
}H/config.dae" boot >> "${'H/run/boot.log" 2>&1
        HONK_BOOT_EOF
        chmod 0755 '$BOOT_SERVICE.new'
        mv -f '$BOOT_SERVICE.new' '$BOOT_SERVICE'
        echo '已安装开机自动服务控制入口'
        """.trimIndent()
    )

    fun status(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' status && " +
            "'$BIN/boxctl' --home '$HOME' monitor status"
    )

    fun start(): RootResult = root(
        """
        test -x '$BIN/boxctl' || { echo 'boxctl 未安装，请重新打开应用部署运行文件'; exit 1; }
        test -x '$BIN/honk-core' || { echo 'honk-core 未安装'; exit 1; }
        test -s '$HOME/config.dae' || { echo '缺少 config.dae'; exit 1; }
        if awk '!/^[[:space:]]*#/ { sub(/[[:space:]]+#.*/, ""); print }' '$HOME/config.dae' | grep -Eiq 'your-password|your-subscription-url|00000000-0000-0000-0000-000000000000|@(hk|tw|sg|jp|us|cdn)[.]example[.]com'; then
          echo '当前仍是示例配置，请先在配置页替换示例节点或订阅信息'
          exit 2
        fi
        '$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' boot
        """.trimIndent()
    )

    fun stop(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' down"
    )

    fun readConfig(): RootResult = root(
        "if [ -f '$HOME/config.dae' ]; then cat '$HOME/config.dae'; else echo '配置文件不存在'; exit 1; fi"
    )

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
            root(
                "if [ -f '$HOME/config.dae' ]; then cp '$HOME/config.dae' '$HOME/config.dae.bak'; fi; " +
                    "cp ${q(staged.absolutePath)} '$HOME/config.dae.new'; " +
                    "chmod 0600 '$HOME/config.dae.new'; mv -f '$HOME/config.dae.new' '$HOME/config.dae'; " +
                    "echo '配置已保存，旧配置备份为 config.dae.bak'"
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
}H/run/boot.log" 2>&1
        HONK_BOOT_EOF
        chmod 0755 '$BOOT_SERVICE.new'
        mv -f '$BOOT_SERVICE.new' '$BOOT_SERVICE'
        echo '已安装开机自动服务控制入口'
        """.trimIndent()
    )

    fun status(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' status && " +
            "'$BIN/boxctl' --home '$HOME' monitor status"
    )

    fun start(): RootResult = root(
        """
        test -x '$BIN/boxctl' || { echo 'boxctl 未安装，请重新打开应用部署运行文件'; exit 1; }
        test -x '$BIN/honk-core' || { echo 'honk-core 未安装'; exit 1; }
        test -s '$HOME/config.dae' || { echo '缺少 config.dae'; exit 1; }
        if awk '!/^[[:space:]]*#/ { sub(/[[:space:]]+#.*/, ""); print }' '$HOME/config.dae' | grep -Eiq 'your-password|your-subscription-url|00000000-0000-0000-0000-000000000000|@(hk|tw|sg|jp|us|cdn)[.]example[.]com'; then
          echo '当前仍是示例配置，请先在配置页替换示例节点或订阅信息'
          exit 2
        fi
        '$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' boot
        """.trimIndent()
    )

    fun stop(): RootResult = root(
        "'$BIN/boxctl' --home '$HOME' --core honk --bin-path '$BIN/honk-core' --config '$HOME/config.dae' down"
    )

    fun readConfig(): RootResult = root(
        "if [ -f '$HOME/config.dae' ]; then cat '$HOME/config.dae'; else echo '配置文件不存在'; exit 1; fi"
    )

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
            root(
                "if [ -f '$HOME/config.dae' ]; then cp '$HOME/config.dae' '$HOME/config.dae.bak'; fi; " +
                    "cp ${q(staged.absolutePath)} '$HOME/config.dae.new'; " +
                    "chmod 0600 '$HOME/config.dae.new'; mv -f '$HOME/config.dae.new' '$HOME/config.dae'; " +
                    "echo '配置已保存，旧配置备份为 config.dae.bak'"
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
