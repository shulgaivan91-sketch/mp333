package com.example.minimalplayer.music

import android.Manifest
import android.app.Application
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import com.example.minimalplayer.playlist.EXTRA_MEDIA_URI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class SortMode(val label: String) {
    NEWEST("Новейший"),
    NAME("А до Я"),
    DURATION("Самая длительная продолжительность"),
    SIZE("Самый большой размер")
}

data class LocalTrack(
    val id: Long,
    val uri: Uri,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    val sizeBytes: Long,
    val folder: String,
    val fileName: String,
    val dateAddedSec: Long
) {
    val folderName: String
        get() = folder.trim('/').substringAfterLast('/').ifBlank { "Корень" }
    val artistKey: String
        get() = artist.ifBlank { "Неизвестный исполнитель" }
}

data class LocalVideo(
    val id: Long,
    val uri: Uri,
    val title: String,
    val fileName: String,
    val mime: String,
    val durationMs: Long,
    val sizeBytes: Long,
    val width: Int,
    val height: Int,
    val folder: String,
    val dateAddedSec: Long
)

object MusicScanner {
    fun audioPermission(): String =
        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
        else Manifest.permission.READ_EXTERNAL_STORAGE

    fun videoPermission(): String =
        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_VIDEO
        else Manifest.permission.READ_EXTERNAL_STORAGE

    private fun has(context: Context, perm: String) =
        ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED

    fun hasAudioPermission(context: Context) = has(context, audioPermission())
    fun hasVideoPermission(context: Context) = has(context, videoPermission())

    /** Читает ВСЕ аудиофайлы, которые система уже проиндексировала (все папки телефона и карты памяти). */
    suspend fun scanAudio(context: Context): List<LocalTrack> = withContext(Dispatchers.IO) {
        val out = ArrayList<LocalTrack>()
        val proj = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.SIZE,
            MediaStore.Audio.Media.RELATIVE_PATH,
            MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.DATE_ADDED,
            MediaStore.Audio.Media.IS_RINGTONE,
            MediaStore.Audio.Media.IS_NOTIFICATION,
            MediaStore.Audio.Media.IS_ALARM
        )
        context.contentResolver.query(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, proj, null, null,
            MediaStore.Audio.Media.TITLE + " COLLATE NOCASE ASC"
        )?.use { c ->
            val iId = c.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            val iTitle = c.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
            val iArtist = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
            val iAlbum = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
            val iDur = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
            val iSize = c.getColumnIndexOrThrow(MediaStore.Audio.Media.SIZE)
            val iPath = c.getColumnIndexOrThrow(MediaStore.Audio.Media.RELATIVE_PATH)
            val iName = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
            val iDate = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_ADDED)
            val iRing = c.getColumnIndexOrThrow(MediaStore.Audio.Media.IS_RINGTONE)
            val iNotif = c.getColumnIndexOrThrow(MediaStore.Audio.Media.IS_NOTIFICATION)
            val iAlarm = c.getColumnIndexOrThrow(MediaStore.Audio.Media.IS_ALARM)
            while (c.moveToNext()) {
                if (c.getInt(iRing) != 0 || c.getInt(iNotif) != 0 || c.getInt(iAlarm) != 0) continue
                val dur = c.getLong(iDur)
                if (dur <= 0L) continue
                val id = c.getLong(iId)
                val name = c.getString(iName).orEmpty()
                val artist = c.getString(iArtist).orEmpty().takeUnless { it == "<unknown>" }.orEmpty()
                val album = c.getString(iAlbum).orEmpty().takeUnless { it == "<unknown>" }.orEmpty()
                out += LocalTrack(
                    id = id,
                    uri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id),
                    title = c.getString(iTitle)?.takeIf { it.isNotBlank() } ?: name.substringBeforeLast('.'),
                    artist = artist,
                    album = album,
                    durationMs = dur,
                    sizeBytes = c.getLong(iSize),
                    folder = c.getString(iPath).orEmpty(),
                    fileName = name,
                    dateAddedSec = c.getLong(iDate)
                )
            }
        }
        out
    }

    /** Все видео телефона (как в галерее). */
    suspend fun scanVideo(context: Context): List<LocalVideo> = withContext(Dispatchers.IO) {
        val out = ArrayList<LocalVideo>()
        val proj = arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.TITLE,
            MediaStore.Video.Media.MIME_TYPE,
            MediaStore.Video.Media.DURATION,
            MediaStore.Video.Media.SIZE,
            MediaStore.Video.Media.WIDTH,
            MediaStore.Video.Media.HEIGHT,
            MediaStore.Video.Media.RELATIVE_PATH,
            MediaStore.Video.Media.DATE_ADDED
        )
        context.contentResolver.query(
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI, proj, null, null,
            MediaStore.Video.Media.DATE_ADDED + " DESC"
        )?.use { c ->
            val iId = c.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
            val iName = c.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
            val iTitle = c.getColumnIndexOrThrow(MediaStore.Video.Media.TITLE)
            val iMime = c.getColumnIndexOrThrow(MediaStore.Video.Media.MIME_TYPE)
            val iDur = c.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)
            val iSize = c.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE)
            val iW = c.getColumnIndexOrThrow(MediaStore.Video.Media.WIDTH)
            val iH = c.getColumnIndexOrThrow(MediaStore.Video.Media.HEIGHT)
            val iPath = c.getColumnIndexOrThrow(MediaStore.Video.Media.RELATIVE_PATH)
            val iDate = c.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_ADDED)
            while (c.moveToNext()) {
                val id = c.getLong(iId)
                val name = c.getString(iName).orEmpty()
                out += LocalVideo(
                    id = id,
                    uri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id),
                    title = name.substringBeforeLast('.').ifBlank { c.getString(iTitle).orEmpty() },
                    fileName = name,
                    mime = c.getString(iMime) ?: "video/*",
                    durationMs = c.getLong(iDur),
                    sizeBytes = c.getLong(iSize),
                    width = c.getInt(iW),
                    height = c.getInt(iH),
                    folder = c.getString(iPath).orEmpty(),
                    dateAddedSec = c.getLong(iDate)
                )
            }
        }
        out
    }
}

class LibraryPrefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("library_prefs", Context.MODE_PRIVATE)

    var minDurationSec: Int
        get() = prefs.getInt("min_dur", 30)
        set(v) = prefs.edit().putInt("min_dur", v).apply()

    var minSizeMb: Int
        get() = prefs.getInt("min_size", 1)
        set(v) = prefs.edit().putInt("min_size", v).apply()

    var playWithOthers: Boolean
        get() = prefs.getBoolean("play_with_others", false)
        set(v) = prefs.edit().putBoolean("play_with_others", v).apply()

    var videoGrid: Boolean
        get() = prefs.getBoolean("video_grid", false)
        set(v) = prefs.edit().putBoolean("video_grid", v).apply()

    var songSort: SortMode
        get() = runCatching { SortMode.valueOf(prefs.getString("song_sort", "NAME").orEmpty()) }.getOrDefault(SortMode.NAME)
        set(v) = prefs.edit().putString("song_sort", v.name).apply()

    var videoSort: SortMode
        get() = runCatching { SortMode.valueOf(prefs.getString("video_sort", "NEWEST").orEmpty()) }.getOrDefault(SortMode.NEWEST)
        set(v) = prefs.edit().putString("video_sort", v.name).apply()

    var hidden: Set<Long>
        get() = readIds("hidden").toSet()
        set(v) = writeIds("hidden", v.toList())

    var liked: Set<Long>
        get() = readIds("liked").toSet()
        set(v) = writeIds("liked", v.toList())

    var recents: List<Long>
        get() = readIds("recents")
        set(v) = writeIds("recents", v)

    var plays: Map<Long, Int>
        get() = prefs.getString("plays", "").orEmpty().split(',').mapNotNull {
            val p = it.split(':')
            val id = p.getOrNull(0)?.toLongOrNull()
            val n = p.getOrNull(1)?.toIntOrNull()
            if (id != null && n != null) id to n else null
        }.toMap()
        set(v) = prefs.edit().putString("plays", v.entries.joinToString(",") { "${it.key}:${it.value}" }).apply()

    var eqPreset: String
        get() = prefs.getString("eq_preset", "Обычный").orEmpty()
        set(v) = prefs.edit().putString("eq_preset", v).apply()

    var skipSilence: Boolean
        get() = prefs.getBoolean("skip_silence", false)
        set(v) = prefs.edit().putBoolean("skip_silence", v).apply()

    var playTimeMs: Long
        get() = prefs.getLong("play_time", 0L)
        set(v) = prefs.edit().putLong("play_time", v).apply()

    /** Свои плейлисты: имя -> id песен. */
    var userPlaylists: Map<String, List<Long>>
        get() = prefs.getString("user_playlists", "").orEmpty().split('\n').mapNotNull {
            val i = it.indexOf('|')
            if (i <= 0) null else it.substring(0, i) to it.substring(i + 1).split(',').mapNotNull { x -> x.toLongOrNull() }
        }.toMap()
        set(v) = prefs.edit().putString("user_playlists", v.entries.joinToString("\n") { "${it.key.replace("\n", " ").replace("|", "/")}|${it.value.joinToString(",")}" }).apply()

    private fun readIds(key: String): List<Long> =
        prefs.getString(key, "").orEmpty().split(',').mapNotNull { it.toLongOrNull() }

    private fun writeIds(key: String, ids: List<Long>) {
        prefs.edit().putString(key, ids.joinToString(",")).apply()
    }
}

class MusicViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = LibraryPrefs(app)
    private val rawTracks = MutableStateFlow<List<LocalTrack>>(emptyList())
    private val rawVideos = MutableStateFlow<List<LocalVideo>>(emptyList())

    val minDurationSec = MutableStateFlow(prefs.minDurationSec)
    val minSizeMb = MutableStateFlow(prefs.minSizeMb)
    val playWithOthers = MutableStateFlow(prefs.playWithOthers)
    val videoGrid = MutableStateFlow(prefs.videoGrid)
    val songSort = MutableStateFlow(prefs.songSort)
    val videoSort = MutableStateFlow(prefs.videoSort)
    val hidden = MutableStateFlow(prefs.hidden)
    val liked = MutableStateFlow(prefs.liked)
    private val recents = MutableStateFlow(prefs.recents)
    private val plays = MutableStateFlow(prefs.plays)

    val skipSilence = MutableStateFlow(prefs.skipSilence)
    val eqPreset = MutableStateFlow(prefs.eqPreset)
    fun setEq(name: String) { prefs.eqPreset = name; eqPreset.value = name }
    val playTimeMs = MutableStateFlow(prefs.playTimeMs)
    val playlists = MutableStateFlow(prefs.userPlaylists)

    fun setSkipSilence(v: Boolean) { prefs.skipSilence = v; skipSilence.value = v }
    fun addPlayTime(ms: Long) { val n = playTimeMs.value + ms; prefs.playTimeMs = n; playTimeMs.value = n }
    fun createPlaylist(name: String) {
        val n = name.trim().replace("|", "/"); if (n.isBlank() || n in playlists.value) return
        val m = playlists.value + (n to emptyList()); prefs.userPlaylists = m; playlists.value = m
    }
    fun deletePlaylist(name: String) { val m = playlists.value - name; prefs.userPlaylists = m; playlists.value = m }
    fun addToPlaylist(name: String, id: Long) {
        val cur = playlists.value[name] ?: return
        if (id in cur) return
        val m = playlists.value + (name to cur + id); prefs.userPlaylists = m; playlists.value = m
    }
    fun removeFromPlaylist(name: String, id: Long) {
        val cur = playlists.value[name] ?: return
        val m = playlists.value + (name to cur - id); prefs.userPlaylists = m; playlists.value = m
    }

    val loading = MutableStateFlow(false)
    val audioGranted = MutableStateFlow(MusicScanner.hasAudioPermission(app))
    val videoGranted = MutableStateFlow(MusicScanner.hasVideoPermission(app))

    /** Музыка без скрытых и без «мелочи» (голосовые, нарезки), отсортированная. */
    val tracks: StateFlow<List<LocalTrack>> =
        combine(rawTracks, minDurationSec, minSizeMb, hidden, songSort) { list, d, s, h, sort ->
            val f = list.filter {
                it.id !in h && it.durationMs >= d * 1000L && it.sizeBytes >= s * 1_048_576L
            }
            when (sort) {
                SortMode.NEWEST -> f.sortedByDescending { it.dateAddedSec }
                SortMode.NAME -> f.sortedBy { it.title.lowercase() }
                SortMode.DURATION -> f.sortedByDescending { it.durationMs }
                SortMode.SIZE -> f.sortedByDescending { it.sizeBytes }
            }
        }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val hiddenTracks: StateFlow<List<LocalTrack>> =
        combine(rawTracks, hidden) { list, h -> list.filter { it.id in h } }
            .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** Сколько файлов не попало в список из-за фильтра по длительности/размеру. */
    val filteredOutCount: StateFlow<Int> =
        combine(rawTracks, tracks, hidden) { raw, shown, h -> raw.count { it.id !in h } - shown.size }
            .stateIn(viewModelScope, SharingStarted.Eagerly, 0)

    val videos: StateFlow<List<LocalVideo>> =
        combine(rawVideos, videoSort) { list, sort ->
            when (sort) {
                SortMode.NEWEST -> list.sortedByDescending { it.dateAddedSec }
                SortMode.NAME -> list.sortedBy { it.title.lowercase() }
                SortMode.DURATION -> list.sortedByDescending { it.durationMs }
                SortMode.SIZE -> list.sortedByDescending { it.sizeBytes }
            }
        }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val likedTracks: StateFlow<List<LocalTrack>> =
        combine(tracks, liked) { all, set -> all.filter { it.id in set } }
            .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val recentTracks: StateFlow<List<LocalTrack>> =
        combine(tracks, recents) { all, ids ->
            val byId = all.associateBy { it.id }
            ids.mapNotNull { byId[it] }
        }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val topTracks: StateFlow<List<LocalTrack>> =
        combine(tracks, plays) { all, p ->
            all.filter { (p[it.id] ?: 0) > 0 }.sortedByDescending { p[it.id] ?: 0 }.take(100)
        }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private var job: Job? = null
    private val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            refresh()
        }
    }

    init {
        val cr = app.contentResolver
        cr.registerContentObserver(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, true, observer)
        cr.registerContentObserver(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true, observer)
        refresh()
    }

    fun refresh() {
        val app = getApplication<Application>()
        audioGranted.value = MusicScanner.hasAudioPermission(app)
        videoGranted.value = MusicScanner.hasVideoPermission(app)
        job?.cancel()
        job = viewModelScope.launch {
            delay(300)
            loading.value = true
            try {
                if (audioGranted.value) rawTracks.value = MusicScanner.scanAudio(app)
                if (videoGranted.value) rawVideos.value = MusicScanner.scanVideo(app)
            } catch (e: Exception) {
                // оставляем прежние списки
            } finally {
                loading.value = false
            }
        }
    }

    fun setMinDuration(seconds: Int) { prefs.minDurationSec = seconds; minDurationSec.value = seconds }
    fun setMinSize(mb: Int) { prefs.minSizeMb = mb; minSizeMb.value = mb }
    fun setPlayWithOthers(v: Boolean) { prefs.playWithOthers = v; playWithOthers.value = v }
    fun setVideoGrid(v: Boolean) { prefs.videoGrid = v; videoGrid.value = v }
    fun setSongSort(m: SortMode) { prefs.songSort = m; songSort.value = m }
    fun setVideoSort(m: SortMode) { prefs.videoSort = m; videoSort.value = m }

    fun toggleLike(id: Long) {
        val n = if (id in liked.value) liked.value - id else liked.value + id
        prefs.liked = n
        liked.value = n
    }

    fun hide(id: Long) {
        val n = hidden.value + id
        prefs.hidden = n
        hidden.value = n
    }

    fun unhide(id: Long) {
        val n = hidden.value - id
        prefs.hidden = n
        hidden.value = n
    }

    fun recordPlay(id: Long) {
        val r = (listOf(id) + recents.value.filter { it != id }).take(100)
        prefs.recents = r
        recents.value = r
        val p = plays.value.toMutableMap()
        p[id] = (p[id] ?: 0) + 1
        prefs.plays = p
        plays.value = p
    }

    override fun onCleared() {
        getApplication<Application>().contentResolver.unregisterContentObserver(observer)
        super.onCleared()
    }
}

