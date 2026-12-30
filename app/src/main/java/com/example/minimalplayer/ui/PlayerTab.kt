package com.example.minimalplayer.ui

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.Uri
import android.os.Bundle
import android.os.IBinder
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Velocity
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.media3.ui.compose.PlayerSurface
import com.example.minimalplayer.PlaybackService
import com.example.minimalplayer.ReconnectStatus
import com.example.minimalplayer.playlist.EXTRA_MEDIA_URI
import com.example.minimalplayer.playlist.EXTRA_STREAM_URL
import com.example.minimalplayer.recording.MediaStoreAudioExporter
import com.example.minimalplayer.recording.RecordingStatus
import com.example.minimalplayer.sleep.SleepTimerState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class PlayerUi(
    val hasMedia: Boolean = false,
    val title: String = "",
    val subtitle: String = "",
    val isPlaying: Boolean = false,
    val isLive: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val streamUrl: String = "",
    val canPrev: Boolean = false,
    val canNext: Boolean = false,
    val hasVideo: Boolean = false,
    val artworkUri: String? = null,
    val artworkData: ByteArray? = null,
    val mediaUri: String = "",
    val videoAspect: Float = 0f
)

private val NO_SLEEP: StateFlow<SleepTimerState> = MutableStateFlow<SleepTimerState>(SleepTimerState.Inactive)
private val NO_REC: StateFlow<RecordingStatus> = MutableStateFlow<RecordingStatus>(RecordingStatus.Idle)
private val NO_RECONNECT: StateFlow<ReconnectStatus> = MutableStateFlow<ReconnectStatus>(ReconnectStatus.Idle)
private val NO_CALL: StateFlow<Boolean> = MutableStateFlow(false)

fun readUi(p: Player): PlayerUi {
    val md = p.mediaMetadata
    val dur = p.duration
    return PlayerUi(
        hasMedia = p.currentMediaItem != null,
        title = (md.title ?: md.displayTitle ?: "").toString(),
        subtitle = (md.artist ?: md.albumTitle ?: "").toString(),
        isPlaying = p.isPlaying,
        isLive = p.isCurrentMediaItemLive || dur == C.TIME_UNSET,
        positionMs = p.currentPosition.coerceAtLeast(0L),
        durationMs = if (dur == C.TIME_UNSET) 0L else dur.coerceAtLeast(0L),
        streamUrl = md.extras?.getString(EXTRA_STREAM_URL).orEmpty(),
        canPrev = p.hasPreviousMediaItem(),
        canNext = p.hasNextMediaItem(),
        hasVideo = p.currentTracks.isTypeSelected(C.TRACK_TYPE_VIDEO),
        artworkUri = md.artworkUri?.toString(),
        artworkData = md.artworkData,
        mediaUri = md.extras?.getString(EXTRA_MEDIA_URI).orEmpty(),
        videoAspect = p.videoSize.let { if (it.width > 0 && it.height > 0) it.width * it.pixelWidthHeightRatio / it.height else 0f }
    )
}

@Composable
fun rememberMediaController(): State<MediaController?> {
    val context = LocalContext.current
    val state = remember { mutableStateOf<MediaController?>(null) }
    DisposableEffect(context) {
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val future = MediaController.Builder(context, token).buildAsync()
        future.addListener(
            { runCatching { state.value = future.get() } },
            ContextCompat.getMainExecutor(context)
        )
        onDispose {
            MediaController.releaseFuture(future)
            state.value = null
        }
    }
    return state
}

@Composable
fun rememberPlaybackService(): State<PlaybackService?> {
    val context = LocalContext.current
    val state = remember { mutableStateOf<PlaybackService?>(null) }
    DisposableEffect(context) {
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                state.value = (binder as? PlaybackService.ServiceBinder)?.getService()
            }
            override fun onServiceDisconnected(name: ComponentName?) {
                state.value = null
            }
        }
        val intent = Intent(context, PlaybackService::class.java)
        runCatching { context.startService(intent) }
        context.bindService(intent, conn, Context.BIND_AUTO_CREATE)
        onDispose {
            runCatching { context.unbindService(conn) }
            state.value = null
        }
    }
    return state
}

