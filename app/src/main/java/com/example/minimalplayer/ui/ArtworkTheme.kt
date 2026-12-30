package com.example.minimalplayer.ui

import androidx.compose.ui.graphics.toArgb
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.palette.graphics.Palette
import com.example.minimalplayer.PlaybackService
import com.example.minimalplayer.audio.VIZ_BARS
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.sin

data class ArtTheme(
    val bitmap: Bitmap?,
    val primary: Color,
    val secondary: Color,
    val accent: Color
)

private val NO_VIZ: StateFlow<Boolean> = MutableStateFlow(false)

suspend fun loadArtwork(context: Context, uri: String?, data: ByteArray?, mediaUri: String? = null): Bitmap? =
    withContext(Dispatchers.IO) {
        var bmp: Bitmap? = null
        if (data != null && data.isNotEmpty()) bmp = runCatching { decodeScaled(data) }.getOrNull()
        if (bmp == null && !uri.isNullOrBlank()) bmp = runCatching { loadFromUri(context, uri) }.getOrNull()
        if (bmp == null && !mediaUri.isNullOrBlank()) {
            bmp = if ("/audio/" in mediaUri) embeddedArt(context, Uri.parse(mediaUri))
                else runCatching { context.contentResolver.loadThumbnail(Uri.parse(mediaUri), android.util.Size(512, 512), null) }.getOrNull()
        }
        bmp
    }

/**
 * Только обложка, записанная в самом файле песни.
 * loadThumbnail для аудио берёт любую картинку из той же папки — например, личные фото.
 */
internal fun embeddedArt(context: Context, uri: Uri): Bitmap? {
    val r = android.media.MediaMetadataRetriever()
    return try {
        r.setDataSource(context, uri)
        r.embeddedPicture?.let { decodeScaled(it) }
    } catch (e: Exception) {
        null
    } finally {
        runCatching { r.release() }
    }
}

private fun loadFromUri(context: Context, uri: String): Bitmap? {
    val u = Uri.parse(uri)
    val scheme = u.scheme?.lowercase()
    return if (scheme == "http" || scheme == "https") {
        val conn = (URL(uri).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8_000
            readTimeout = 8_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "MinimalPlayer/1.0 (Android)")
        }
        try {
            decodeScaled(conn.inputStream.use { it.readBytes() })
        } finally {
            conn.disconnect()
        }
    } else {
        context.contentResolver.openInputStream(u)?.use { decodeScaled(it.readBytes()) }
    }
}

private fun decodeScaled(bytes: ByteArray): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    var sample = 1
    while (bounds.outWidth / sample > 512 || bounds.outHeight / sample > 512) sample *= 2
    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
}

suspend fun themeFromBitmap(bmp: Bitmap): ArtTheme = withContext(Dispatchers.Default) {
    val p = Palette.from(bmp).maximumColorCount(16).generate()
    val dominant = p.getDominantColor(0xFF1B1B2F.toInt())
    val dark = p.getDarkVibrantColor(p.getDarkMutedColor(dominant))
    val mid = p.getMutedColor(dominant)
    val acc = p.getLightVibrantColor(p.getVibrantColor(p.getLightMutedColor(0xFFBB86FC.toInt())))

    var accent = Color(acc)
    if (accent.luminance() < 0.45f) accent = lerp(accent, Color.White, 0.4f)
    ArtTheme(
        bitmap = bmp,
        primary = lerp(Color(dark), Color.Black, 0.35f),
        secondary = lerp(Color(mid), Color.Black, 0.55f),
        accent = accent
    )
}

fun fallbackTheme(hasMedia: Boolean, title: String): ArtTheme {
    val hue = if (hasMedia && title.isNotBlank()) ((title.hashCode() and 0x7fffffff) % 360).toFloat() else 260f
    return ArtTheme(
        bitmap = null,
        primary = Color.hsv(hue, 0.60f, 0.36f),
        secondary = Color.hsv((hue + 40f) % 360f, 0.55f, 0.16f),
        accent = Color.hsv(hue, 0.45f, 1.0f)
    )
}

@Composable
fun rememberArtTheme(ui: PlayerUi): ArtTheme {
    val context = LocalContext.current.applicationContext
    val key = "${ui.title}|${ui.artworkUri}|${ui.artworkData?.size}|${ui.mediaUri}|${ui.hasMedia}"
    val state = produceState(initialValue = fallbackTheme(ui.hasMedia, ui.title), key) {
        val bmp = loadArtwork(context, ui.artworkUri, ui.artworkData, ui.mediaUri)
        value = if (bmp != null) themeFromBitmap(bmp) else fallbackTheme(ui.hasMedia, ui.title)
        // в файле нет обложки — ищем в интернете (только песни с телефона)
        if (bmp == null && ui.hasMedia && !ui.isLive && !ui.hasVideo && ui.title.isNotBlank()) {
            val web = com.example.minimalplayer.art.CoverRepo.find(context, ui.title, ui.subtitle)
            if (web != null) value = themeFromBitmap(web)
        }
    }
    return state.value
}

