package com.example.minimalplayer.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.compose.PlayerSurface
import com.example.minimalplayer.audio.VolumeController
import androidx.media3.ui.compose.SURFACE_TYPE_TEXTURE_VIEW
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

private data class VideoInfo(
    val name: String = "", val size: Long = 0L, val addedSec: Long = 0L,
    val width: Int = 0, val height: Int = 0, val folder: String = "", val mime: String = ""
)

private fun queryInfo(context: Context, uri: Uri): VideoInfo = runCatching {
    val cols = arrayOf(
        MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_ADDED,
        MediaStore.MediaColumns.WIDTH, MediaStore.MediaColumns.HEIGHT,
        MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.MIME_TYPE
    )
    context.contentResolver.query(uri, cols, null, null, null)?.use { c ->
        if (!c.moveToFirst()) null else VideoInfo(
            c.getString(0).orEmpty(), c.getLong(1), c.getLong(2), c.getInt(3), c.getInt(4),
            c.getString(5).orEmpty(), c.getString(6).orEmpty()
        )
    }
}.getOrNull() ?: VideoInfo()

private const val ICON_SHARE = "M15 5.5 L18 3.5 L21 5.5 M6 12 C6 10.6 4.9 9.5 3.5 9.5 M8 11 L16 6.5 M8 13 L16 17.5 M5.5 9.5 C7 9.5 8 10.6 8 12 C8 13.4 7 14.5 5.5 14.5 C4 14.5 3 13.4 3 12 C3 10.6 4 9.5 5.5 9.5 Z M18.5 3 C20 3 21 4.1 21 5.5 C21 6.9 20 8 18.5 8 C17 8 16 6.9 16 5.5 C16 4.1 17 3 18.5 3 Z M18.5 16 C20 16 21 17.1 21 18.5 C21 19.9 20 21 18.5 21 C17 21 16 19.9 16 18.5 C16 17.1 17 16 18.5 16 Z"
private const val ICON_INFO = "M12 3 C17 3 21 7 21 12 C21 17 17 21 12 21 C7 21 3 17 3 12 C3 7 7 3 12 3 Z M12 11 V17 M12 7.5 V7.6"
private const val ICON_BACK = "M20 12 H4 M10 6 L4 12 L10 18"
private const val ICON_SOUND = "M4 9 H7 L12 5 V19 L7 15 H4 Z M16 9 C17.5 10.5 17.5 13.5 16 15 M18.5 6.5 C21.5 9.5 21.5 14.5 18.5 17.5"
private const val ICON_MUTE = "M4 9 H7 L12 5 V19 L7 15 H4 Z M16 9 L22 15 M22 9 L16 15"
private const val ICON_ROTATE = "M5 12 C5 8 8 5 12 5 C15 5 17 6.5 18.5 9 M19 4 V9 H14 M19 12 C19 16 16 19 12 19 C9 19 7 17.5 5.5 15 M5 20 V15 H10"