@Composable
fun rememberPlayerUi(player: Player?): State<PlayerUi> {
    val state = remember { mutableStateOf(PlayerUi()) }
    DisposableEffect(player) {
        if (player == null) {
            state.value = PlayerUi()
            onDispose { }
        } else {
            val l = object : Player.Listener {
                override fun onEvents(p: Player, events: Player.Events) {
                    state.value = readUi(p)
                }
            }
            player.addListener(l)
            state.value = readUi(player)
            onDispose { player.removeListener(l) }
        }
    }
    LaunchedEffect(player) {
        if (player == null) return@LaunchedEffect
        while (isActive) {
            state.value = readUi(player)
            delay(400)
        }
    }
    return state
}

fun Player.playSource(uri: String, title: String = "") {
    val b = MediaItem.Builder()
        .setUri(uri)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title.ifBlank { null })
                .setExtras(Bundle().apply { putString(EXTRA_STREAM_URL, uri) })
                .build()
        )
    if (uri.contains(".m3u8", ignoreCase = true)) b.setMimeType(MimeTypes.APPLICATION_M3U8)
    setMediaItem(b.build())
    prepare()
    play()
}

fun Player.togglePlay() {
    if (isPlaying) {
        pause()
    } else {
        if (playbackState == Player.STATE_IDLE) prepare()
        if (playbackState == Player.STATE_ENDED) seekToDefaultPosition()
        play()
    }
}

// ---------- форматирование ----------

fun formatTime(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    val h = s / 3600
    val m = (s % 3600) / 60
    val sec = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
}

fun formatCountdown(ms: Long): String = formatTime((ms + 999) / 1000 * 1000)
fun formatDuration(ms: Long): String = formatTime(ms)

fun formatSize(bytes: Long): String = when {
    bytes >= 1L shl 30 -> "%.2f ГБ".format(bytes / (1024.0 * 1024 * 1024))
    bytes >= 1L shl 20 -> "%.1f МБ".format(bytes / (1024.0 * 1024))
    bytes >= 1L shl 10 -> "%.0f КБ".format(bytes / 1024.0)
    else -> "$bytes Б"
}

fun formatClock(epochMs: Long): String = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(epochMs))
fun formatDateTime(epochMs: Long): String = SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault()).format(Date(epochMs))

// ---------- иконки, нарисованные вручную (без библиотеки иконок) ----------

@Composable
fun PlayPauseIcon(playing: Boolean, color: Color, modifier: Modifier = Modifier.size(32.dp)) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        if (playing) {
            val bw = w * 0.22f
            drawRoundRect(color, Offset(w * 0.22f, h * 0.18f), Size(bw, h * 0.64f), CornerRadius(bw * 0.3f, bw * 0.3f))
            drawRoundRect(color, Offset(w * 0.56f, h * 0.18f), Size(bw, h * 0.64f), CornerRadius(bw * 0.3f, bw * 0.3f))
        } else {
            val path = Path().apply {
                moveTo(w * 0.28f, h * 0.14f)
                lineTo(w * 0.86f, h * 0.5f)
                lineTo(w * 0.28f, h * 0.86f)
                close()
            }
            drawPath(path, color)
        }
    }
}

@Composable
fun SkipIcon(next: Boolean, color: Color, modifier: Modifier = Modifier.size(28.dp)) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val path = Path().apply {
            if (next) {
                moveTo(w * 0.12f, h * 0.2f); lineTo(w * 0.68f, h * 0.5f); lineTo(w * 0.12f, h * 0.8f)
            } else {
                moveTo(w * 0.88f, h * 0.2f); lineTo(w * 0.32f, h * 0.5f); lineTo(w * 0.88f, h * 0.8f)
            }
            close()
        }
        drawPath(path, color)
        val bx = if (next) w * 0.74f else w * 0.14f
        drawRoundRect(color, Offset(bx, h * 0.2f), Size(w * 0.12f, h * 0.6f), CornerRadius(w * 0.04f, w * 0.04f))
    }
}

// ---------- экран плеера ----------

