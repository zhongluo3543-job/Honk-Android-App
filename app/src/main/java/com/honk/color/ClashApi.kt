package com.honk.color

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
import java.net.URLEncoder

/**
 * Loopback Clash-compatible API used by Honk Core. All calls stay on
 * Proxy.NO_PROXY so the control plane never follows the system/VPN proxy.
 */
object ClashApi {
    data class Endpoint(val host: String, val port: Int, val secret: String) {
        val base: String get() = if (host.contains(':')) "http://[$host]:$port" else "http://$host:$port"
    }

    data class ProxyGroup(
        val name: String,
        val now: String,
        val all: List<String>,
        val type: String
    )

    data class ProxyNode(
        val name: String,
        val type: String,
        val delay: Int?,
        val alive: Boolean
    )

    data class ConnectionsSummary(
        val count: Int,
        val uploadTotal: Long,
        val downloadTotal: Long
    )

    data class Snapshot(
        val version: String,
        val groups: List<ProxyGroup>,
        val nodes: List<ProxyNode>,
        val allNames: Map<String, String>,
        val connections: ConnectionsSummary?
    )

    fun parseEndpoint(config: String): Endpoint? {
        val block = Regex("""(?s)clash_api\s*\{(.*?)\}""")
            .find(config)?.groupValues?.get(1) ?: return null
        val address = Regex("""(?m)^\s*external_controller\s*:\s*['"]?([^'"\s#]+)""")
            .find(block)?.groupValues?.get(1)?.trim() ?: return null
        val separator = address.lastIndexOf(':')
        if (separator <= 0 || separator == address.lastIndex) return null
        val host = address.substring(0, separator).trim().removePrefix("[").removeSuffix("]")
        val port = address.substring(separator + 1).toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        if (host !in setOf("127.0.0.1", "localhost", "::1")) return null
        val secret = Regex("""(?m)^\s*secret\s*:\s*['"]?([^'"\s#]*)""")
            .find(block)?.groupValues?.get(1).orEmpty()
        return Endpoint(host, port, secret)
    }

    private fun open(endpoint: Endpoint, path: String, method: String = "GET"): HttpURLConnection {
        val connection = URL(endpoint.base + path).openConnection(Proxy.NO_PROXY) as HttpURLConnection
        connection.requestMethod = method
        connection.connectTimeout = 3000
        connection.readTimeout = 6000
        connection.useCaches = false
        connection.setRequestProperty("Accept", "application/json")
        if (endpoint.secret.isNotEmpty()) {
            connection.setRequestProperty("Authorization", "Bearer ${endpoint.secret}")
        }
        return connection
    }

    private fun readBody(connection: HttpURLConnection): String {
        val stream = if (connection.responseCode in 200..299) connection.inputStream else connection.errorStream
        return stream?.bufferedReader()?.use { it.readText() }.orEmpty()
    }

    fun fetchSnapshot(config: String): Result<Snapshot> = runCatching {
        val endpoint = parseEndpoint(config) ?: error("配置中未找到本机 Clash API 地址")
        val proxiesConn = open(endpoint, "/proxies")
        val proxiesText = try {
            val code = proxiesConn.responseCode
            val body = readBody(proxiesConn)
            require(code in 200..299) { "Clash API HTTP $code" }
            body
        } finally {
            proxiesConn.disconnect()
        }
        val proxies = JSONObject(proxiesText).getJSONObject("proxies")

        val groups = mutableListOf<ProxyGroup>()
        val nodes = mutableListOf<ProxyNode>()
        val allNames = mutableMapOf<String, String>()
        val keys = proxies.keys()
        while (keys.hasNext()) {
            val name = keys.next()
            val item = proxies.optJSONObject(name) ?: continue
            val type = item.optString("type")
            val allArray = item.optJSONArray("all")
            if (allArray != null) {
                val list = mutableListOf<String>()
                for (i in 0 until allArray.length()) list.add(allArray.optString(i))
                groups.add(ProxyGroup(name, item.optString("now"), list, type))
            } else if (type.isNotBlank() && type != "Direct" && type != "Reject" && type != "Block" && type != "Pass") {
                val history = item.optJSONArray("history")
                var delay: Int? = null
                if (history != null) {
                    for (i in history.length() - 1 downTo 0) {
                        val entry = history.optJSONObject(i) ?: continue
                        val value = entry.optInt("delay", 0)
                        if (value > 0) {
                            delay = value
                            break
                        }
                    }
                }
                nodes.add(ProxyNode(name, type, delay, item.optBoolean("alive", true)))
            }
            allNames[name] = type
        }

        var version = ""
        val versionConn = try {
            open(endpoint, "/version")
        } catch (_: Exception) {
            null
        }
        if (versionConn != null) {
            try {
                if (versionConn.responseCode in 200..299) {
                    version = JSONObject(readBody(versionConn)).optString("version")
                }
            } catch (_: Exception) {
                // Version is optional metadata.
            } finally {
                versionConn.disconnect()
            }
        }

        val connections = try {
            val conn = open(endpoint, "/connections")
            try {
                if (conn.responseCode in 200..299) {
                    val root = JSONObject(readBody(conn))
                    val array = root.optJSONArray("connections")
                    ConnectionsSummary(
                        count = array?.length() ?: 0,
                        uploadTotal = root.optLong("uploadTotal", 0L),
                        downloadTotal = root.optLong("downloadTotal", 0L)
                    )
                } else null
            } finally {
                conn.disconnect()
            }
        } catch (_: Exception) {
            null
        }

        Snapshot(
            version = version,
            groups = groups.sortedBy { it.name },
            nodes = nodes.sortedBy { it.name },
            allNames = allNames,
            connections = connections
        )
    }

    fun select(config: String, group: String, node: String): Result<Unit> = runCatching {
        val endpoint = parseEndpoint(config) ?: error("配置中未找到本机 Clash API 地址")
        val path = "/proxies/" + URLEncoder.encode(group, "UTF-8").replace("+", "%20")
        val connection = open(endpoint, path, "PUT").apply {
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
        }
        try {
            connection.outputStream.use { out ->
                out.write(JSONObject().put("name", node).toString().toByteArray(Charsets.UTF_8))
            }
            val code = connection.responseCode
            if (code !in 200..299) {
                error("切换节点失败 HTTP $code ${readBody(connection).take(120)}")
            }
        } finally {
            connection.disconnect()
        }
    }

    fun delayTest(config: String, node: String, timeoutMs: Int = 4000): Result<Int> = runCatching {
        val endpoint = parseEndpoint(config) ?: error("配置中未找到本机 Clash API 地址")
        val path = "/proxies/" + URLEncoder.encode(node, "UTF-8").replace("+", "%20") +
            "/delay?timeout=$timeoutMs&url=" + URLEncoder.encode("http://www.gstatic.com/generate_204", "UTF-8")
        val connection = open(endpoint, path).apply { readTimeout = timeoutMs + 3000 }
        try {
            val code = connection.responseCode
            val body = readBody(connection)
            if (code !in 200..299) {
                error("测速失败 HTTP $code")
            }
            val delay = JSONObject(body).optInt("delay", 0)
            if (delay <= 0) error("测速无有效结果")
            delay
        } finally {
            connection.disconnect()
        }
    }
}