fun LocalTrack.toMediaItem(): MediaItem =
    MediaItem.Builder()
        .setMediaId("local:$id")
        .setUri(uri)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title)
                .setArtist(artist.ifBlank { null })
                .setAlbumTitle(album.ifBlank { null })
                .setExtras(Bundle().apply { putString(EXTRA_MEDIA_URI, uri.toString()) })
                .build()
        )
        .build()

fun LocalVideo.toMediaItem(): MediaItem =
    MediaItem.Builder()
        .setMediaId("video:$id")
        .setUri(uri)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title)
                .setExtras(Bundle().apply { putString(EXTRA_MEDIA_URI, uri.toString()) })
                .build()
        )
        .build()

fun Player.loadTracks(tracks: List<LocalTrack>, startIndex: Int) {
    if (tracks.isEmpty()) return
    val start = startIndex.coerceIn(0, tracks.lastIndex)
    setMediaItems(tracks.map { it.toMediaItem() }, start, 0L)
    prepare()
    play()
}

fun Player.loadVideos(videos: List<LocalVideo>, startIndex: Int) {
    if (videos.isEmpty()) return
    val start = startIndex.coerceIn(0, videos.lastIndex)
    setMediaItems(videos.map { it.toMediaItem() }, start, 0L)
    prepare()
    play()
}