/** Свайп влево — следующая песня или канал, вправо — предыдущая. */
internal fun Modifier.swipeTracks(player: Player?): Modifier = pointerInput(player) {
    var total = 0f
    detectHorizontalDragGestures(
        onDragStart = { total = 0f },
        onDragEnd = {
            val threshold = 70.dp.toPx()
            if (total < -threshold) player?.seekToNextMediaItem()
            else if (total > threshold) player?.seekToPreviousMediaItem()
        },
        onHorizontalDrag = { change, d -> change.consume(); total += d }
    )
}

@Composable
fun PlayerTab(
    player: Player?,
    ui: PlayerUi,
    art: ArtTheme,
    service: PlaybackService?,
    modifier: Modifier = Modifier,
    onOpenLibrary: () -> Unit = {},
    fullscreen: Boolean = false,
    onFullscreen: () -> Unit = {},
    extraMenu: List<Pair<String, () -> Unit>> = emptyList(),
    liked: Boolean = false,
    onLike: (() -> Unit)? = null,
    likeIsStar: Boolean = false,
    onEq: (() -> Unit)? = null,
    eqOn: Boolean = false,
    playMode: Int = 0,
    onPlayMode: (Int) -> Unit = {}
) {
    val accent = MaterialTheme.colorScheme.primary
    var showSleep by remember { mutableStateOf(false) }
    val ctx = LocalContext.current
    val uiPrefs = remember { ctx.getSharedPreferences("ui_state", Context.MODE_PRIVATE) }
    var showLyrics by remember { mutableStateOf(uiPrefs.getBoolean("lyrics_on", true)) }
    var showAddLyrics by remember { mutableStateOf(false) }
    var showQueue by remember { mutableStateOf(false) }
    var showSubs by remember { mutableStateOf(false) }
    var lyricsTick by remember { mutableIntStateOf(0) }
    val canLyrics = !ui.hasVideo && !ui.isLive && ui.title.isNotBlank()
    // текст ищется заранее, как только началась песня, — по нажатию он уже готов
    val lyricsState by produceState<LyricsState>(LyricsState.Off, canLyrics, ui.title, ui.subtitle, lyricsTick) {
        if (!canLyrics) { value = LyricsState.Off; return@produceState }
        value = LyricsState.Loading
        kotlinx.coroutines.delay(250) // не дёргаем сеть, если песни быстро листают
        value = when (val r = com.example.minimalplayer.lyrics.LyricsRepo.loadResult(ctx, ui.title, ui.subtitle, ui.durationMs)) {
            is com.example.minimalplayer.lyrics.LyricsRepo.Result.Found -> LyricsState.Found(r.lyrics)
            com.example.minimalplayer.lyrics.LyricsRepo.Result.NotFound -> LyricsState.NotFound
            com.example.minimalplayer.lyrics.LyricsRepo.Result.NoNetwork -> LyricsState.NoNetwork
        }
    }
    val retryLyrics: () -> Unit = {
        com.example.minimalplayer.lyrics.LyricsRepo.forgetMiss(ctx, ui.title, ui.subtitle)
        lyricsTick++
    }
    var lpos by remember { mutableLongStateOf(0L) }
    LaunchedEffect(showLyrics, player) {
        while (showLyrics) {
            lpos = player?.currentPosition ?: 0L
            kotlinx.coroutines.delay(100)
        }
    }
    val lrcPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            val raw = runCatching { ctx.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } }.getOrNull()
            if (raw != null) com.example.minimalplayer.lyrics.LyricsRepo.saveManual(ctx, ui.title, ui.subtitle, raw)
            lyricsTick++
        }
    }
    var dragging by remember { mutableStateOf(false) }
    var dragPos by remember { mutableFloatStateOf(0f) }

    val openLibrary by rememberUpdatedState(onOpenLibrary)
    val pullThreshold = with(LocalDensity.current) { 140.dp.toPx() }
    val pulled = remember { floatArrayOf(0f) }
    val pullConnection = remember(pullThreshold) {
        object : NestedScrollConnection {
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput) {
                    if (available.y > 0f && consumed.y == 0f) {
                        pulled[0] += available.y
                        if (pulled[0] > pullThreshold) {
                            pulled[0] = 0f
                            openLibrary()
                        }
                    } else if (available.y < 0f) {
                        pulled[0] = 0f
                    }
                }
                return Offset.Zero
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                pulled[0] = 0f
                return Velocity.Zero
            }
        }
    }

    Column(
        modifier
            .swipeTracks(player)
            .fillMaxSize()
            .padding(horizontal = 20.dp)
            .padding(top = 8.dp, bottom = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onOpenLibrary) {
                Text("▾  Свернуть", color = Color.White.copy(alpha = 0.85f), style = MaterialTheme.typography.labelLarge)
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
        if (ui.hasVideo && player != null) VideoBox(player, ui, fullscreen, onFullscreen, accent) { showSubs = true }
        else ArtworkCard(art, ui, lyricsOn = showLyrics && canLyrics && (lyricsState is LyricsState.Found || lyricsState is LyricsState.Loading)) {
            if (lyricsState is LyricsState.Loading) LyricsLoading(accent)
            else LyricsPanel(
                state = lyricsState, player = player, positionMs = lpos, accent = accent,
                onPickFile = { lrcPicker.launch(arrayOf("*/*")) },
                onRetry = {
                    com.example.minimalplayer.lyrics.LyricsRepo.clear(ctx, ui.title, ui.subtitle)
                    lyricsTick++
                }
            )
        }
        }

        Spacer(Modifier.height(18.dp))
        Text(
            ui.title.ifBlank { if (ui.hasMedia) "Без названия" else "Ничего не играет" },
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
            color = accent,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Start,
            modifier = Modifier.fillMaxWidth()
        )
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                ui.subtitle,
                style = MaterialTheme.typography.bodyLarge,
                color = Color.White.copy(alpha = 0.65f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (onLike != null) {
                Box(Modifier.size(44.dp).clip(CircleShape).clickable { onLike() }, contentAlignment = Alignment.Center) {
                    Text(
                        if (likeIsStar) (if (liked) "★" else "☆") else (if (liked) "♥" else "♡"),
                        color = when {
                            !liked -> Color.White.copy(alpha = 0.85f)
                            likeIsStar -> Color(0xFFFFC94A)
                            else -> Color(0xFFFF6B5E)
                        },
                        fontSize = 28.sp
                    )
                }
            }
            MoreMenu(extraMenu + listOfNotNull<Pair<String, () -> Unit>>(
                    if (ui.hasVideo) "Субтитры" to { showSubs = true } else null,
                    "Таймер сна" to { showSleep = true }
                ))
        }
        Spacer(Modifier.height(6.dp))

        if (ui.hasMedia && !ui.isLive && ui.durationMs > 0L) {
            val maxV = ui.durationMs.toFloat()
            Slider(
                value = (if (dragging) dragPos else ui.positionMs.toFloat()).coerceIn(0f, maxV),
                onValueChange = { dragging = true; dragPos = it },
                onValueChangeFinished = {
                    player?.seekTo(dragPos.toLong())
                    dragging = false
                },
                valueRange = 0f..maxV,
                colors = SliderDefaults.colors(
                    thumbColor = accent,
                    activeTrackColor = accent,
                    inactiveTrackColor = Color.White.copy(alpha = 0.2f)
                )
            )
            Row(Modifier.fillMaxWidth()) {
                Text(formatTime(if (dragging) dragPos.toLong() else ui.positionMs), color = Color.White.copy(alpha = 0.7f), style = MaterialTheme.typography.labelMedium)
                Spacer(Modifier.weight(1f))
                Text(formatDuration(ui.durationMs), color = Color.White.copy(alpha = 0.7f), style = MaterialTheme.typography.labelMedium)
            }
        } else if (ui.hasMedia) {
            Text("● В ЭФИРЕ", color = accent, style = MaterialTheme.typography.labelLarge)
        }

        Spacer(Modifier.height(10.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(20.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = { player?.seekToPreviousMediaItem() }, enabled = ui.canPrev, modifier = Modifier.size(52.dp)) {
                SkipIcon(next = false, color = Color.White.copy(alpha = if (ui.canPrev) 1f else 0.3f))
            }
            FilledIconButton(
                onClick = { player?.togglePlay() },
                modifier = Modifier.size(72.dp),
                colors = IconButtonDefaults.filledIconButtonColors(containerColor = accent, contentColor = Color.Black)
            ) {
                PlayPauseIcon(ui.isPlaying, Color.Black, Modifier.size(34.dp))
            }
            IconButton(onClick = { player?.seekToNextMediaItem() }, enabled = ui.canNext, modifier = Modifier.size(52.dp)) {
                SkipIcon(next = true, color = Color.White.copy(alpha = if (ui.canNext) 1f else 0.3f))
            }
        }

        Spacer(Modifier.height(18.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(46.dp).clip(CircleShape).clickable(enabled = onEq != null && !ui.hasVideo && !ui.isLive) { onEq?.invoke() },
                contentAlignment = Alignment.Center
            ) {
                if (onEq != null && !ui.hasVideo && !ui.isLive) Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    EqGlyph(Color.White.copy(alpha = 0.85f))
                    if (eqOn) Text("ON", color = accent, fontSize = 9.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                }
            }
            Spacer(Modifier.weight(1f))
            if (canLyrics) {
                val st = lyricsState
                val shown = showLyrics && st is LyricsState.Found
                val label = when (st) {
                    LyricsState.Loading, LyricsState.Off -> "Ищем текст…"
                    LyricsState.NotFound -> "Добавить текст"
                    LyricsState.NoNetwork -> "Нет сети · повторить"
                    is LyricsState.Found -> if (showLyrics) "Скрыть текст" else "Текст песни"
                }
                val bg by androidx.compose.animation.animateColorAsState(
                    if (shown) accent.copy(alpha = 0.28f) else Color.White.copy(alpha = 0.10f), label = "lyrBtn"
                )
                Row(
                    Modifier.clip(RoundedCornerShape(24.dp))
                        .background(bg)
                        .clickable {
                            when (st) {
                                LyricsState.NotFound -> showAddLyrics = true
                                LyricsState.NoNetwork -> retryLyrics()
                                else -> {
                                    showLyrics = !showLyrics
                                    uiPrefs.edit().putBoolean("lyrics_on", showLyrics).apply()
                                }
                            }
                        }
                        .animateContentSize()
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (st == LyricsState.Loading) {
                        androidx.compose.material3.CircularProgressIndicator(
                            color = accent, strokeWidth = 2.dp, modifier = Modifier.size(16.dp)
                        )
                    } else {
                        Text("❝", color = Color.White.copy(alpha = 0.85f), fontSize = 18.sp)
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(label, color = Color.White.copy(alpha = 0.9f), style = MaterialTheme.typography.titleSmall)
                    if (st is LyricsState.Found && !showLyrics) {
                        Spacer(Modifier.width(8.dp))
                        Box(Modifier.size(7.dp).clip(CircleShape).background(accent))
                    }
                }
            }
            Spacer(Modifier.weight(1f))
            Box(
                Modifier.size(46.dp).clip(CircleShape).clickable(enabled = ui.hasMedia && !ui.isLive) { showQueue = true },
                contentAlignment = Alignment.Center
            ) {
                if (ui.hasMedia && !ui.isLive) ListGlyph(Color.White.copy(alpha = 0.85f))
            }
        }

        Spacer(Modifier.height(14.dp))
        StatusBanners(service, player, ui.canNext)

    }

    if (showSubs) SubtitleSheet(player, ui, accent) { showSubs = false }
    if (showQueue) QueueSheet(player, ui, playMode, onPlayMode) { showQueue = false }

    if (showSleep) {
        androidx.compose.ui.window.Dialog(onDismissRequest = { showSleep = false }) {
            Surface(shape = RoundedCornerShape(28.dp), color = Color(0xF2241B22), contentColor = Color.White) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SleepTimerPanel(service)
                    TextButton(onClick = { showSleep = false }, modifier = Modifier.align(Alignment.End)) { Text("Закрыть") }
                }
            }
        }
    }
    if (showAddLyrics) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { showAddLyrics = false },
            title = { Text("Текст песни") },
            text = { Text("Выберите файл .lrc (с таймингами) или .txt с текстом либо повторите поиск в интернете.") },
            confirmButton = {
                TextButton(onClick = { showAddLyrics = false; lrcPicker.launch(arrayOf("*/*")) }) { Text("Выбрать файл") }
            },
            dismissButton = {
                TextButton(onClick = {
                    showAddLyrics = false
                    com.example.minimalplayer.lyrics.LyricsRepo.clear(ctx, ui.title, ui.subtitle)
                    retryLyrics()
                }) { Text("Искать снова") }
            }
        )
    }
}

