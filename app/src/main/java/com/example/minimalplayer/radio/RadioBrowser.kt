package com.example.minimalplayer.radio

import com.example.minimalplayer.playlist.PlaylistChannel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Открытый каталог интернет-радио radio-browser.info (без ключей и регистрации). */
object RadioBrowser {
    private val hosts = listOf(
        "https://de1.api.radio-browser.info",
        "https://nl1.api.radio-browser.info",
        "https://at1.api.radio-browser.info"
    )

    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    suspend fun fetch(countryCode: String?, limit: Int = 400): Result<List<PlaylistChannel>> =
        withContext(Dispatchers.IO) {
            var last: Throwable? = null
            for (host in hosts) {
                val r = runCatching { load(host, countryCode, limit) }
                if (r.isSuccess) return@withContext r
                last = r.exceptionOrNull()
            }
            Result.failure(last ?: IOException("Каталог радио недоступен"))
        }

    private fun load(host: String, countryCode: String?, limit: Int): List<PlaylistChannel> {
        val url = buildString {
            append(host)
            append("/json/stations/search?order=clickcount&reverse=true&hidebroken=true&limit=")
            append(limit)
            if (!countryCode.isNullOrBlank()) append("&countrycode=").append(countryCode)
        }
        val req = Request.Builder().url(url).header("User-Agent", "MinimalPlayer/1.0").build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("Каталог радио: HTTP ${resp.code}")
            val arr = JSONArray(resp.body!!.string())
            val out = ArrayList<PlaylistChannel>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val stream = o.optString("url_resolved").ifBlank { o.optString("url") }
                val name = o.optString("name").trim()
                if (stream.isBlank() || name.isBlank()) continue
                val tag = o.optString("tags").split(',').map { it.trim() }.firstOrNull { it.isNotEmpty() }
                out += PlaylistChannel(
                    id = "rb_$i",
                    name = name,
                    streamUrl = stream,
                    logoUrl = o.optString("favicon").takeIf { it.startsWith("http") },
                    group = tag?.replaceFirstChar { it.uppercase() } ?: "Радио",
                    tvgId = null,
                    isRadio = true
                )
            }
            if (out.isEmpty()) throw IOException("Каталог вернул пустой список")
            return out
        }
    }
}
