package com.example.minimalplayer.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.minimalplayer.db.ChannelEntity
import com.example.minimalplayer.db.PlayerDatabase
import com.example.minimalplayer.db.PlaylistEntity
import com.example.minimalplayer.epg.EpgProgramme
import com.example.minimalplayer.epg.EpgRepository
import com.example.minimalplayer.playlist.PlaylistChannel
import com.example.minimalplayer.playlist.PlaylistRepository
import com.example.minimalplayer.radio.RadioBrowser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

sealed interface LoadState {
    data object Idle : LoadState
    data object Loading : LoadState
    data class Error(val message: String) : LoadState
}

enum class SourceKind { AUTO, TV, RADIO }

data class SourcePreset(
    val label: String,
    val title: String,
    val kind: SourceKind,
    val m3uUrl: String? = null,
    val radioCountry: String? = null
) {
    val isRadioCatalog: Boolean get() = m3uUrl == null
    val key: String get() = m3uUrl ?: "radio-browser:${radioCountry ?: "ALL"}"
}

private const val IPTV = "https://iptv-org.github.io/iptv"

val SOURCE_PRESETS = listOf(
    SourcePreset("🇷🇺 ТВ · на русском", "ТВ · на русском", SourceKind.TV, "$IPTV/languages/rus.m3u"),
    SourcePreset("📻 Радио · Россия", "Радио · Россия", SourceKind.RADIO, null, "RU"),
    SourcePreset("📻 Радио · топ мира", "Радио · топ мира", SourceKind.RADIO, null, null),
    SourcePreset("⚽ ТВ · Спорт", "ТВ · Спорт", SourceKind.TV, "$IPTV/categories/sports.m3u"),
    SourcePreset("📺 ТВ · Россия", "ТВ · Россия", SourceKind.TV, "$IPTV/countries/ru.m3u"),
    SourcePreset("📰 ТВ · Новости", "ТВ · Новости", SourceKind.TV, "$IPTV/categories/news.m3u"),
    SourcePreset("🎵 ТВ · Музыка", "ТВ · Музыка", SourceKind.TV, "$IPTV/categories/music.m3u"),
    SourcePreset("🎬 ТВ · Кино", "ТВ · Кино", SourceKind.TV, "$IPTV/categories/movies.m3u"),
    SourcePreset("🌍 ТВ · все каналы", "ТВ · все каналы", SourceKind.TV, "$IPTV/index.m3u")
)

class PlayerViewModel(app: Application) : AndroidViewModel(app) {
    private val dao = PlayerDatabase.getInstance(app).dao()
    private val playlistRepo = PlaylistRepository()
    private val epgRepo = EpgRepository(dao)

    /** Все каналы из всех добавленных источников (радио и ТВ вместе, разделяются флагом isRadio). */
    val channels: StateFlow<List<PlaylistChannel>> = dao.observeAllChannels()
        .map { list -> list.map { it.toChannel() } }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val sources: StateFlow<List<PlaylistEntity>> = dao.observePlaylists()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val epg: StateFlow<Map<String, List<EpgProgramme>>> = epgRepo.observeGrouped()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    val loadState = MutableStateFlow<LoadState>(LoadState.Idle)

    init {
        viewModelScope.launch { epgRepo.cleanup() }
        val prefs = app.getSharedPreferences("app_state", android.content.Context.MODE_PRIVATE)
        if (!prefs.getBoolean("defaults_done", false)) {
            viewModelScope.launch {
                var ok = false
                loadState.value = LoadState.Loading
                for (p in listOf(SOURCE_PRESETS[0], SOURCE_PRESETS[2])) {
                    try { importPreset(p); ok = true } catch (e: Exception) { /* без интернета — повторим при следующем запуске */ }
                }
                loadState.value = LoadState.Idle
                if (ok) prefs.edit().putBoolean("defaults_done", true).apply()
            }
        }
    }