@Composable
private fun ListGlyph(color: Color, modifier: Modifier = Modifier.size(22.dp)) {
    androidx.compose.foundation.Canvas(modifier) {
        listOf(0.22f, 0.5f, 0.78f).forEach { fy ->
            drawLine(
                color,
                androidx.compose.ui.geometry.Offset(size.width * 0.1f, size.height * fy),
                androidx.compose.ui.geometry.Offset(size.width * 0.9f, size.height * fy),
                strokeWidth = size.width * 0.1f,
                cap = androidx.compose.ui.graphics.StrokeCap.Round
            )
        }
    }
}

@Composable
private fun EqGlyph(color: Color, modifier: Modifier = Modifier.size(22.dp)) {
    androidx.compose.foundation.Canvas(modifier) {
        val w = size.width
        val h = size.height
        val xs = listOf(0.2f, 0.5f, 0.8f)
        val ks = listOf(0.65f, 0.3f, 0.55f)
        xs.forEachIndexed { i, fx ->
            val x = w * fx
            drawLine(
                color,
                androidx.compose.ui.geometry.Offset(x, h * 0.08f),
                androidx.compose.ui.geometry.Offset(x, h * 0.92f),
                strokeWidth = w * 0.09f,
                cap = androidx.compose.ui.graphics.StrokeCap.Round
            )
            drawCircle(color, radius = w * 0.13f, center = androidx.compose.ui.geometry.Offset(x, h * ks[i]))
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun VideoBox(player: Player, ui: PlayerUi, fullscreen: Boolean, onFullscreen: () -> Unit, accent: Color, onSubs: () -> Unit) {
    Box(
        Modifier
            .fillMaxWidth()
            .aspectRatio(16f / 9f)
            .clip(RoundedCornerShape(20.dp))
            .background(Color.Black),
        contentAlignment = Alignment.Center
    ) {
        if (!fullscreen) {
            val a = ui.videoAspect
            PlayerSurface(
                player = player,
                modifier = if (a > 0f) Modifier.aspectRatio(a) else Modifier.fillMaxSize()
            )
        }
        if (!fullscreen) SubtitleOverlay(player, ui.mediaUri, accent, fullscreen = false, modifier = Modifier.align(Alignment.BottomCenter).padding(end = 40.dp))
        CcBadge(onSubs, Modifier.align(Alignment.TopEnd).padding(10.dp))
        TextButton(onClick = onFullscreen, modifier = Modifier.align(Alignment.BottomEnd)) {
            Text("⛶", color = Color.White, fontSize = 22.sp)
        }
    }
}

@Composable
private fun ArtworkCard(art: ArtTheme, ui: PlayerUi, lyricsOn: Boolean = false, overlay: @Composable () -> Unit = {}) {
    val scale by animateFloatAsState(
        targetValue = if (ui.isPlaying || lyricsOn) 1f else 0.88f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessLow),
        label = "artScale"
    )
    val shape = RoundedCornerShape(28.dp)
    Box(
        Modifier
            .padding(vertical = 6.dp)
            .aspectRatio(1f, matchHeightConstraintsFirst = true)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .shadow(24.dp, shape, ambientColor = art.accent, spotColor = art.accent)
            .clip(shape)
            .background(Brush.linearGradient(listOf(art.accent.copy(alpha = 0.9f), art.primary))),
        contentAlignment = Alignment.Center
    ) {
        val bmp = art.bitmap
        if (bmp != null) {
            Image(bmp.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } else {
            Text("♪", color = Color.White.copy(alpha = 0.85f), fontSize = 110.sp)
        }
        val dim by animateFloatAsState(if (lyricsOn) 0.68f else 0f, label = "artDim")
        if (dim > 0.01f) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = dim)))
        if (lyricsOn) overlay()
    }
}

