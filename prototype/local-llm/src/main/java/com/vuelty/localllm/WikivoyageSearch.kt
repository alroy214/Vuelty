package com.vuelty.localllm

import android.text.Html
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal class WikivoyageSearch {
    suspend fun find(destination: String): List<PublicTravelSource> = withContext(Dispatchers.IO) {
        require(Regex("[\\p{L}\\p{M}][\\p{L}\\p{M} .,'’()-]{0,79}").matches(destination))
        val endpoint = "https://en.wikivoyage.org/w/api.php?action=query&format=json&list=search" +
            "&srnamespace=0&srlimit=5&srprop=snippet&srsearch=" +
            URLEncoder.encode(destination, "UTF-8")
        val connection = URL(endpoint).openConnection() as HttpsURLConnection
        connection.instanceFollowRedirects = false
        connection.connectTimeout = 6_000
        connection.readTimeout = 6_000
        connection.setRequestProperty("Accept", "application/json")
        connection.setRequestProperty("User-Agent",
            "VueltyLocalLab/0.1 (https://github.com/alroy214/Vuelty)")
        val json = try {
            check(connection.responseCode == 200)
            val bytes = connection.inputStream.use { input ->
                val buffer = ByteArray(65_537)
                var offset = 0
                while (offset < buffer.size) {
                    val count = input.read(buffer, offset, buffer.size - offset)
                    if (count < 0) break
                    offset += count
                }
                check(offset < buffer.size)
                String(buffer, 0, offset, Charsets.UTF_8)
            }
            JSONObject(bytes).getJSONObject("query").getJSONArray("search")
        } finally {
            connection.disconnect()
        }
        (0 until minOf(5, json.length())).mapNotNull { index ->
            val result = json.optJSONObject(index) ?: return@mapNotNull null
            val title = result.optString("title").trim()
            val snippet = Html.fromHtml(result.optString("snippet").take(1_200), Html.FROM_HTML_MODE_LEGACY)
                .toString().trim()
            if (title.isEmpty() || title.length > 120 || snippet.isEmpty() ||
                title.any { it in ":/?#\\" || it.isISOControl() }) return@mapNotNull null
            val uri = URI("https", "en.wikivoyage.org", "/wiki/" + title.replace(' ', '_'), null)
            PublicTravelSource(title, snippet, uri.toASCIIString())
        }
    }
}
