package com.example.minimalplayer.lyrics

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class LrcWord(val startMs: Long, val endMs: Long, val text: String)
data class LrcLine(val timeMs: Long, val text: String, val words: List<LrcWord> = emptyList())
data class Lyrics(val lines: List<LrcLine>, val synced: Boolean)

object LyricsRepo {
    private val TS = Regex("""\[(\d{1,3}):(\d{2})(?:[.:](\d{1,3}))?]""")
    private val WORD = Regex("""<(\d{1,3}):(\d{2})\.(\d{1,3})>""")

    private fun time(m: MatchResult): Long =
        m.groupValues[1].toLong() * 60_000L + m.groupValues[2].toLong() * 1000L +
            m.groupValues[3].padEnd(3, '0').take(3).toLong()

    /** Строка расширенного LRC: <время>слово<время>слово<конец>. */
    private fun words(text: String): List<LrcWord> {
        val tags = WORD.findAll(text).toList()
        return (0 until tags.size - 1).mapNotNull { i ->
            val part = text.substring(tags[i].range.last + 1, tags[i + 1].range.first)
            if (part.isEmpty()) null else LrcWord(time(tags[i]), time(tags[i + 1]), part)
        }
    }

    private val TAG = Regex("""\[[a-zA-Z]+:.*]""")

    fun parse(raw: String): Lyrics? {
        val timed = ArrayList<LrcLine>()
        val plain = ArrayList<String>()
        for (line in raw.lines()) {
            val stamps = TS.findAll(line).toList()
            val text = TS.replace(line, "").trim()
            if (stamps.isEmpty()) {
                if (text.isNotEmpty() && !TAG.matches(text)) plain += text
                continue
            }
            for (m in stamps) {
                val min = m.groupValues[1].toLong()
                val sec = m.groupValues[2].toLong()
                val frac = m.groupValues[3]
                val ms = if (frac.isEmpty()) 0L else frac.padEnd(3, '0').take(3).toLong()
                val w = words(text)
                val shown = if (w.isEmpty()) WORD.replace(text, "").trim() else w.joinToString("") { it.text }
                timed += LrcLine(min * 60_000L + sec * 1000L + ms, shown, w)
            }
        }
        if (timed.isNotEmpty()) return Lyrics(timed.sortedBy { it.timeMs }, true)
        return if (plain.isEmpty()) null else Lyrics(plain.map { LrcLine(0L, it) }, false)
    }

    private fun clean(title: String, artist: String) = com.example.minimalplayer.util.TrackMeta.clean(title, artist)

    private fun cacheFile(context: Context, title: String, artist: String): File {
        val key = ("$title|$artist").lowercase().hashCode().toUInt().toString(16)
        return File(File(context.filesDir, "lyrics"), "$key.lrc")
    }

    fun clear(context: Context, title: String, artist: String) {
        runCatching { cacheFile(context, title, artist).delete() }
    }

    fun saveManual(context: Context, title: String, artist: String, raw: String): Lyrics? {
        val l = parse(raw) ?: return null
        runCatching {
            val f = cacheFile(context, title, artist)
            f.parentFile?.mkdirs()
            f.writeText(raw)
        }
        return l
    }

    sealed interface Result {
        data class Found(val lyrics: Lyrics) : Result
        data object NotFound : Result
        data object NoNetwork : Result
    }

    private val missMem = HashSet<String>()

    suspend fun load(context: Context, title: String, artist: String, durationMs: Long): Lyrics? =
        (loadResult(context, title, artist, durationMs) as? Result.Found)?.lyrics

    suspend fun loadResult(context: Context, title: String, artist: String, durationMs: Long): Result =
        withContext(Dispatchers.IO) {
            val f = cacheFile(context, title, artist)
            if (f.exists()) parse(runCatching { f.readText() }.getOrDefault(""))?.let { return@withContext Result.Found(it) }
            val key = f.name
            if (synchronized(missMem) { key in missMem }) return@withContext Result.NotFound
            val (t, a) = clean(title, artist)
            if (t.isBlank()) return@withContext Result.NotFound
            val raw = try {
                fetchOnline(t, a, durationMs / 1000)
            } catch (e: java.io.IOException) {
                return@withContext Result.NoNetwork
            } catch (e: Exception) {
                null
            }
            if (raw == null) {
                synchronized(missMem) { missMem.add(key) }
                return@withContext Result.NotFound
            }
            runCatching { f.parentFile?.mkdirs(); f.writeText(raw) }
            parse(raw)?.let { Result.Found(it) } ?: Result.NotFound
        }

    fun forgetMiss(context: Context, title: String, artist: String) {
        synchronized(missMem) { missMem.remove(cacheFile(context, title, artist).name) }
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun httpGet(url: String): String? {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 8000
        c.readTimeout = 8000
        c.setRequestProperty("User-Agent", "MinimalPlayer/1.0 (Android)")
        return try {
            if (c.responseCode in 200..299) c.inputStream.bufferedReader().use { it.readText() } else null
        } finally {
            c.disconnect()
        }
    }

    private fun pick(o: JSONObject): String? =
        o.optString("syncedLyrics").takeIf { it.isNotBlank() && it != "null" }
            ?: o.optString("plainLyrics").takeIf { it.isNotBlank() && it != "null" }

    /**
     * KuGou (по словам) → LRCLIB → LRCMux. Сбой одного источника не мешает остальным.
     * «Нет сети» — только если не ответил ни один из тех, что ничего не нашли.
     */
    private fun fetchOnline(title: String, artist: String, durSec: Long): String? {
        var failed: java.io.IOException? = null
        var answered = false
        var plain: String? = null
        val sources = listOf<() -> String?>(
            { KuGou.find(title, artist, durSec) },
            { lrclib("https://lrclib.net/api", title, artist, durSec) },
            { lrclib("https://api.lrcmux.dev/compat/lrclib/api", title, artist, durSec) }
        )
        for (source in sources) {
            try {
                val raw = source()
                answered = true
                if (raw != null) {
                    if (parse(raw)?.synced == true) return raw
                    if (plain == null) plain = raw
                }
            } catch (e: java.io.IOException) {
                failed = e
            } catch (e: Exception) {
                // источник ответил чем-то неожиданным — пробуем следующий
            }
        }
        if (plain == null && !answered) failed?.let { throw it }
        return plain
    }

    private fun lrclib(base: String, title: String, artist: String, durSec: Long): String? {
        if (artist.isNotBlank()) {
            val dur = if (durSec > 0) "&duration=$durSec" else ""
            httpGet("$base/get?track_name=${enc(title)}&artist_name=${enc(artist)}$dur")
                ?.let { runCatching { pick(JSONObject(it)) }.getOrNull() }?.let { return it }
        }
        val queries = buildList {
            if (artist.isNotBlank()) add("track_name=${enc(title)}&artist_name=${enc(artist)}")
            if (artist.isNotBlank()) add("q=${enc("$artist $title")}")
            add("q=${enc(title)}")
        }
        for (q in queries) {
            val arr = httpGet("$base/search?$q")?.let { runCatching { JSONArray(it) }.getOrNull() } ?: continue
            choose(arr, durSec)?.let { return it }
        }
        return null
    }

    private fun choose(arr: JSONArray, durSec: Long): String? {
        var best: JSONObject? = null
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val hasSync = o.optString("syncedLyrics").let { it.isNotBlank() && it != "null" }
            val close = durSec <= 0 || kotlin.math.abs(o.optDouble("duration", 0.0) - durSec) <= 6
            if (hasSync && close) { best = o; break }
            if (best == null && close && pick(o) != null) best = o
        }
        return best?.let { pick(it) }
    }
}