@Composable
private fun Glass(content: @Composable ColumnScope.() -> Unit) {
    Surface(
        color = Color.Black.copy(alpha = 0.32f),
        contentColor = Color.White,
        shape = RoundedCornerShape(20.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
    }
}

@Composable
private fun StatusBanners(service: PlaybackService?, player: Player?, canNext: Boolean) {
    val rc by (service?.reconnectStatus ?: NO_RECONNECT).collectAsState()
    val call by (service?.inCall ?: NO_CALL).collectAsState()
    val r = rc
    val title: String?
    val body: String?
    when {
        call -> { title = "Идёт звонок"; body = "Воспроизведение приостановлено" }
        r is ReconnectStatus.Reconnecting -> {
            title = "Подключаемся к каналу… (попытка ${r.attempt} из 4)"
            body = r.reason + "\nСледующая попытка через ${r.delayMs / 1000} с."
        }
        r is ReconnectStatus.Failed -> { title = "Канал сейчас недоступен"; body = r.message }
        else -> { title = null; body = null }
    }
    if (title != null) {
        Surface(
            color = Color(0xFF2B3A55).copy(alpha = 0.72f),
            contentColor = Color.White,
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp)
        ) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("ⓘ", fontSize = 20.sp, modifier = Modifier.padding(end = 8.dp))
                    Text(title, style = MaterialTheme.typography.titleSmall)
                }
                if (body != null) Text(body, style = MaterialTheme.typography.bodyMedium, color = Color.White.copy(alpha = 0.85f))
                if (r is ReconnectStatus.Failed && canNext) {
                    TextButton(onClick = { player?.seekToNextMediaItem() }) { Text("Другой канал ▸", color = Color(0xFFFFC857)) }
                }
            }
        }
    }
}

