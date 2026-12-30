package com.example.minimalplayer.epg

import android.util.Xml
import com.example.minimalplayer.db.EpgProgrammeEntity
import com.example.minimalplayer.db.PlayerDao
import com.example.minimalplayer.playlist.PlaylistChannel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.xmlpull.v1.XmlPullParser
import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.text.ParsePosition
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream

data class EpgProgramme(
    val channelId: String,
    val title: String,
    val startEpochMs: Long,
    val endEpochMs: Long,
    val category: String? = null,
    val description: String? = null
)

data class ChannelEpgNowNext(val current: EpgProgramme? = null, val next: EpgProgramme? = null)

object XmlTvParser {
    private val formats = listOf(
        SimpleDateFormat("yyyyMMddHHmmss Z", Locale.US),
        SimpleDateFormat("yyyyMMddHHmmssZ", Locale.US),
        SimpleDateFormat("yyyyMMddHHmmss", Locale.US)
    )

    @Synchronized
    fun parseTime(raw: String): Long? {
        val s = raw.trim()
        if (s.isEmpty()) return null
        for (f in formats) {
            val pos = ParsePosition(0)
            val d = f.parse(s, pos)
            if (d != null && pos.index > 0) return d.time
        }
        return null
    }

    fun parse(input: InputStream): Map<String, List<EpgProgramme>> {
        val grouped = HashMap<String, MutableList<EpgProgramme>>()
        val p = Xml.newPullParser().apply {
            setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            setInput(input, null)
        }
        var type = p.eventType
        while (type != XmlPullParser.END_DOCUMENT) {
            if (type == XmlPullParser.START_TAG && p.name == "programme") {
                readProgramme(p)?.let { grouped.getOrPut(it.channelId) { mutableListOf() } += it }
            }
            type = p.next()
        }
        return grouped.mapValues { (_, v) -> v.sortedBy { it.startEpochMs } }
    }

    private fun readProgramme(p: XmlPullParser): EpgProgramme? {
        val channel = p.getAttributeValue(null, "channel")?.trim().orEmpty()
        val start = parseTime(p.getAttributeValue(null, "start").orEmpty())
        val stop = parseTime(p.getAttributeValue(null, "stop").orEmpty())
        var title: String? = null
        var category: String? = null
        var desc: String? = null
        var depth = 1
        while (depth > 0) {
            when (p.next()) {
                XmlPullParser.START_TAG -> when (p.name) {
                    "title" -> { val t = p.nextText().trim(); if (title == null) title = t }
                    "category" -> { val t = p.nextText().trim(); if (category == null) category = t }
                    "desc" -> { val t = p.nextText().trim(); if (desc == null) desc = t }
                    else -> depth++
                }
                XmlPullParser.END_TAG -> depth--
                XmlPullParser.END_DOCUMENT -> return null
            }
        }
        val t = title?.takeIf { it.isNotBlank() } ?: return null
        if (start == null || channel.isEmpty()) return null
        return EpgProgramme(
            channelId = channel,
            title = t,
            startEpochMs = start,
            endEpochMs = stop ?: (start + 60 * 60_000L),
            category = category?.takeIf { it.isNotEmpty() },
            description = desc?.takeIf { it.isNotEmpty() }
        )
    }
}

fun resolveNowNext(
    tvgId: String?,
    byChannel: Map<String, List<EpgProgramme>>,
    nowMs: Long = System.currentTimeMillis()
): ChannelEpgNowNext {
    val key = tvgId?.trim()?.takeIf { it.isNotEmpty() } ?: return ChannelEpgNowNext()
    val list = byChannel[key].orEmpty()
    val current = list.firstOrNull { nowMs >= it.startEpochMs && nowMs < it.endEpochMs }
    val boundary = current?.endEpochMs ?: nowMs
    val next = list.firstOrNull { it.startEpochMs >= boundary && it != current }
    return ChannelEpgNowNext(current, next)
}

