package com.honk.color

import android.content.Context
import java.io.File

data class RootResult(val code: Int, val output: String) {
    val ok: Boolean get() = code == 0
}

object RootRuntime {
    private const val HOME = "/data/adb/honk-only"
    private const val BIN = HOME + "/bin"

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
            val template = context.assets.open("runtime/config.example.dae").bufferedReader().use { it.readText() }
                .replace(
                    "data_dir: '/data/user/0/com.boxproxy.honk/files/box/honk/data'",
                    "data_dir: '/data/adb/honk-only/data'"
                )
            config.writeText(template)
        } catch (error: Exception) {
            return RootResult(1, "APK 内置运行文件缺失：" + (error.message ?: "unknown"))
        }
        val script = "set -e; H=" + q(HOME) + "; mkdir -p \"\$H/bin\" \"\$H/run\" \"\$H/data\"; " +
            "cp " + q(core.absolutePath) + " \"\$H/bin/honk-core\"; chmod 0755 \"\$H/bin/honk-core\"; " +
            "cp " + q(boxctl.absolutePath) + " \"\$H/bin/boxctl\"; chmod 0755 \"\$H/bin/boxctl\"; " +
            "if [ ! -s \"\$H/config.dae\" ]; then cp " + q(config.absolutePath) + " \"\$H/config.dae\"; chmod 0600 \"\$H/config.dae\"; fi; " +
            "echo '运行文件已部署到 " + HOME + "'; " +
            "\"\$H/bin/boxctl\" --home \"\$H\" status 2>&1 || true"
        return root(script)
    }

    fun status(): RootResult = root(
        "H=" + q(HOME) + "; if [ ! -x \"\$H/bin/boxctl\" ]; then echo 'boxctl 未安装'; exit 1; fi; " +
            "\"\$H/bin/boxctl\" --home \"\$H\" status 2>&1"
    )

    fun start(): RootResult = root(
        "H=" + q(HOME) + "; test -x \"\$H/bin/boxctl\" || { echo 'boxctl 未安装'; exit 1; }; " +
            "test -s \"\$H/config.dae\" || { echo '缺少 config.dae'; exit 1; }; " +
            "if grep -Eq 'your-password|example\\.com|00000000-0000-0000-0000-000000000000' \"\$H/config.dae\"; then echo '当前仍是示例配置，请先替换占位节点或订阅信息'; exit 2; fi; " +
            "\"\$H/bin/boxctl\" --home \"\$H\" up ebpf 2>&1"
    )

    fun stop(): RootResult = root(
        "H=" + q(HOME) + "; test -x \"\$H/bin/boxctl\" || { echo 'boxctl 未安装'; exit 1; }; " +
            "\"\$H/bin/boxctl\" --home \"\$H\" down 2>&1"
    )

    fun readConfig(): RootResult = root(
        "H=" + q(HOME) + "; if [ -f \"\$H/config.dae\" ]; then cat \"\$H/config.dae\"; else echo '配置文件不存在'; exit 1; fi"
    )

    fun saveConfig(content: String): RootResult {
        val context = appContext ?: return RootResult(1, "应用运行环境尚未初始化")
        val staged = File(context.filesDir, "config.dae")
        return try {
            staged.writeText(content)
            root("H=" + q(HOME) + "; mkdir -p \"\$H\"; cp " + q(staged.absolutePath) + " \"\$H/config.dae\"; chmod 0600 \"\$H/config.dae\"; echo '配置已保存'")
        } catch (error: Exception) {
            RootResult(1, "保存配置失败：" + (error.message ?: "unknown"))
        }
    }

    fun readLogs(): RootResult = root(
        "H=" + q(HOME) + "; for f in \"\$H/run/honk.log\" \"\$H/run/service.log\"; do " +
            "if [ -f \"\$f\" ]; then echo '===== ' \"\$f\" ' ====='; tail -n 250 \"\$f\"; fi; done"
    )

    private fun copyAsset(context: Context, assetName: String, target: File) {
        context.assets.open(assetName).use { input ->
            target.outputStream().use { output -> input.copyTo(output) }
        }
    }

    private fun root(command: String): RootResult {
        return try {
            val process = ProcessBuilder("su", "-c", command).redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().use { it.readText() }
            val code = process.waitFor()
            RootResult(code, output.ifBlank { if (code == 0) "执行成功" else "Root 命令失败" })
        } catch (error: Exception) {
            RootResult(1, "无法执行 Root 命令：" + (error.message ?: "unknown"))
        }
    }

    private fun q(value: String): String = "'" + value.replace("'", "'\\''") + "'"
}