private fun displayName(ctx: Context, uri: Uri): String =
    runCatching {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull() ?: uri.lastPathSegment.orEmpty()

@Composable
private fun SourcePanel(player: Player?) {
    val context = LocalContext.current
    var url by rememberSaveable { mutableStateOf("") }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null && player != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            player.playSource(uri.toString(), displayName(context, uri))
        }
    }
    Glass {
        Text("Источник", style = MaterialTheme.typography.titleSmall)
        OutlinedTextField(
            value = url,
            onValueChange = { url = it },
            singleLine = true,
            label = { Text("Ссылка на поток или файл") },
            modifier = Modifier.fillMaxWidth()
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { if (url.isNotBlank()) player?.playSource(url.trim(), "") }, modifier = Modifier.weight(1f)) {
                Text("Играть")
            }
            OutlinedButton(onClick = { picker.launch(arrayOf("audio/*", "video/*")) }, modifier = Modifier.weight(1f)) {
                Text("Файл…")
            }
        }
    }
}

@Composable
private fun SleepTimerPanel(service: PlaybackService?) {
    val st by (service?.sleepTimer?.state ?: NO_SLEEP).collectAsState()
    val pad = PaddingValues(horizontal = 4.dp)
    Glass {
        Text("Таймер сна", style = MaterialTheme.typography.titleSmall)
        when (val s = st) {
            is SleepTimerState.Running -> {
                Text(
                    formatCountdown(s.remainingMs) + if (s.isFadingOut) "  · затухание…" else "",
                    style = MaterialTheme.typography.headlineSmall
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { service?.sleepTimer?.addMinutes(15) }, contentPadding = pad, modifier = Modifier.weight(1f)) { Text("+15 мин") }
                    OutlinedButton(onClick = { service?.sleepTimer?.cancelTimer() }, contentPadding = pad, modifier = Modifier.weight(1f)) { Text("Отмена") }
                }
            }
            SleepTimerState.Inactive -> {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(15, 30, 60).forEach { m ->
                        OutlinedButton(
                            onClick = { service?.sleepTimer?.startTimer(m * 60_000L) },
                            contentPadding = pad,
                            modifier = Modifier.weight(1f)
                        ) { Text("$m мин") }
                    }
                }
            }
        }
    }
}
