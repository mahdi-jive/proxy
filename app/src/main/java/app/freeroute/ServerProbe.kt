package app.freeroute

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.Base64

/**
 * A lightweight endpoint reachability check. This measures TCP handshake time,
 * not a full VPN tunnel or ICMP latency test.
 */
object ServerProbe {
    data class Result(val reachable: Boolean, val latencyMs: Long? = null, val error: String? = null)

    suspend fun probe(configUri: String, timeoutMs: Int = 4_000): Result = withContext(Dispatchers.IO) {
        val endpoint = try {
            extractEndpoint(configUri)
        } catch (error: Exception) {
            return@withContext Result(false, error = error.message ?: "Invalid server endpoint")
        }

        val socket = Socket()
        val started = System.nanoTime()
        try {
            socket.connect(InetSocketAddress(endpoint.first, endpoint.second), timeoutMs)
            val elapsed = (System.nanoTime() - started) / 1_000_000L
            Result(true, elapsed.coerceAtLeast(1))
        } catch (error: Exception) {
            Result(false, error = error.message ?: "Connection failed")
        } finally {
            runCatching { socket.close() }
        }
    }

    private fun extractEndpoint(link: String): Pair<String, Int> {
        val value = link.trim()
        require(value.length in 8..16_384) { "Invalid share link" }
        val scheme = value.substringBefore("://").lowercase()
        if (scheme == "vmess") {
            val encoded = value.substringAfter("://").substringBefore('#')
            val normalized = encoded.replace('-', '+').replace('_', '/')
            val padded = normalized + "=".repeat((4 - normalized.length % 4) % 4)
            val json = JSONObject(String(Base64.getDecoder().decode(padded), StandardCharsets.UTF_8))
            val host = json.optString("add")
            val port = json.optString("port").toIntOrNull()
            require(host.isNotBlank() && port != null && port in 1..65535) { "VMess endpoint is invalid" }
            return host to port!!
        }

        val uri = URI(value)
        var host = uri.host?.takeIf { it.isNotBlank() }
        var port = uri.port
        if (host == null && (scheme == "ss" || scheme == "shadowsocks")) {
            val authority = uri.rawAuthority.orEmpty().substringBefore('@')
            val normalized = authority.replace('-', '+').replace('_', '/')
            val padded = normalized + "=".repeat((4 - normalized.length % 4) % 4)
            val decoded = runCatching { String(Base64.getDecoder().decode(padded), StandardCharsets.UTF_8) }.getOrNull()
            val endpoint = decoded?.substringAfter('@', "")?.takeIf { it.isNotBlank() }
            if (endpoint != null) {
                val parsed = URI("ss://placeholder@$endpoint")
                host = parsed.host
                port = parsed.port
            }
        }
        require(!host.isNullOrBlank()) { "Server host is missing" }
        require(port in 1..65535) { "Server port is invalid" }
        return host!! to port
    }
}
