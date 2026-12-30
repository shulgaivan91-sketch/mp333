package com.example.minimalplayer.lyrics

import android.util.Base64
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.zip.InflaterInputStream

/**
 * Тексты KuGou: сначала KRC (время каждого слова), если не вышло — обычный LRC.
 * Интерфейс неофициальный и без гарантий: может измениться в любой момент.
 */
internal object KuGou {
    private val KEY = intArrayOf(64, 71, 97, 119, 94, 50, 116, 71, 81, 54, 49, 45, 206, 210, 110, 105)
    private val KRC_LINE = Regex("""^\[(\d+),(\d+)](.*)$""")
    private val KRC_WORD = Regex("""<(\d+),(\d+),-?\d+>([^<]*)""")
    private val CREDIT = Regex("""[\u4e00-\u9fff].*[:：]""")

    fun find(title: String, artist: String, durSec: Long): String? {
        val query = enc(listOf(artist, title).filter { it.isNotBlank() }.joinToString(" "))
        val songs = JSONObject(
            get("https://mobileservice.kugou.com/api/v3/search/song?format=json&page=1&pagesize=8&keyword=$query") ?: return null
        ).optJSONObject("data")?.optJSONArray("info") ?: return null

        for (i in 0 until songs.length()) {
            val song = songs.optJSONObject(i) ?: continue
            // только уверенное совпадение, чтобы не показать чужой текст
            if (!similar(song.optString("songname"), title)) continue
            if (artist.isNotBlank() && !similar(song.optString("singername"), artist)) continue
            val dur = song.optLong("duration")
            if (durSec > 0 && kotlin.math.abs(dur - durSec) > 6) continue

            val list = JSONObject(
                get("https://lyrics.kugou.com/search?ver=1&man=yes&client=mobi&keyword=$query&duration=${dur * 1000}&hash=${song.optString("hash")}")
                    ?: continue
            ).optJSONArray("candidates") ?: continue
            val c = list.optJSONObject(0) ?: continue
            val ids = "id=${c.optString("id")}&accesskey=${c.optString("accesskey")}"

            download(ids, "krc")?.let { runCatching { fromKrc(decrypt(it)) }.getOrNull() }?.let { return it }
            download(ids, "lrc")?.let { return String(it, Charsets.UTF_8).removePrefix("\uFEFF") }
        }
        return null
    }

    private fun download(ids: String, fmt: String): ByteArray? {
        val json = get("https://lyrics.kugou.com/download?ver=1&client=pc&$ids&fmt=$fmt&charset=utf8") ?: return null
        val content = JSONObject(json).optString("content")
        return if (content.isBlank()) null else Base64.decode(content, Base64.DEFAULT)
    }

    private fun decrypt(data: ByteArray): String {
        val body = ByteArray(data.size - 4) { i -> (data[i + 4].toInt() xor KEY[i % KEY.size]).toByte() }
        return InflaterInputStream(body.inputStream()).use { String(it.readBytes(), Charsets.UTF_8) }
    }

    /** KRC → расширенный LRC: [начало]<время>слово ... <конец>. */
    private fun fromKrc(krc: String): String? {
        val out = StringBuilder()
        for (raw in krc.lines()) {
            val line = KRC_LINE.find(raw.trim()) ?: continue
            val start = line.groupValues[1].toLong()
            val words = KRC_WORD.findAll(line.groupValues[3]).toList()
            if (words.isEmpty() || CREDIT.containsMatchIn(words.joinToString("") { it.groupValues[3] })) continue
            out.append('[').append(stamp(start)).append(']')
            var end = start
            for (w in words) {
                val from = start + w.groupValues[1].toLong()
                end = from + w.groupValues[2].toLong()
                out.append('<').append(stamp(from)).append('>').append(w.groupValues[3])
            }
            out.append('<').append(stamp(end)).append(">\n")
        }
        return out.toString().ifBlank { null }
    }

    private fun stamp(ms: Long): String =
        String.format(java.util.Locale.US, "%02d:%02d.%03d", ms / 60_000, ms / 1000 % 60, ms % 1000)

    private fun similar(x: String, y: String): Boolean {
        val a = x.lowercase().filter { it.isLetterOrDigit() }
        val b = y.lowercase().filter { it.isLetterOrDigit() }
        if (a.isEmpty() || b.isEmpty()) return false
        return a.contains(b) || b.contains(a)
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun get(url: String): String? {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 6000
        c.readTimeout = 6000
        c.setRequestProperty("User-Agent", "MinimalPlayer/1.0 (Android)")
        return try {
            if (c.responseCode in 200..299) c.inputStream.bufferedReader().use { it.readText() } else null
        } finally {
            c.disconnect()
        }
    }
}
