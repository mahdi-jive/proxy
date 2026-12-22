package app.freeroute

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Base64

/**
 * Converts public share links into a minimal sing-box 1.14 JSON configuration.
 *
 * The input is untrusted. Unsupported transports and security-sensitive options
 * fail closed instead of being silently discarded.
 */
object SingBoxConfigBuilder {
    fun fromShareLink(shareLink: String): String {
        require(shareLink.length in 8..16_384) { "Invalid or oversized share link" }
        val link = shareLink.trim()
        val scheme = link.substringBefore("://").lowercase()
        val outbound = when (scheme) {
            "vless", "trojan", "ss", "shadowsocks", "hysteria2", "hy2", "tuic" ->
                parseUriOutbound(URI(link), scheme)
            "vmess" -> parseVmess(link)
            else -> throw IllegalArgumentException("Unsupported protocol: $scheme")
        }
        outbound.put("tag", "proxy")

        val dns = JSONObject()
            .put("servers", JSONArray().put(JSONObject()
                .put("type", "udp")
                .put("tag", "remote-dns")
                .put("server", "1.1.1.1")))
            .put("final", "remote-dns")
            .put("strategy", "prefer_ipv4")

        val tun = JSONObject()
            .put("type", "tun")
            .put("tag", "tun-in")
            .put("address", JSONArray().put("172.19.0.1/30").put("fdfe:dcba:9876::1/126"))
            .put("mtu", 1400)
            .put("auto_route", true)
            .put("strict_route", true)
            .put("stack", "mixed")
            .put("sniff", true)

        val outbounds = JSONArray()
            .put(outbound)
            .put(JSONObject().put("type", "direct").put("tag", "direct"))
            .put(JSONObject().put("type", "block").put("tag", "block"))

        return JSONObject()
            .put("log", JSONObject().put("level", "warn"))
            .put("dns", dns)
            .put("inbounds", JSONArray().put(tun))
            .put("outbounds", outbounds)
            .put("route", JSONObject()
                .put("auto_detect_interface", true)
                .put("final", "proxy")
                .put("rules", JSONArray().put(JSONObject()
                    .put("protocol", "dns")
                    .put("action", "hijack-dns"))))
            .toString(2)
    }