@Composable
private fun LineIcon(data: String, modifier: Modifier = Modifier.size(24.dp)) {
    val path = remember(data) { PathParser().parsePathString(data).toPath() }
    Canvas(modifier) {
        val k = size.minDimension / 24f
        drawContext.transform.scale(k, k, Offset.Zero)
        drawPath(path, Color.White, style = Stroke(1.8f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawContext.transform.scale(1f / k, 1f / k, Offset.Zero)
    }
}

@Composable
private fun RoundButton(icon: String, onClick: () -> Unit) {
    Box(
        Modifier.size(52.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.14f)).clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) { LineIcon(icon) }
}

/** Просмотр своего видео, как в галерее: тап прячет кнопки, свайп листает, свайп вниз сворачивает. */
@OptIn(UnstableApi::class)
@Composable
fun VideoViewer(player: Player, ui: PlayerUi, onClose: () -> Unit, volume: VolumeController? = null) {
    val context = LocalContext.current
    val view = LocalView.current
    val activity = context as? android.app.Activity
    var controls by remember { mutableStateOf(true) }
    var showInfo by remember { mutableStateOf(false) }
    var speed by remember { mutableFloatStateOf(1f) }
    var muted by remember { mutableStateOf(false) }
    var landscape by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf(VideoInfo()) }
    LaunchedEffect(ui.mediaUri) {
        info = withContext(Dispatchers.IO) { queryInfo(context, Uri.parse(ui.mediaUri)) }
    }

    val insets = activity?.window?.let { androidx.core.view.WindowCompat.getInsetsController(it, view) }
    LaunchedEffect(controls) {
        val bars = androidx.core.view.WindowInsetsCompat.Type.systemBars()
        if (controls) insets?.show(bars) else insets?.hide(bars)
    }
    DisposableEffect(Unit) {
        onDispose {
            // чтобы музыка после видео не играла ускоренно или без звука
            player.setPlaybackSpeed(1f)
            if (volume != null) volume.setMuted(false) else player.volume = 1f
            insets?.show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            activity?.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }
    BackHandler(onBack = onClose)

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(Unit) { detectTapGestures { controls = !controls } }
            .pointerInput(player) {
                var total = 0f
                detectHorizontalDragGestures(
                    onDragStart = { total = 0f },
                    onDragEnd = {
                        val t = 70.dp.toPx()
                        if (total < -t) { player.seekToNextMediaItem(); player.play() }
                        else if (total > t) { player.seekToPreviousMediaItem(); player.play() }
                    },
                    onHorizontalDrag = { change, d -> change.consume(); total += d }
                )
            }
            .pointerInput(Unit) {
                var total = 0f
                detectVerticalDragGestures(
                    onDragStart = { total = 0f },
                    onDragEnd = { if (total > 120.dp.toPx()) onClose() },
                    onVerticalDrag = { change, d -> change.consume(); total += d }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        val a = ui.videoAspect
        PlayerSurface(player = player, modifier = if (a > 0f) Modifier.aspectRatio(a) else Modifier.fillMaxSize())
        SubtitleOverlay(
            player, ui.mediaUri, MaterialTheme.colorScheme.primary, fullscreen = true,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = if (controls) 150.dp else 0.dp)
        )

        if (controls) {
            Row(
                Modifier.align(Alignment.TopStart).fillMaxWidth().background(Color.Black.copy(alpha = 0.4f))
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                    .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                RoundButton(ICON_BACK, onClose)
                Column(Modifier.weight(1f).padding(start = 14.dp)) {
                    val ms = info.addedSec * 1000
                    val day = when {
                        ms == 0L -> ""
                        DateUtils.isToday(ms) -> "Сегодня"
                        DateUtils.isToday(ms + DateUtils.DAY_IN_MILLIS) -> "Вчера"
                        else -> SimpleDateFormat("d MMMM yyyy", Locale("ru")).format(Date(ms))
                    }
                    Text(day, color = Color.White, fontSize = 19.sp)
                    if (ms > 0L) Text(
                        SimpleDateFormat("HH:mm", Locale("ru")).format(Date(ms)),
                        color = Color.White.copy(alpha = 0.6f), fontSize = 13.sp
                    )
                }
                RoundButton(ICON_ROTATE) {
                    landscape = !landscape
                    activity?.requestedOrientation =
                        if (landscape) android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                        else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                }
            }

            Column(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color.Black.copy(alpha = 0.4f))
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                    .padding(horizontal = 16.dp, vertical = 8.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = {
                        // ролик кончился — играем его заново, а не следующий
                        if (!ui.isPlaying && ui.durationMs > 0 && ui.positionMs >= ui.durationMs - 300) {
                            player.seekTo(0); player.play()
                        } else player.togglePlay()
                    }) { PlayPauseIcon(ui.isPlaying, Color.White, Modifier.size(28.dp)) }
                    Text(
                        "${formatTime(ui.positionMs)} / ${formatTime(ui.durationMs)}",
                        color = Color.White, fontSize = 14.sp, modifier = Modifier.weight(1f).padding(start = 8.dp)
                    )
                    TextButton(onClick = {
                        speed = when (speed) { 1f -> 1.5f; 1.5f -> 2f; 2f -> 0.5f; else -> 1f }
                        player.setPlaybackSpeed(speed)
                    }) { Text(if (speed == 1f) "Скорость" else "${speed}×", color = Color.White) }
                    IconButton(onClick = {
                        muted = !muted
                        // громкостью владеет VolumeController плеера, иначе затрутся приглушение и таймер сна
                        if (volume != null) volume.setMuted(muted) else player.volume = if (muted) 0f else 1f
                    }) {
                        LineIcon(if (muted) ICON_MUTE else ICON_SOUND)
                    }
                }
                if (ui.durationMs > 0L) Slider(
                    value = (ui.positionMs.toFloat() / ui.durationMs).coerceIn(0f, 1f),
                    onValueChange = { player.seekTo((it * ui.durationMs).toLong()) },
                    colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = Color.White)
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    RoundButton(ICON_SHARE) {
                        player.pause()
                        val send = Intent(Intent.ACTION_SEND)
                            .setType(info.mime.ifBlank { "video/*" })
                            .putExtra(Intent.EXTRA_STREAM, Uri.parse(ui.mediaUri))
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        runCatching { context.startActivity(Intent.createChooser(send, "Переслать")) }
                    }
                    RoundButton(ICON_INFO) { showInfo = true }
                }
            }
        }
    }

    if (showInfo) AlertDialog(
        onDismissRequest = { showInfo = false },
        confirmButton = { TextButton(onClick = { showInfo = false }) { Text("Закрыть") } },
        title = { Text("Информация о файле") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Имя: ${info.name}")
                Text("Папка: ${info.folder}")
                Text("Размер: ${Formatter.formatFileSize(context, info.size)}")
                if (info.width > 0) Text("Разрешение: ${info.width} × ${info.height}")
                Text("Длительность: ${formatTime(ui.durationMs)}")
                if (info.addedSec > 0) Text(
                    "Добавлен: " + SimpleDateFormat("d MMMM yyyy, HH:mm", Locale("ru")).format(Date(info.addedSec * 1000))
                )
            }
        }
    )
}

