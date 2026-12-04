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

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme { HonkHome() } }
    }

    private fun runRoot(command: String, input: ByteArray? = null): String {
        val process = ProcessBuilder("su", "-c", command).redirectErrorStream(true).start()
        if (input != null) process.outputStream.use { it.write(input) } else process.outputStream.close()
        val output = process.inputStream.bufferedReader().use { it.readText() }
        return "exit=${process.waitFor()}\n$output"
    }

    private fun installAsset(asset: String, destination: String, mode: String): String {
        val bytes = assets.open(asset).use { it.readBytes() }
        val command = "mkdir -p /data/adb/honk-android-app/bin /data/adb/honk-android-app/config /data/adb/honk-android-app/run /data/adb/honk-android-app/log && cat > '$destination' && chmod $mode '$destination'"
        return runRoot(command, bytes)
    }

    private fun ensureInstalled(): String {
        val root = runRoot("id")
        if (!root.contains("uid=0")) return "未取得 Root 权限\n$root"
        val core = installAsset("honk-core", "/data/adb/honk-android-app/bin/honk-core", "0755")
        if (!core.startsWith("exit=0")) return "安装 honk-core 失败\n$core"
        val daemon = installAsset("honk-androidd", "/data/adb/honk-android-app/bin/honk-androidd", "0755")
        if (!daemon.startsWith("exit=0")) return "安装守护程序失败\n$daemon"
        val sample = assets.open("config.dae.example").use { it.readBytes() }
        val config = runRoot(
            "if [ ! -f /data/adb/honk-android-app/config.dae.example ]; then cat > /data/adb/honk-android-app/config.dae.example; else cat >/dev/null; fi",
            sample
        )
        val version = runRoot("/data/adb/honk-android-app/bin/honk-core --version")
        return "核心和管理程序已释放。\n$core\n$daemon\n$config\n核心版本：\n$version"
    }

    private fun writeConfig(config: String): String = runRoot(
        "cat > /data/adb/honk-android-app/config.dae && chmod 0600 /data/adb/honk-android-app/config.dae",
        config.toByteArray(Charsets.UTF_8)
    )

    @Composable
    private fun HonkHome() {
        var status by remember { mutableStateOf("点击“检查并安装核心”") }
        var output by remember { mutableStateOf("首次运行会通过 KernelSU 的 su 接口释放核心，无需刷模块。") }
        var config by remember { mutableStateOf("") }
        var busy by remember { mutableStateOf(false) }
        val scope = rememberCoroutineScope()

        fun action(label: String, block: () -> String) {
            if (busy) return
            busy = true
            status = label
            scope.launch {
                output = withContext(Dispatchers.IO) { runCatching(block).getOrElse { "执行失败：${it.message}" } }
                busy = false
            }
        }

        Scaffold { pad ->
            Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Honk Android", style = MaterialTheme.typography.headlineMedium)
                Text("独立代理 App · 官方 Honk 核心 · KernelSU Root")
                Text(status, style = MaterialTheme.typography.titleMedium)
                Button(enabled = !busy, onClick = { action("正在安装核心…") { ensureInstalled() } }) { Text("检查并安装核心") }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(enabled = !busy, onClick = { action("正在启动…") { runRoot("/data/adb/honk-android-app/bin/honk-androidd start") } }) { Text("启动") }
                    OutlinedButton(enabled = !busy, onClick = { action("正在停止…") { runRoot("/data/adb/honk-android-app/bin/honk-androidd stop") } }) { Text("停止") }
                    OutlinedButton(enabled = !busy, onClick = { action("正在读取状态…") { runRoot("/data/adb/honk-android-app/bin/honk-androidd status") } }) { Text("状态") }
                }
                Text("DAE 配置", style = MaterialTheme.typography.titleMedium)
                OutlinedTextField(value = config, onValueChange = { config = it },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 180.dp),
                    label = { Text("粘贴完整 Honk/DAE 配置") },
                    placeholder = { Text("填写有效节点、DNS 和 routing 配置") })
                Button(enabled = !busy && config.isNotBlank(), onClick = {
                    action("正在保存配置…") { writeConfig(config) }
                }) { Text("保存配置") }
                OutlinedButton(enabled = !busy, onClick = {
                    action("正在读取日志…") { runRoot("tail -n 200 /data/adb/honk-android-app/log/honk-core.log 2>&1") }
                }) { Text("读取日志") }
                Surface(tonalElevation = 2.dp, modifier = Modifier.fillMaxWidth()) {
                    Text(output, Modifier.padding(12.dp))
                }
                Text("无需刷入 KernelSU 模块。当前版本尚未启用流量接管，不修改 Android Private DNS。", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
