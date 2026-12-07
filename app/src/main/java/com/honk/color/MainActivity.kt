package com.honk.color

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val Ink = androidx.compose.ui.graphics.Color(0xFF202124)
private val Muted = androidx.compose.ui.graphics.Color(0xFF70757A)
private val Blue = androidx.compose.ui.graphics.Color(0xFF356AE6)
private val SurfaceSoft = androidx.compose.ui.graphics.Color(0xFFF3F5F9)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { HonkTheme { HonkHome() } }
    }
}

@Composable
private fun HonkTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = lightColorScheme(
            primary = Blue,
            onPrimary = androidx.compose.ui.graphics.Color.White,
            background = androidx.compose.ui.graphics.Color(0xFFFAFAFC),
            surface = androidx.compose.ui.graphics.Color.White,
            onSurface = Ink
        ),
        typography = Typography(),
        content = content
    )
}

@Composable
private fun HonkHome() {
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                NavigationBarItem(selected = true, onClick = {}, icon = { Icon(Icons.Rounded.Home, null) }, label = { Text("首页") })
                NavigationBarItem(selected = false, onClick = {}, icon = { Icon(Icons.Rounded.Tune, null) }, label = { Text("配置") })
                NavigationBarItem(selected = false, onClick = {}, icon = { Icon(Icons.Rounded.Terminal, null) }, label = { Text("日志") })
                NavigationBarItem(selected = false, onClick = {}, icon = { Icon(Icons.Rounded.Settings, null) }, label = { Text("设置") })
            }
        }
    ) { inset ->
        Column(
            Modifier.fillMaxSize().padding(inset).padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Honk", fontSize = 30.sp, fontWeight = FontWeight.SemiBold, color = Ink)
                    Text("轻量、清晰的网络控制中心", color = Muted, fontSize = 13.sp)
                }
                Surface(shape = CircleShape, color = SurfaceSoft) {
                    Icon(Icons.Rounded.Bolt, contentDescription = null, tint = Blue, modifier = Modifier.padding(12.dp).size(24.dp))
                }
            }
            StatusCard()
            TrafficCard()
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                QuickCard("核心", "等待集成", Icons.Rounded.Memory, Modifier.weight(1f))
                QuickCard("网络", "等待检测", Icons.Rounded.Wifi, Modifier.weight(1f))
            }
            Text("快捷入口", fontWeight = FontWeight.SemiBold, color = Ink, fontSize = 17.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ActionTile("配置管理", Icons.Rounded.Description, Modifier.weight(1f))
                ActionTile("Doona 面板", Icons.Rounded.OpenInNew, Modifier.weight(1f))
                ActionTile("服务日志", Icons.Rounded.ReceiptLong, Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun StatusCard() {
    Card(shape = RoundedCornerShape(28.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(shape = CircleShape, color = androidx.compose.ui.graphics.Color(0xFFFFF3DA)) {
                    Icon(Icons.Rounded.PauseCircleOutline, null, tint = androidx.compose.ui.graphics.Color(0xFFAA7418), modifier = Modifier.padding(9.dp).size(23.dp))
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text("服务尚未接入", fontWeight = FontWeight.SemiBold, color = Ink)
                    Text("当前为界面构建阶段", color = Muted, fontSize = 12.sp)
                }
                Surface(color = SurfaceSoft, shape = RoundedCornerShape(50)) {
                    Text("未运行", color = Muted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp))
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = {}, enabled = false, modifier = Modifier.weight(1f), shape = RoundedCornerShape(16.dp)) {
                    Icon(Icons.Rounded.PlayArrow, null); Spacer(Modifier.width(6.dp)); Text("启动服务")
                }
                OutlinedButton(onClick = {}, enabled = false, modifier = Modifier.weight(1f), shape = RoundedCornerShape(16.dp)) {
                    Icon(Icons.Rounded.Stop, null); Spacer(Modifier.width(6.dp)); Text("停止服务")
                }
            }
        }
    }
}

@Composable
private fun TrafficCard() {
    Card(shape = RoundedCornerShape(28.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("流量趋势", fontWeight = FontWeight.SemiBold, color = Ink, modifier = Modifier.weight(1f))
                Text("示意图", color = Muted, fontSize = 11.sp)
            }
            Row(verticalAlignment = Alignment.Bottom) {
                Text("—", fontSize = 28.sp, fontWeight = FontWeight.SemiBold, color = Ink)
                Spacer(Modifier.width(6.dp))
                Text("实时速率将在核心接入后显示", color = Muted, fontSize = 11.sp)
            }
            SmoothLine(Modifier.fillMaxWidth().height(76.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("上行  —", color = Muted, fontSize = 12.sp)
                Text("下行  —", color = Muted, fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun SmoothLine(modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val points = listOf(0.78f, 0.70f, 0.74f, 0.48f, 0.56f, 0.36f, 0.44f, 0.25f, 0.32f, 0.18f)
        val path = Path()
        val dx = size.width / (points.size - 1)
        points.forEachIndexed { i, value ->
            val p = Offset(i * dx, value * size.height)
            if (i == 0) path.moveTo(p.x, p.y) else {
                val prev = Offset((i - 1) * dx, points[i - 1] * size.height)
                val mid = (prev.x + p.x) / 2f
                path.cubicTo(mid, prev.y, mid, p.y, p.x, p.y)
            }
        }
        drawPath(path, Blue.copy(alpha = 0.9f), style = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round))
    }
}

@Composable
private fun QuickCard(title: String, value: String, icon: androidx.compose.ui.graphics.vector.ImageVector, modifier: Modifier = Modifier) {
    Card(modifier, shape = RoundedCornerShape(22.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Icon(icon, null, tint = Blue)
            Text(title, fontWeight = FontWeight.Medium, color = Ink)
            Text(value, fontSize = 12.sp, color = Muted)
        }
    }
}

@Composable
private fun ActionTile(title: String, icon: androidx.compose.ui.graphics.vector.ImageVector, modifier: Modifier = Modifier) {
    Card(modifier, shape = RoundedCornerShape(20.dp), colors = CardDefaults.cardColors(containerColor = SurfaceSoft)) {
        Column(Modifier.padding(vertical = 14.dp, horizontal = 10.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(icon, null, tint = Blue)
            Text(title, fontSize = 11.sp, color = Ink, maxLines = 1)
        }
    }
}