enum class SearchMatchKind { CHANNEL_NAME, CURRENT_PROGRAMME, UPCOMING_PROGRAMME }

data class ChannelSearchResult(
    val channel: PlaylistChannel,
    val programme: EpgProgramme?,
    val kind: SearchMatchKind
)

fun searchChannelsAndEpg(
    query: String,
    channels: List<PlaylistChannel>,
    byChannel: Map<String, List<EpgProgramme>>,
    nowMs: Long = System.currentTimeMillis()
): List<ChannelSearchResult> {
    val terms = query.trim().lowercase().split(Regex("""\s+""")).filter { it.isNotEmpty() }
    if (terms.isEmpty()) return emptyList()
    fun matches(vararg parts: String?): Boolean {
        val text = parts.filterNotNull().joinToString(" ").lowercase()
        return text.isNotBlank() && terms.all { text.contains(it) }
    }
    return channels.mapNotNull { ch ->
        val nn = resolveNowNext(ch.tvgId, byChannel, nowMs)
        if (matches(ch.name, ch.group)) {
            return@mapNotNull ChannelSearchResult(ch, nn.current ?: nn.next, SearchMatchKind.CHANNEL_NAME)
        }
        val key = ch.tvgId?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
        val hit = byChannel[key].orEmpty()
            .firstOrNull { it.endEpochMs >= nowMs && matches(it.title, it.category, it.description) }
            ?: return@mapNotNull null
        val kind = if (hit.startEpochMs <= nowMs) SearchMatchKind.CURRENT_PROGRAMME
        else SearchMatchKind.UPCOMING_PROGRAMME
        ChannelSearchResult(ch, hit, kind)
    }
}

class EpgRepository(
    private val dao: PlayerDao,
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()
) {
    fun observeGrouped(nowMs: Long = System.currentTimeMillis()): Flow<Map<String, List<EpgProgramme>>> =
        dao.observeEpg(nowMs - 60 * 60_000L)
            .map { list -> list.map { it.toDomain() }.groupBy { it.channelId } }
            .flowOn(Dispatchers.Default)

    suspend fun refreshFromUrl(url: String, retentionAfterEndMs: Long = 2 * 60 * 60_000L): Result<Int> =
        withContext(Dispatchers.IO) {
            runCatching {
                val clean = url.trim()
                require(clean.isNotEmpty()) { "Пустая ссылка на EPG" }
                val req = Request.Builder().url(clean).header("User-Agent", "MinimalPlayer/1.0 (Android)").build()
                val parsed = client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) throw IOException("Ошибка загрузки EPG: HTTP ${resp.code}")
                    openMaybeGzip(resp.body!!.byteStream()).use { XmlTvParser.parse(it) }
                }
                val cutoff = System.currentTimeMillis() - retentionAfterEndMs
                val entities = parsed.values.flatten().filter { it.endEpochMs >= cutoff }.map { it.toEntity() }
                dao.replaceEpg(parsed.keys.toList(), entities, cutoff)
                entities.size
            }
        }

    suspend fun cleanup(retentionAfterEndMs: Long = 2 * 60 * 60_000L): Int = withContext(Dispatchers.IO) {
        dao.deleteEpgBefore(System.currentTimeMillis() - retentionAfterEndMs)
    }

    private fun openMaybeGzip(raw: InputStream): InputStream {
        val buf = BufferedInputStream(raw, 64 * 1024)
        buf.mark(2)
        val b0 = buf.read()
        val b1 = buf.read()
        buf.reset()
        return if (b0 == 0x1F && b1 == 0x8B) GZIPInputStream(buf, 64 * 1024) else buf
    }

    private fun EpgProgrammeEntity.toDomain() =
        EpgProgramme(channelId, title, startEpochMs, endEpochMs, category, description)

    private fun EpgProgramme.toEntity() =
        EpgProgrammeEntity(
            channelId = channelId, title = title, startEpochMs = startEpochMs,
            endEpochMs = endEpochMs, category = category, description = description
        )
}
