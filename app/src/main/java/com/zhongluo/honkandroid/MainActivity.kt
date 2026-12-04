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
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme { HonkHome() } }
    }
}

@Composable
private fun HonkHome() {
    var status by remember { mutableStateOf("尚未检查") }
    var output by remember { mutableStateOf("点击检查 Root 开始。") }
    var busy by remember { mutableStateOf(false) }

    suspend fun root(command: String): String = withContext(Dispatchers.IO) {
        try {
            val p = ProcessBuilder("su", "-c", command).redirectErrorStream(true).start()
            val s = p.inputStream.bufferedReader().use { it.readText() }
            "exit=" + p.waitFor() + "\n" + s
        } catch (e: Exception) { "Root 命令失败：" + e.message }
    }
    fun execute(command: String, label: String) {
        busy = true
        MainScope().launch {
            output = root(command)
            status = label
            busy = false
        }
    }

    Scaffold { pad ->
        Column(
            Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text("Honk Android", style = MaterialTheme.typography.headlineMedium)
            Text("官方核心 · Root App · Android")
            ElevatedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text("运行状态", style = MaterialTheme.typography.titleMedium)
                    Text(status)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = !busy, onClick = { execute("id", "Root 检查完成") }) { Text("检查 Root") }
                OutlinedButton(enabled = !busy, onClick = {
                    execute("/data/adb/honk-android-app/bin/honk-androidd status", "服务状态已刷新")
                }) { Text("检查服务") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = !busy, onClick = {
                    execute("/data/adb/honk-android-app/bin/honk-androidd start", "已发送启动请求")
                }) { Text("启动核心") }
                OutlinedButton(enabled = !busy, onClick = {
                    execute("/data/adb/honk-android-app/bin/honk-androidd stop", "已发送停止请求")
                }) { Text("停止核心") }
            }
            OutlinedButton(enabled = !busy, onClick = {
                execute("/data/adb/honk-android-app/bin/honk-androidd logs", "日志已读取")
            }) { Text("查看日志") }
            Text("诊断输出", style = MaterialTheme.typography.titleMedium)
            Surface(tonalElevation = 2.dp, modifier = Modifier.fillMaxWidth()) {
                Text(output, Modifier.padding(12.dp))
            }
            Text("本阶段不会自动接管网络，也不会修改 Android Private DNS。", style = MaterialTheme.typography.bodySmall)
        }
    }
}