    /** Загружает готовый источник; возвращает список каналов, чтобы не скачивать тот же файл дважды. */
    private suspend fun importPreset(p: SourcePreset): List<PlaylistChannel>? {
        return if (p.m3uUrl != null) {
            val list = playlistRepo.fetch(p.m3uUrl).getOrThrow()
            save(p.m3uUrl, p.title, list, p.kind)
            list
        } else {
            val list = RadioBrowser.fetch(p.radioCountry).getOrThrow()
            save(p.key, p.title, list, SourceKind.RADIO)
            null
        }
    }

    /** Какой готовый источник грузится сейчас и какой не загрузился. */
    val busyPreset = androidx.compose.runtime.mutableStateOf<String?>(null)
    val failedPreset = androidx.compose.runtime.mutableStateOf<String?>(null)
    private val tvPrefs = app.getSharedPreferences("tv", android.content.Context.MODE_PRIVATE)
    val russianUrls = androidx.compose.runtime.mutableStateOf<Set<String>>(tvPrefs.getStringSet("rus", emptySet()).orEmpty())

    fun loadPreset(p: SourcePreset) {
        busyPreset.value = p.label
        failedPreset.value = null
        launchLoad {
            try {
                val loaded = importPreset(p)
                // список адресов русскоязычных каналов нужен для категории «На русском»:
                // берём уже скачанный плейлист, второй раз в сеть не ходим
                if (loaded != null && p.title == "ТВ · на русском") {
                    val urls = loaded.map { it.streamUrl }.toSet()
                    tvPrefs.edit().putStringSet("rus", urls).apply()
                    russianUrls.value = urls
                }
            } catch (e: Exception) {
                failedPreset.value = p.label
                throw e
            } finally {
                busyPreset.value = null
            }
        }
    }

    private fun launchLoad(block: suspend () -> Unit) {
        viewModelScope.launch {
            loadState.value = LoadState.Loading
            loadState.value = try {
                block()
                LoadState.Idle
            } catch (e: Exception) {
                LoadState.Error(e.localizedMessage ?: "Не удалось загрузить")
            }
        }
    }

    fun loadPlaylist(url: String, title: String? = null, kind: SourceKind = SourceKind.AUTO) {
        val clean = url.trim()
        launchLoad {
            val list = playlistRepo.fetch(clean).getOrThrow()
            val name = title?.takeIf { it.isNotBlank() } ?: clean.substringAfter("://").substringBefore('/')
            save(clean, name, list, kind)
        }
    }

    fun loadRadioCatalog(countryCode: String?, title: String) {
        launchLoad {
            val list = RadioBrowser.fetch(countryCode).getOrThrow()
            save("radio-browser:${countryCode ?: "ALL"}", title, list, SourceKind.RADIO)
        }
    }

    fun deleteSource(id: Long) {
        viewModelScope.launch { dao.deletePlaylist(id) }
    }

    fun toggleFavorite(channel: PlaylistChannel) {
        val id = channel.id.toLongOrNull() ?: return
        viewModelScope.launch { dao.setFavorite(id, !channel.isFavorite) }
    }

    private suspend fun save(url: String, title: String, list: List<PlaylistChannel>, kind: SourceKind) {
        val now = System.currentTimeMillis()
        val existing = dao.getPlaylistByUrl(url)
        val pid = if (existing != null) {
            dao.upsertPlaylist(existing.copy(title = title, updatedAtEpochMs = now))
            existing.id
        } else {
            dao.upsertPlaylist(PlaylistEntity(url = url, title = title, updatedAtEpochMs = now))
        }
        val force: Boolean? = when (kind) {
            SourceKind.TV -> false
            SourceKind.RADIO -> true
            SourceKind.AUTO -> null
        }
        dao.replaceChannels(pid, list.map {
            ChannelEntity(
                playlistId = pid, name = it.name, streamUrl = it.streamUrl, logoUrl = it.logoUrl,
                groupName = it.group, tvgId = it.tvgId, isRadio = force ?: it.isRadio
            )
        })
    }

    private fun ChannelEntity.toChannel() = PlaylistChannel(
        id = id.toString(), name = name, streamUrl = streamUrl, logoUrl = logoUrl,
        group = groupName, tvgId = tvgId, isRadio = isRadio, isFavorite = isFavorite
    )
}