    private fun parseUriOutbound(uri: URI, scheme: String): JSONObject {
        val host = requireNotNull(uri.host?.takeIf { it.isNotBlank() }) { "Server host is missing" }
        val port = uri.port
        require(port in 1..65535) { "Server port is invalid" }
        val query = parseQuery(uri.rawQuery)
        val userInfo = decode(uri.rawUserInfo.orEmpty())
        val label = uri.rawFragment?.let(::decode)

        val result = when (scheme) {
            "vless" -> {
                require(userInfo.isNotBlank()) { "VLESS UUID is missing" }
                JSONObject().put("type", "vless").put("server", host).put("server_port", port)
                    .put("uuid", userInfo.substringBefore(':'))
                    .apply {
                        query["flow"]?.takeIf { it.isNotBlank() }?.let { put("flow", it) }
                        putTlsIfNeeded(this, query, host)
                        putTransportIfNeeded(this, query)
                    }
            }
            "trojan" -> {
                require(userInfo.isNotBlank()) { "Trojan password is missing" }
                JSONObject().put("type", "trojan").put("server", host).put("server_port", port)
                    .put("password", userInfo.substringBefore(':'))
                    .apply {
                        putTls(this, query, host, defaultEnabled = true)
                        putTransportIfNeeded(this, query)
                    }
            }
            "ss", "shadowsocks" -> {
                require(query["plugin"].isNullOrBlank()) { "Shadowsocks plugins are not supported yet" }
                val credentials = decodeShadowsocksCredentials(uri, userInfo)
                require(credentials.first.isNotBlank() && credentials.second.isNotBlank()) {
                    "Shadowsocks method or password is missing"
                }
                JSONObject().put("type", "shadowsocks").put("server", host).put("server_port", port)
                    .put("method", credentials.first).put("password", credentials.second)
            }
            "hysteria2", "hy2" -> {
                require(userInfo.isNotBlank()) { "Hysteria2 password is missing" }
                JSONObject().put("type", "hysteria2").put("server", host).put("server_port", port)
                    .put("password", userInfo.substringBefore(':'))
                    .apply {
                        putTls(this, query, host, defaultEnabled = true)
                        query["obfs"]?.takeIf { it.isNotBlank() }?.let { obfs ->
                            require(obfs.equals("salamander", true)) { "Unsupported Hysteria2 obfuscation" }
                            val obfsPassword = query["obfs-password"]
                                ?: throw IllegalArgumentException("Hysteria2 obfuscation password is missing")
                            put("obfs", JSONObject().put("type", "salamander").put("password", obfsPassword))
                        }
                        query["upmbps"]?.toIntOrNull()?.let { put("up_mbps", it.coerceAtLeast(1)) }
                        query["downmbps"]?.toIntOrNull()?.let { put("down_mbps", it.coerceAtLeast(1)) }
                    }
            }
            "tuic" -> {
                val parts = userInfo.split(':', limit = 2)
                require(parts.size == 2 && parts.all { it.isNotBlank() }) { "TUIC UUID or password is missing" }
                JSONObject().put("type", "tuic").put("server", host).put("server_port", port)
                    .put("uuid", parts[0]).put("password", parts[1])
                    .put("congestion_control", query["congestion_control"] ?: "bbr")
                    .put("udp_relay_mode", query["udp_relay_mode"] ?: "native")
                    .put("zero_rtt_handshake", query["zero_rtt"]?.toBooleanStrictOrNull() ?: false)
                    .apply { putTls(this, query, host, defaultEnabled = true) }
            }
            else -> throw IllegalArgumentException("Unsupported protocol: $scheme")
        }
        if (!label.isNullOrBlank()) result.put("tag", label.take(80))
        return result
    }

    private fun parseVmess(link: String): JSONObject {
        val encoded = link.substringAfter("://").substringBefore('#').trim()
        require(encoded.isNotBlank()) { "VMess payload is missing" }
        val normalized = encoded.replace('-', '+').replace('_', '/')
        val padded = normalized + "=".repeat((4 - normalized.length % 4) % 4)
        val decoded = try {
            String(Base64.getDecoder().decode(padded), StandardCharsets.UTF_8)
        } catch (_: IllegalArgumentException) {
            throw IllegalArgumentException("VMess payload is not valid base64")
        }
        val data = try { JSONObject(decoded) } catch (_: Exception) {
            throw IllegalArgumentException("VMess payload is not valid JSON")
        }
        val host = data.optString("add").takeIf { it.isNotBlank() }
            ?: throw IllegalArgumentException("VMess server host is missing")
        val port = data.optString("port").toIntOrNull()
            ?: throw IllegalArgumentException("VMess server port is invalid")
        require(port in 1..65535) { "VMess server port is invalid" }
        val uuid = data.optString("id")
        require(uuid.isNotBlank()) { "VMess UUID is missing" }

        val query = mutableMapOf<String, String>()
        val tls = data.optString("tls").equals("tls", true) || data.optString("tls") == "1"
        if (tls) {
            query["security"] = "tls"
            query["sni"] = data.optString("sni").ifBlank { data.optString("host") }
            query["fp"] = data.optString("fp")
        }
        val network = data.optString("net", "tcp").lowercase()
        query["type"] = network
        query["path"] = data.optString("path")
        query["host"] = data.optString("host")
        query["serviceName"] = data.optString("path")

        val outbound = JSONObject()
            .put("type", "vmess").put("server", host).put("server_port", port)
            .put("uuid", uuid)
            .put("security", data.optString("scy").ifBlank { "auto" })
            .put("alter_id", data.optInt("aid", 0))
        putTlsIfNeeded(outbound, query, host)
        putTransportIfNeeded(outbound, query)
        data.optString("ps").takeIf { it.isNotBlank() }?.let { outbound.put("tag", it.take(80)) }
        return outbound
    }

