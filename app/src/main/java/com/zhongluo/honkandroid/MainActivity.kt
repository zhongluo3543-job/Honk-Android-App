package com.zhongluo.honkandroid

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme { HonkHome() } }
    }

    // All persistent runtime files live in this app's private filesDir, like AsteriskBOX.
    // Root is used only to launch/manage the core and perform privileged network operations.
    private val honkHome: File get() = File(filesDir, "honk").apply { mkdirs() }
    private val coreFile: File get() = File(File(honkHome, "bin"), "honk-core")
    private val daemonFile: File get() = File(File(honkHome, "bin"), "honk-androidd")
    private val configFile: File get() = File(File(honkHome, "config"), "config.dae")
    private val logFile: File get() = File(File(honkHome, "log"), "honk-core.log")

    private fun shellQuote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"

    private fun runRoot(command: String): String {
        val process = ProcessBuilder("su", "-c", command).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().use { it.readText() }
        return "exit=${process.waitFor()}\n$output"
    }

    private fun copyAsset(asset: String, target: File, executable: Boolean) {
        target.parentFile?.mkdirs()
        assets.open(asset).use { input -> target.outputStream().use(input::copyTo) }
        target.setReadable(true, false)
        target.setWritable(true, true)
        if (executable && !target.setExecutable(true, false)) {
            throw IllegalStateException("无法设置可执行权限：${target.name}")
        }
    }

    private fun ensureInstalled(): String {
        val root = runRoot("id")
        if (!root.contains("uid=0")) return "未取得 Root 权限\n$root"

        val binDir = File(honkHome, "bin").apply { mkdirs() }
        File(honkHome, "config").mkdirs()
        File(honkHome, "run").mkdirs()
        File(honkHome, "log").mkdirs()

        copyAsset("honk-core", File(binDir, "honk-core"), executable = true)
        copyAsset("honk-androidd", daemonFile, executable = true)

        if (!configFile.exists()) {
            assets.open("config.dae.example").use { input ->
                configFile.outputStream().use(input::copyTo)
            }
        }
        return "App 私有运行目录已准备完成。\n" +
            "核心：${coreFile.absolutePath}\n" +
            "配置：${configFile.absolutePath}\n" +
            "日志：${logFile.absolutePath}\n" +
            "Root：$root\n" +
            "核心版本：\n${runRoot("${shellQuote(coreFile.absolutePath)} --version")}"
    }

    private fun runDaemon(action: String): String {
        val command = "${shellQuote(daemonFile.absolutePath)} ${shellQuote(action)} ${shellQuote(honkHome.absolutePath)}"
        return runRoot(command)
    }

    private fun writeConfig(config: String): String {
        configFile.parentFile?.mkdirs()
        configFile.writeText(config, Charsets.UTF_8)
        return "配置已保存到 App 私有目录：\n${configFile.absolutePath}"
    }

    @Composable
    private fun HonkHome() {
        var status by remember { mutableStateOf("点击“准备核心”") }
        var output by remember { mutableStateOf("核心、配置和日志均保存在 App 私有目录；不会安装到 /data/adb。") }
        var config by remember { mutableStateOf("") }
        var busy by remember { mutableStateOf(false) }
        val scope = rememberCoroutineScope()

        fun action(label: String, block: () -> String) {
            if (busy) return
            busy = true
            status = label
            scope.launch {
                output = withContext(Dispatchers.IO) {
                    runCatching(block).getOrElse { "执行失败：${it.message}" }
                }
                busy = false
            }
        }

        Scaffold { pad ->
            Column(
                Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("Honk Android", style = MaterialTheme.typography.headlineMedium)
                Text("独立 Root 代理 App · App 私有存储 · 官方 Honk 核心")
                Text(status, style = MaterialTheme.typography.titleMedium)
                Button(enabled = !busy, onClick = {
                    action("正在准备 App 内核心…") { ensureInstalled() }
                }) { Text("准备核心") }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(enabled = !busy, onClick = {
                        action("正在启动…") { runDaemon("start") }
                    }) { Text("启动") }
                    OutlinedButton(enabled = !busy, onClick = {
                        action("正在停止…") { runDaemon("stop") }
                    }) { Text("停止") }
                    OutlinedButton(enabled = !busy, onClick = {
                        action("正在读取状态…") { runDaemon("status") }
                    }) { Text("状态") }
                }
                Text("DAE 配置", style = MaterialTheme.typography.titleMedium)
                OutlinedTextField(
                    value = config,
                    onValueChange = { config = it },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 180.dp),
                    label = { Text("粘贴完整 Honk/DAE 配置") },
                    placeholder = { Text("填写有效节点、DNS 和 routing 配置") }
                )
                Button(enabled = !busy && config.isNotBlank(), onClick = {
                    action("正在保存配置…") { writeConfig(config) }
                }) { Text("保存配置") }
                OutlinedButton(enabled = !busy, onClick = {
                    action("正在读取日志…") { runDaemon("logs") }
                }) { Text("读取日志") }
                Surface(tonalElevation = 2.dp, modifier = Modifier.fillMaxWidth()) {
                    Text(output, Modifier.padding(12.dp))
                }
                Text(
                    "不刷模块、不向 /data/adb 安装文件、不修改 Android Private DNS。Root 只用于启动核心和后续网络接管。",
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }
}