@Composable
fun DynamicBackground(art: ArtTheme, ui: PlayerUi, service: PlaybackService?) {
    val c1 by animateColorAsState(art.primary, tween(1100), label = "bg1")
    val c2 by animateColorAsState(art.secondary, tween(1100), label = "bg2")
    val accent by animateColorAsState(art.accent, tween(1100), label = "bgAccent")

    Box(
        Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(c1, c2, Color.Black)))
    ) {
        Crossfade(targetState = art.bitmap, animationSpec = tween(900), label = "bgArt") { bmp ->
            if (bmp != null) {
                val blurMod =
                    if (Build.VERSION.SDK_INT >= 31) Modifier.blur(60.dp, BlurredEdgeTreatment.Unbounded)
                    else Modifier
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize().then(blurMod).alpha(0.28f)
                )
            }
        }
        VisualizerBars(
            service = service,
            playing = ui.isPlaying,
            color = accent,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .fillMaxHeight(0.38f)
        )
    }
}

@Composable
fun VisualizerBars(service: PlaybackService?, playing: Boolean, color: Color, modifier: Modifier = Modifier) {
    val bars = VIZ_BARS * 3
    val smooth = remember { FloatArray(bars) }
    var frame by remember { mutableLongStateOf(0L) }
    val hasData by (service?.visualizer?.hasData ?: NO_VIZ).collectAsState()

    LaunchedEffect(playing) {
        if (playing) {
            while (true) withFrameNanos { frame = it }
        } else {
            repeat(60) { withFrameNanos { frame = it } }
        }
    }

    // ровно противоположный цвет по отношению к свету по кромкам
    val opposite = remember(color) {
        val hsv = FloatArray(3)
        android.graphics.Color.colorToHSV(color.toArgb(), hsv)
        hsv[0] = (hsv[0] + 180f) % 360f
        hsv[1] = hsv[1].coerceAtLeast(0.6f)
        hsv[2] = 1f
        Color(android.graphics.Color.HSVToColor(hsv))
    }

    Canvas(modifier) {
        val t = frame / 1_000_000_000f
        val real: FloatArray? = if (hasData) service?.visualizer?.levels else null
        val column = size.width / bars
        val width = column * 0.34f
        val middle = (bars - 1) / 2f
        for (i in 0 until bars) {
            // 0 в центре, 1 у краёв: басы прыгают посередине, дальше в обе стороны — частоты выше
            val away = kotlin.math.abs(i - middle) / middle
            val target = when {
                !playing -> 0f
                real != null && real.isNotEmpty() -> {
                    // берём только живую нижнюю часть спектра, верхняя почти всегда молчит
                    val pos = away * (real.size - 1) * 0.55f
                    val lo = pos.toInt()
                    val hi = minOf(lo + 1, real.size - 1)
                    val value = real[lo] + (real[hi] - real[lo]) * (pos - lo)
                    (value * (1f + away * 0.9f)).coerceAtMost(1f)
                }
                else -> (0.35f + 0.35f * sin(t * (1.5f + away * 4f) + i * 0.35f) +
                    0.2f * sin(t * (3.1f + away * 2f) + i)).coerceIn(0f, 1f) * (1f - away * 0.5f)
            }
            // соседние полоски чуть различаются, чтобы не двигались единой стеной
            val shaped = target * (0.82f + 0.18f * sin(t * 7f + i * 1.9f))
            smooth[i] += (shaped - smooth[i]) * (if (shaped > smooth[i]) 0.45f else 0.12f)
            val h = (smooth[i].coerceIn(0f, 1f) * size.height).coerceAtLeast(width)
            val top = Offset(i * column + (column - width) / 2f, size.height - h)
            drawRoundRect(
                brush = Brush.verticalGradient(
                    listOf(opposite.copy(alpha = 0.55f), opposite.copy(alpha = 0.95f)),
                    startY = size.height - h, endY = size.height
                ),
                topLeft = top,
                size = Size(width, h),
                cornerRadius = CornerRadius(width / 2f)
            )
        }
    }
}

/** Свет по левой и правой кромке экрана в такт басам. */
@Composable
fun BassGlow(service: PlaybackService?, playing: Boolean, color: Color, modifier: Modifier = Modifier) {
    val state = remember { FloatArray(2) } // [0] средний уровень баса, [1] яркость вспышки
    var frame by remember { mutableLongStateOf(0L) }
    val hasData by (service?.visualizer?.hasData ?: NO_VIZ).collectAsState()

    LaunchedEffect(playing) {
        if (playing) {
            while (true) withFrameNanos { frame = it }
        } else {
            repeat(45) { withFrameNanos { frame = it } }
        }
    }

    Canvas(modifier) {
        if (frame < 0L) return@Canvas
        val levels = if (hasData && playing) service?.visualizer?.levels else null
        val bass = if (levels != null && levels.size >= 4) (levels[0] + levels[1] + levels[2] + levels[3]) / 4f else 0f
        state[0] += (bass - state[0]) * 0.03f
        val hit = ((bass - state[0] * 0.85f) * 3f).coerceIn(0f, 1f)
        state[1] += (hit - state[1]) * (if (hit > state[1]) 0.55f else 0.10f)
        val e = state[1]
        if (e < 0.02f) return@Canvas
        val w = size.width * (0.08f + 0.16f * e)
        val glow = color.copy(alpha = 0.85f * e)
        drawRect(
            Brush.horizontalGradient(listOf(glow, Color.Transparent), startX = 0f, endX = w),
            size = Size(w, size.height)
        )
        drawRect(
            Brush.horizontalGradient(listOf(Color.Transparent, glow), startX = size.width - w, endX = size.width),
            topLeft = Offset(size.width - w, 0f),
            size = Size(w, size.height)
        )
    }
}
