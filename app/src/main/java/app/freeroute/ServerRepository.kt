package app.freeroute

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

data class ServerItem(
    val id: String,
    val protocol: String,
    val label: String?,
    val countryCode: String?,
    val configUri: String
)

class ServerRepository {
    suspend fun getServers(): List<ServerItem> = withContext(Dispatchers.IO) {
        val endpoint = "${BuildConfig.API_BASE_URL.trimEnd('/')}/api/v1/servers?limit=500"
        val connection = URL(endpoint).openConnection() as HttpURLConnection
        connection.requestMethod = "GET"
        connection.connectTimeout = 10_000
        connection.readTimeout = 15_000
        connection.setRequestProperty("Accept", "application/json")
        connection.setRequestProperty("User-Agent", "FreeRoute-Android/0.1")

        try {
            val status = connection.responseCode
            if (status !in 200..299) throw IOException("Server catalogue returned HTTP $status")
            val payload = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val items = JSONObject(payload).optJSONArray("items") ?: return@withContext emptyList()
            buildList {
                for (index in 0 until items.length()) {
                    val item = items.optJSONObject(index) ?: continue
                    val config = item.optString("config_uri").takeIf { it.isNotBlank() } ?: continue
                    add(ServerItem(
                        id = item.optString("id"),
                        protocol = item.optString("protocol", "unknown"),
                        label = item.optString("label").takeIf { it.isNotBlank() && it != "null" },
                        countryCode = item.optString("country_code").takeIf { it.isNotBlank() && it != "null" },
                        configUri = config
                    ))
                }
            }
        } finally {
            connection.disconnect()
        }
    }
}
