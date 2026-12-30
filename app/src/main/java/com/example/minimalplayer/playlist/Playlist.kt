package com.example.minimalplayer.playlist

import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

const val EXTRA_STREAM_URL = "stream_url"
const val EXTRA_MEDIA_URI = "media_uri"

data class PlaylistChannel(
    val id: String,
    val name: String,
    val streamUrl: String,
    val logoUrl: String? = null,
    val group: String? = null,
    val tvgId: String? = null,
    val isRadio: Boolean = false,
    val isFavorite: Boolean = false
)

object M3uPlaylistParser {
    private val attrRegex = Regex("""([a-zA-Z0-9_-]+)\s*=\s*"([^"]*)"""")

    private class Meta(
        val tvgId: String?, val tvgName: String?, val logo: String?,
        val group: String?, val name: String
    )

    fun parse(stream: InputStream): List<PlaylistChannel> {
        val out = ArrayList<PlaylistChannel>()
        var meta: Meta? = null
        var extGroup: String? = null

        // строчный поток вместо readLines(): плейлисты бывают в десятки мегабайт
        stream.bufferedReader(StandardCharsets.UTF_8).use { reader ->
        for (raw in reader.lineSequence()) {
            val line = raw.removePrefix("\uFEFF").trim()
            if (line.isEmpty()) continue
            when {
                line.startsWith("#EXTINF:", ignoreCase = true) -> {
                    meta = parseExtInf(line)
                    extGroup = null
                }
                line.startsWith("#EXTGRP:", ignoreCase = true) ->
                    extGroup = line.substringAfter(":").trim().ifEmpty { null }
                line.startsWith("#") -> Unit
                else -> {
                    val m = meta ?: continue
                    val name = m.name.ifBlank { m.tvgName?.takeIf { it.isNotBlank() } ?: guessName(line) }
                    val group = m.group?.takeIf { it.isNotBlank() } ?: extGroup ?: "Без категории"
                    out += PlaylistChannel(
                        id = "${out.size}_${line.hashCode()}",
                        name = name,
                        streamUrl = line,
                        logoUrl = m.logo?.takeIf { it.isNotBlank() },
                        group = group,
                        tvgId = m.tvgId?.takeIf { it.isNotBlank() },
                        isRadio = group.contains("radio", ignoreCase = true) || group.contains("радио", ignoreCase = true)
                    )
                    meta = null
                }
            }
        }
        }
        return out
    }

    private fun parseExtInf(line: String): Meta {
        val body = line.substringAfter("#EXTINF:").trim()
        var inQuotes = false
        var comma = -1
        for (i in body.indices) {
            val c = body[i]
            if (c == '"') inQuotes = !inQuotes
            else if (c == ',' && !inQuotes) { comma = i; break }
        }
        val header = if (comma >= 0) body.substring(0, comma) else body
        val name = if (comma >= 0) body.substring(comma + 1).trim() else ""
        val attrs = attrRegex.findAll(header).associate { it.groupValues[1].lowercase() to it.groupValues[2] }
        return Meta(attrs["tvg-id"], attrs["tvg-name"], attrs["tvg-logo"], attrs["group-title"], name)
    }

    private fun guessName(url: String): String =
        url.substringBefore("?").substringAfterLast("/").trim().ifEmpty { "Неизвестный поток" }
}

class PlaylistRepository(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()
) {
    suspend fun fetch(url: String): Result<List<PlaylistChannel>> = withContext(Dispatchers.IO) {
        runCatching {
            val clean = url.trim()
            require(clean.isNotEmpty()) { "Пустая ссылка на плейлист" }
            val req = Request.Builder().url(clean).header("User-Agent", "MinimalPlayer/1.0 (Android)").build()
            val channels = client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) throw IOException("Ошибка загрузки плейлиста: HTTP ${resp.code}")
                M3uPlaylistParser.parse(resp.body!!.byteStream())
            }
            check(channels.isNotEmpty()) { "В плейлисте не найдено ни одного канала" }
            channels
        }
    }
}

fun PlaylistChannel.toMediaItem(): MediaItem {
    val b = MediaItem.Builder()
        .setMediaId(id)
        .setUri(streamUrl)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(name)
                .setArtist(group)
                .setArtworkUri(logoUrl?.let { Uri.parse(it) })
                .setExtras(Bundle().apply { putString(EXTRA_STREAM_URL, streamUrl) })
                .build()
        )
    if (streamUrl.contains(".m3u8", ignoreCase = true)) b.setMimeType(MimeTypes.APPLICATION_M3U8)
    return b.build()
}

fun Player.loadChannels(channels: List<PlaylistChannel>, startIndex: Int = 0) {
    if (channels.isEmpty()) return
    // в очередь кладём только окно вокруг выбранного канала: огромные списки не проходят через IPC
    val start = startIndex.coerceIn(0, channels.lastIndex)
    val from = (start - 25).coerceAtLeast(0)
    val to = (start + 26).coerceAtMost(channels.size)
    setMediaItems(channels.subList(from, to).map { it.toMediaItem() }, start - from, 0L)
    prepare()
    play()
}
