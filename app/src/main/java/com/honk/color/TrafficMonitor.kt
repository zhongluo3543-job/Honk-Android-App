package com.honk.color

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL

data class TrafficPoint(val uploadBytesPerSecond: Long, val downloadBytesPerSecond: Long)

data class TrafficUpdate(
    val point: TrafficPoint? = null,
    val error: String? = null
)

/**
 * Reads Honk's Clash-compatible /traffic JSON-lines stream.
 * The controller is loopback-only and its port/secret come from the imported
 * config, so no extra daemon, permission, or hard-coded port is required.
 */
object TrafficMonitor {
    private data class Endpoint(val url: String, val secret: String)

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun stream(config: String): Flow<TrafficUpdate> = callbackFlow {
        val endpoint = parseEndpoint(config)
        if (endpoint == null) {
            trySend(TrafficUpdate(error = "配置中未找到本机 Clash API 地址"))
            close()
            return@callbackFlow
        }

        val worker = launch(Dispatchers.IO) {
            while (isActive) {
                var connection: HttpURLConnection? = null
                try {
                    // Never let the app's traffic telemetry follow a system or
                    // VPN proxy. It is a loopback control stream, not datapath
                    // traffic; using the default proxy caused false disconnects.
                    connection = URL(endpoint.url).openConnection(Proxy.NO_PROXY) as HttpURLConnection
                    connection.requestMethod = "GET"
                    connection.connectTimeout = 3000
                    connection.readTimeout = 0
                    connection.useCaches = false
                    connection.setRequestProperty("Accept", "application/json")
                    if (endpoint.secret.isNotEmpty()) {
                        connection.setRequestProperty("Authorization", "Bearer ${endpoint.secret}")
                    }

                    val code = connection.responseCode
                    if (code != HttpURLConnection.HTTP_OK) {
                        throw IllegalStateException("Clash API HTTP $code")
                    }

                    connection.inputStream.bufferedReader().use { reader ->
                        while (isActive) {
                            val line = reader.readLine() ?: break
                            if (line.isBlank()) continue
                            val json = JSONObject(line)
                            trySend(
                                TrafficUpdate(
                                    point = TrafficPoint(
                                        uploadBytesPerSecond = json.optLong("up", 0L).coerceAtLeast(0L),
                                        downloadBytesPerSecond = json.optLong("down", 0L).coerceAtLeast(0L)
                                    )
                                )
                            )
                        }
                    }
                    if (isActive) trySend(TrafficUpdate(error = "流量连接中断，正在重连"))
                } catch (error: Exception) {
                    if (isActive) {
                        val detail = error.message?.take(80).orEmpty()
                        trySend(TrafficUpdate(error = if (detail.isBlank()) "等待核心流量接口" else "等待核心流量接口：$detail"))
                    }
                } finally {
                    connection?.disconnect()
                }
                if (isActive) delay(2000)
            }
        }

        awaitClose { worker.cancel() }
    }

    private fun parseEndpoint(config: String): Endpoint? {
        val block = Regex("""(?s)clash_api\s*\{(.*?)\}""")
            .find(config)?.groupValues?.get(1) ?: return null
        val address = Regex("""(?m)^\s*external_controller\s*:\s*['"]?([^'"\s#]+)""")
            .find(block)?.groupValues?.get(1)?.trim() ?: return null
        val separator = address.lastIndexOf(':')
        if (separator <= 0 || separator == address.lastIndex) return null
        val host = address.substring(0, separator).trim().removePrefix("[").removeSuffix("]")
        val port = address.substring(separator + 1).toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        if (host !in setOf("127.0.0.1", "localhost", "::1")) return null
        val urlHost = if (host.contains(':')) "[$host]" else host
        val secret = Regex("""(?m)^\s*secret\s*:\s*['"]?([^'"\s#]*)""")
            .find(block)?.groupValues?.get(1).orEmpty()
        return Endpoint("http://$urlHost:$port/traffic", secret)
    }
}
