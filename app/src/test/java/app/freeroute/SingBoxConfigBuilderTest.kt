package app.freeroute

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.util.Base64

class SingBoxConfigBuilderTest {
    private fun outbound(link: String): JSONObject {
        val root = JSONObject(SingBoxConfigBuilder.fromShareLink(link))
        assertEquals("tun", root.getJSONArray("inbounds").getJSONObject(0).getString("type"))
        return root.getJSONArray("outbounds").getJSONObject(0)
    }

    @Test fun convertsVlessRealityWebSocket() {
        val result = outbound("vless://11111111-1111-1111-1111-111111111111@example.com:443?security=reality&sni=cdn.example.com&fp=chrome&pbk=public-key&sid=abcd&type=ws&path=%2Fedge&host=cdn.example.com")
        assertEquals("vless", result.getString("type"))
        assertEquals("11111111-1111-1111-1111-111111111111", result.getString("uuid"))
        assertEquals("public-key", result.getJSONObject("tls").getJSONObject("reality").getString("public_key"))
        assertEquals("/edge", result.getJSONObject("transport").getString("path"))
    }

    @Test fun convertsVmessWebSocketTls() {
        val payload = JSONObject()
            .put("add", "vmess.example.com").put("port", "443")
            .put("id", "22222222-2222-2222-2222-222222222222")
            .put("aid", "0").put("scy", "auto").put("net", "ws")
            .put("tls", "tls").put("sni", "vmess.example.com")
            .put("path", "/ws").put("host", "vmess.example.com")
        val encoded = Base64.getEncoder().encodeToString(payload.toString().toByteArray(StandardCharsets.UTF_8))
        val result = outbound("vmess://$encoded")
        assertEquals("vmess", result.getString("type"))
        assertEquals("ws", result.getJSONObject("transport").getString("type"))
        assertTrue(result.getJSONObject("tls").getBoolean("enabled"))
    }

    @Test fun convertsTrojanWithTls() {
        val result = outbound("trojan://secret-pass@trojan.example.com:443?sni=trojan.example.com")
        assertEquals("trojan", result.getString("type"))
        assertEquals("secret-pass", result.getString("password"))
        assertTrue(result.getJSONObject("tls").getBoolean("enabled"))
    }

    @Test fun convertsShadowsocksBase64Credentials() {
        val credentials = Base64.getEncoder().encodeToString("chacha20-ietf-poly1305:ss-pass".toByteArray())
        val result = outbound("ss://$credentials@ss.example.com:8388")
        assertEquals("shadowsocks", result.getString("type"))
        assertEquals("chacha20-ietf-poly1305", result.getString("method"))
        assertEquals("ss-pass", result.getString("password"))
    }

    @Test fun convertsHysteria2WithSalamander() {
        val result = outbound("hysteria2://hy-pass@hy.example.com:443?obfs=salamander&obfs-password=obfs-pass&sni=hy.example.com&upmbps=20&downmbps=100")
        assertEquals("hysteria2", result.getString("type"))
        assertEquals("salamander", result.getJSONObject("obfs").getString("type"))
        assertEquals(20, result.getInt("up_mbps"))
    }

    @Test fun convertsTuic() {
        val result = outbound("tuic://33333333-3333-3333-3333-333333333333:tuic-pass@tuic.example.com:443?congestion_control=bbr&udp_relay_mode=native&sni=tuic.example.com")
        assertEquals("tuic", result.getString("type"))
        assertEquals("bbr", result.getString("congestion_control"))
        assertFalse(result.getBoolean("zero_rtt_handshake"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsRealityWithoutPublicKey() {
        outbound("vless://11111111-1111-1111-1111-111111111111@example.com:443?security=reality")
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsUnsupportedTransportInsteadOfSilentlyDroppingIt() {
        outbound("vless://11111111-1111-1111-1111-111111111111@example.com:443?type=xhttp")
    }
}
