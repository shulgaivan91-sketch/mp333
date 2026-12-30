package com.example.minimalplayer.art

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.example.minimalplayer.util.TrackMeta
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Поиск обложки в интернете, если в файле её нет.
 * Источники без ключей: iTunes Search API, затем Deezer.
 * Найденное кладётся в filesDir/covers, ненайденное запоминается, чтобы не дёргать сеть повторно.
 */
object CoverRepo {
    private val missMem = HashSet<String>()
    private val queue = Mutex()

    /** Для списков: по одной песне с паузой, иначе сервисы блокируют за частые запросы. */
    suspend fun findSlowly(ctx: Context, title: String, artist: String): Bitmap? = queue.withLock {
        val k = key(title, artist)
        if (synchronized(missMem) { k in missMem } || missFile(ctx, k).exists()) return@withLock null
        val bmp = find(ctx, title, artist)
        delay(2500)
        bmp
    }

    private fun key(title: String, artist: String): String {
        val (t, a) = TrackMeta.clean(title, artist)
        return ("$a|$t").lowercase().hashCode().toUInt().toString(16)
    }

    private fun dir(ctx: Context) = File(ctx.filesDir, "covers").also { it.mkdirs() }
    private fun file(ctx: Context, k: String) = File(dir(ctx), "$k.jpg")
    private fun missFile(ctx: Context, k: String) = File(dir(ctx), "$k.miss")

    /** Только из кэша, без сети (для списков). */
    fun cached(ctx: Context, title: String, artist: String): Bitmap? {
        val f = file(ctx, key(title, artist))
        return if (f.exists()) runCatching { BitmapFactory.decodeFile(f.absolutePath) }.getOrNull() else null
    }

    fun forget(ctx: Context, title: String, artist: String) {
        val k = key(title, artist)
        runCatching { file(ctx, k).delete(); missFile(ctx, k).delete() }
        synchronized(missMem) { missMem.remove(k) }
    }

    suspend fun find(ctx: Context, title: String, artist: String): Bitmap? = withContext(Dispatchers.IO) {
        if (title.isBlank()) return@withContext null
        val k = key(title, artist)
        cached(ctx, title, artist)?.let { return@withContext it }
        if (synchronized(missMem) { k in missMem }) return@withContext null
        val mf = missFile(ctx, k)
        // «не найдено» помним неделю
        if (mf.exists() && System.currentTimeMillis() - mf.lastModified() < 7L * 24 * 3600 * 1000) return@withContext null

        val (t, a) = TrackMeta.clean(title, artist)
        if (t.isBlank()) return@withContext null
        val first = runCatching { itunes(t, a) }
        val second = if (first.getOrNull() == null) runCatching { deezer(t, a) } else null
        val url = first.getOrNull() ?: second?.getOrNull()
        // отказ или сбой любого сервиса — не повод запоминать «не найдено»
        val answered = first.isSuccess && second?.isSuccess != false
        val bytes = url?.let { runCatching { download(it) }.getOrNull() }
        val bmp = bytes?.let { runCatching { BitmapFactory.decodeByteArray(it, 0, it.size) }.getOrNull() }
        if (bmp != null) {
            runCatching { file(ctx, k).writeBytes(bytes) }
        } else if (url == null && answered) {
            // сервисы ответили, но такой песни не знают
            synchronized(missMem) { missMem.add(k) }
            runCatching { mf.writeText("1") }
        }
        bmp
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun get(url: String): String? {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 7000
        c.readTimeout = 7000
        c.setRequestProperty("User-Agent", "MinimalPlayer/1.0 (Android)")
        return try {
            if (c.responseCode !in 200..299) throw java.io.IOException("HTTP ${c.responseCode}")
            c.inputStream.bufferedReader().use { it.readText() }
        } finally {
            c.disconnect()
        }
    }

    private fun similar(x: String, y: String): Boolean {
        val a = x.lowercase().filter { it.isLetterOrDigit() }
        val b = y.lowercase().filter { it.isLetterOrDigit() }
        if (a.isEmpty() || b.isEmpty()) return false
        return a.contains(b) || b.contains(a)
    }

    private fun itunes(t: String, a: String): String? {
        val term = enc(listOf(a, t).filter { it.isNotBlank() }.joinToString(" "))
        val json = get("https://itunes.apple.com/search?term=$term&entity=song&limit=8") ?: return null
        val arr = JSONObject(json).optJSONArray("results") ?: return null
        var fallback: String? = null
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val art = o.optString("artworkUrl100").takeIf { it.isNotBlank() } ?: continue
            val big = art.replace("100x100bb", "600x600bb")
            val okTitle = similar(o.optString("trackName"), t)
            val okArtist = a.isBlank() || similar(o.optString("artistName"), a)
            if (okTitle && okArtist) return big
            if (fallback == null && okArtist && a.isNotBlank()) fallback = big
        }
        return fallback
    }

    private fun deezer(t: String, a: String): String? {
        val q = if (a.isNotBlank()) "artist:\"$a\" track:\"$t\"" else t
        val json = get("https://api.deezer.com/search?q=${enc(q)}&limit=5") ?: return null
        val root = JSONObject(json)
        if (root.has("error")) throw java.io.IOException("Deezer отказал в запросе")
        val arr = root.optJSONArray("data") ?: return null
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val album = o.optJSONObject("album") ?: continue
            val cover = album.optString("cover_xl").ifBlank { album.optString("cover_big") }
            if (cover.isNotBlank() && similar(o.optString("title"), t)) return cover
        }
        return null
    }

    private fun download(url: String): ByteArray? {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 8000
        c.readTimeout = 10000
        c.instanceFollowRedirects = true
        return try {
            if (c.responseCode in 200..299) c.inputStream.use { it.readBytes() } else null
        } finally {
            c.disconnect()
        }
    }
}