/** Маленькое окно видео или ТВ поверх приложения: можно двигать, развернуть или закрыть. */
@OptIn(UnstableApi::class)
@Composable
fun FloatingVideo(player: Player, ui: PlayerUi, onExpand: () -> Unit, onClose: () -> Unit, modifier: Modifier = Modifier) {
    var offset by remember { mutableStateOf(Offset.Zero) }
    var parent by remember { mutableStateOf(IntSize.Zero) }
    var box by remember { mutableStateOf(IntSize.Zero) }
    val a = if (ui.videoAspect > 0f) ui.videoAspect else 16f / 9f
    val w = if (a < 1f) 130.dp else 220.dp
    Box(Modifier.fillMaxSize().onSizeChanged { parent = it }) {
        Box(
            modifier
                .align(Alignment.BottomEnd)
                .padding(end = 12.dp, bottom = 160.dp)
                .offset { IntOffset(offset.x.roundToInt(), offset.y.roundToInt()) }
                .width(w)
                .aspectRatio(a)
                .onSizeChanged { box = it }
                .clip(RoundedCornerShape(14.dp))
                .background(Color.Black)
                .pointerInput(Unit) {
                    detectDragGestures { change, d ->
                        change.consume()
                        val maxLeft = (parent.width - box.width - 24.dp.toPx()).coerceAtLeast(0f)
                        val maxUp = (parent.height - box.height - 220.dp.toPx()).coerceAtLeast(0f)
                        offset = Offset(
                            (offset.x + d.x).coerceIn(-maxLeft, 0f),
                            (offset.y + d.y).coerceIn(-maxUp, 110.dp.toPx())
                        )
                    }
                }
                .clickable(onClick = onExpand)
        ) {
            PlayerSurface(player = player, modifier = Modifier.fillMaxSize(), surfaceType = SURFACE_TYPE_TEXTURE_VIEW)
            Box(
                Modifier.align(Alignment.TopStart).padding(4.dp).size(32.dp).clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.55f)).clickable(onClick = onExpand),
                contentAlignment = Alignment.Center
            ) { Text("⛶", color = Color.White, fontSize = 16.sp) }
            Box(
                Modifier.align(Alignment.TopEnd).padding(4.dp).size(32.dp).clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.55f)).clickable(onClick = onClose),
                contentAlignment = Alignment.Center
            ) { Text("✕", color = Color.White, fontSize = 16.sp) }
        }
    }
}