    private fun putTlsIfNeeded(outbound: JSONObject, query: Map<String, String>, host: String) {
        val security = query["security"]?.lowercase()
        if (security == "tls" || security == "reality") putTls(outbound, query, host, true)
        else if (!security.isNullOrBlank() && security != "none") {
            throw IllegalArgumentException("Unsupported TLS security mode: $security")
        }
    }

    private fun putTls(outbound: JSONObject, query: Map<String, String>, host: String, defaultEnabled: Boolean) {
        val enabled = query["security"]?.let { it.equals("tls", true) || it.equals("reality", true) }
            ?: defaultEnabled
        if (!enabled) return
        val tls = JSONObject()
            .put("enabled", true)
            .put("server_name", query["sni"]?.takeIf { it.isNotBlank() } ?: host)
            .put("insecure", query["allowInsecure"] == "1" || query["insecure"] == "1")
        query["fp"]?.takeIf { it.isNotBlank() }?.let {
            tls.put("utls", JSONObject().put("enabled", true).put("fingerprint", it))
        }
        if (query["security"].equals("reality", true) || query["pbk"] != null) {
            val publicKey = query["pbk"]?.takeIf { it.isNotBlank() }
                ?: throw IllegalArgumentException("REALITY public key is missing")
            tls.put("reality", JSONObject()
                .put("enabled", true)
                .put("public_key", publicKey)
                .put("short_id", query["sid"] ?: ""))
        }
        outbound.put("tls", tls)
    }

    private fun putTransportIfNeeded(outbound: JSONObject, query: Map<String, String>) {
        when (query["type"]?.lowercase() ?: "tcp") {
            "tcp", "raw" -> Unit
            "ws" -> {
                val headers = JSONObject()
                query["host"]?.takeIf { it.isNotBlank() }?.let { headers.put("Host", it) }
                outbound.put("transport", JSONObject().put("type", "ws")
                    .put("path", query["path"] ?: "/").put("headers", headers))
            }
            "grpc" -> outbound.put("transport", JSONObject().put("type", "grpc")
                .put("service_name", query["serviceName"] ?: query["servicename"] ?: ""))
            "httpupgrade" -> outbound.put("transport", JSONObject().put("type", "httpupgrade")
                .put("host", query["host"] ?: "").put("path", query["path"] ?: "/"))
            "h2", "http" -> throw IllegalArgumentException("HTTP/2 transport is not supported by this adapter yet")
            else -> throw IllegalArgumentException("Unsupported transport: ${query["type"]}")
        }
    }

    private fun decodeShadowsocksCredentials(uri: URI, userInfo: String): Pair<String, String> {
        if (userInfo.contains(':')) return userInfo.substringBefore(':') to userInfo.substringAfter(':')
        val authority = uri.rawAuthority.orEmpty()
        val encoded = authority.substringBefore('@').takeIf { it.isNotBlank() } ?: userInfo
        val decoded = runCatching {
            val normalized = encoded.replace('-', '+').replace('_', '/')
            val padded = normalized + "=".repeat((4 - normalized.length % 4) % 4)
            String(Base64.getDecoder().decode(padded), StandardCharsets.UTF_8)
        }.getOrNull() ?: encoded
        val split = decoded.indexOf(':')
        require(split > 0) { "Shadowsocks credentials are malformed" }
        return decoded.substring(0, split) to decoded.substring(split + 1)
    }

    private fun parseQuery(rawQuery: String?): Map<String, String> {
        if (rawQuery.isNullOrBlank()) return emptyMap()
        return rawQuery.split('&').mapNotNull { part ->
            if (part.isBlank()) return@mapNotNull null
            val key = decode(part.substringBefore('=')).lowercase()
            val value = decode(part.substringAfter('=', ""))
            key.takeIf { it.isNotBlank() }?.let { it to value }
        }.toMap()
    }

    private fun decode(value: String): String =
        URLDecoder.decode(value.replace("+", "%2B"), StandardCharsets.UTF_8)
}
