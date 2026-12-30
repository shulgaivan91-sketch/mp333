package com.example.minimalplayer.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.minimalplayer.audio.EQ_CUSTOM
import com.example.minimalplayer.audio.EQ_FREQ_LABELS
import com.example.minimalplayer.audio.EQ_PRESETS
import com.example.minimalplayer.audio.EqPreset
import com.example.minimalplayer.audio.eqEnabled
import com.example.minimalplayer.audio.eqEncode
import com.example.minimalplayer.audio.eqPresetByName
import com.example.minimalplayer.music.MusicViewModel
import kotlin.math.roundToInt

private const val EQ_MAX_DB = 12f
private val EqAccent = Color(0xFFFF9A3C)
private val EqAccent2 = Color(0xFFFF5A6E)
private val EqBg = Color(0xFF1C1619)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EqSheet(music: MusicViewModel, onDismiss: () -> Unit) {
    val raw by music.eqPreset.collectAsState()
    val enabled = eqEnabled(raw)
    val preset = eqPresetByName(raw)
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    fun save(on: Boolean, p: EqPreset) = music.setEq(eqEncode(on, p))

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheet,
        containerColor = EqBg,
        contentColor = Color.White
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).navigationBarsPadding().padding(bottom = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Эквалайзер", fontSize = 24.sp, fontWeight = FontWeight.Bold)
                    Text(
                        if (enabled) preset.name else "Выключен",
                        color = if (enabled) EqAccent else Color.White.copy(alpha = 0.5f),
                        fontSize = 14.sp
                    )
                }
                Switch(
                    checked = enabled,
                    onCheckedChange = { save(it, preset) },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.White, checkedTrackColor = EqAccent,
                        uncheckedThumbColor = Color.White.copy(alpha = 0.7f), uncheckedTrackColor = Color.White.copy(alpha = 0.15f),
                        uncheckedBorderColor = Color.Transparent
                    )
                )
            }
            Spacer(Modifier.height(18.dp))

            // ---- панель с кривой и вертикальными ползунками ----
            val alpha by animateFloatAsState(if (enabled) 1f else 0.35f, label = "eqA")
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(280.dp)
                    .clip(RoundedCornerShape(24.dp))
                    .background(Color.White.copy(alpha = 0.04f))
                    .border(1.dp, Color.White.copy(alpha = 0.07f), RoundedCornerShape(24.dp))
                    .padding(horizontal = 8.dp, vertical = 14.dp)
            ) {
                Column(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        EqCurve(preset.gains, alpha, Modifier.fillMaxSize().padding(vertical = 12.dp))
                        Row(Modifier.fillMaxSize()) {
                            preset.gains.forEachIndexed { i, g ->
                                VerticalBandSlider(
                                    value = g,
                                    enabled = enabled,
                                    alpha = alpha,
                                    modifier = Modifier.weight(1f).fillMaxSize(),
                                    onChange = { v ->
                                        val ng = preset.gains.toMutableList().also { it[i] = (v * 2).roundToInt() / 2f }
                                        save(true, EqPreset(EQ_CUSTOM, ng))
                                    }
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(Modifier.fillMaxWidth()) {
                        preset.gains.forEachIndexed { i, g ->
                            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(
                                    (if (g > 0) "+" else "") + (if (g % 1f == 0f) g.toInt().toString() else "%.1f".format(g)),
                                    color = Color.White.copy(alpha = 0.9f * alpha), fontSize = 12.sp, fontWeight = FontWeight.SemiBold
                                )
                                Text(EQ_FREQ_LABELS[i], color = Color.White.copy(alpha = 0.45f), fontSize = 11.sp)
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
            Text("Стиль звука", color = Color.White.copy(alpha = 0.6f), fontSize = 13.sp)
            Spacer(Modifier.height(8.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(end = 8.dp)) {
                val list = EQ_PRESETS + (if (preset.name == EQ_CUSTOM) listOf(preset) else emptyList())
                items(list, key = { it.name }) { p ->
                    val sel = p.name == preset.name
                    val bg by animateColorAsState(if (sel) EqAccent else Color.White.copy(alpha = 0.08f), label = "chip")
                    Column(
                        Modifier
                            .clip(RoundedCornerShape(18.dp))
                            .background(bg)
                            .clickable { save(true, p) }
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        MiniCurve(p.gains, if (sel) Color.Black else EqAccent, Modifier.width(54.dp).height(22.dp))
                        Spacer(Modifier.height(6.dp))
                        Text(
                            p.name, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                            color = if (sel) Color.Black else Color.White.copy(alpha = 0.9f)
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { save(enabled, EQ_PRESETS[0]) }) { Text("Сбросить", color = Color.White.copy(alpha = 0.7f)) }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = onDismiss) { Text("Готово", color = EqAccent, fontWeight = FontWeight.Bold) }
            }
        }
    }
}

/** Плавная кривая АЧХ с градиентной заливкой за ползунками. */
@Composable
private fun EqCurve(gains: List<Float>, alpha: Float, modifier: Modifier) {
    Canvas(modifier) {
        val n = gains.size
        val step = size.width / n
        fun y(g: Float) = size.height / 2f - (g / EQ_MAX_DB) * (size.height / 2f)
        val pts = gains.mapIndexed { i, g -> Offset(step * (i + 0.5f), y(g)) }
        // нулевая линия
        drawLine(Color.White.copy(alpha = 0.12f), Offset(0f, size.height / 2f), Offset(size.width, size.height / 2f), strokeWidth = 1.dp.toPx())
        val line = Path().apply {
            moveTo(0f, pts.first().y)
            lineTo(pts.first().x, pts.first().y)
            for (i in 1 until n) {
                val a = pts[i - 1]; val b = pts[i]
                val mx = (a.x + b.x) / 2f
                cubicTo(mx, a.y, mx, b.y, b.x, b.y)
            }
            lineTo(size.width, pts.last().y)
        }
        val fill = Path().apply {
            addPath(line)
            lineTo(size.width, size.height)
            lineTo(0f, size.height)
            close()
        }
        drawPath(fill, Brush.verticalGradient(listOf(EqAccent.copy(alpha = 0.35f * alpha), Color.Transparent)))
        drawPath(
            line,
            Brush.horizontalGradient(listOf(EqAccent.copy(alpha = alpha), EqAccent2.copy(alpha = alpha))),
            style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round)
        )
    }
}

@Composable
private fun MiniCurve(gains: List<Float>, color: Color, modifier: Modifier) {
    Canvas(modifier) {
        val step = size.width / (gains.size - 1)
        fun y(g: Float) = size.height / 2f - (g / 8f).coerceIn(-1f, 1f) * (size.height / 2f - 2f)
        val p = Path().apply {
            moveTo(0f, y(gains[0]))
            for (i in 1 until gains.size) {
                val ax = step * (i - 1); val bx = step * i; val mx = (ax + bx) / 2f
                cubicTo(mx, y(gains[i - 1]), mx, y(gains[i]), bx, y(gains[i]))
            }
        }
        drawPath(p, color, style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round))
    }
}

/** Вертикальный ползунок полосы: −12…+12 дБ, тянуть пальцем или тапнуть. */
@Composable
private fun VerticalBandSlider(
    value: Float,
    enabled: Boolean,
    alpha: Float,
    modifier: Modifier,
    onChange: (Float) -> Unit
) {
    val cb by rememberUpdatedState(onChange)
    val cur by rememberUpdatedState(value)
    Canvas(
        modifier
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                detectTapGestures { o -> cb(posToDb(o.y, size.height.toFloat(), 14.dp.toPx())) }
            }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                var v = 0f
                detectVerticalDragGestures(
                    onDragStart = { o -> v = posToDb(o.y, size.height.toFloat(), 14.dp.toPx()); cb(v) },
                    onVerticalDrag = { ch, d ->
                        ch.consume()
                        v = (v - d / (size.height / 2f - 14.dp.toPx()) * EQ_MAX_DB).coerceIn(-EQ_MAX_DB, EQ_MAX_DB)
                        if ((v * 2).roundToInt() != (cur * 2).roundToInt()) cb(v)
                    }
                )
            }
    ) {
        val pad = 14.dp.toPx()
        val cx = size.width / 2f
        val trackW = 6.dp.toPx()
        val top = pad; val bottom = size.height - pad
        val mid = (top + bottom) / 2f
        val y = mid - (value / EQ_MAX_DB) * (mid - top)
        drawRoundRect(
            Color.White.copy(alpha = 0.10f),
            topLeft = Offset(cx - trackW / 2f, top),
            size = Size(trackW, bottom - top),
            cornerRadius = CornerRadius(trackW / 2f)
        )
        val y0 = minOf(y, mid); val y1 = maxOf(y, mid)
        drawRoundRect(
            Brush.verticalGradient(listOf(EqAccent2.copy(alpha = alpha), EqAccent.copy(alpha = alpha)), startY = top, endY = bottom),
            topLeft = Offset(cx - trackW / 2f, y0),
            size = Size(trackW, (y1 - y0).coerceAtLeast(1f)),
            cornerRadius = CornerRadius(trackW / 2f)
        )
        drawCircle(Color.Black.copy(alpha = 0.35f * alpha), radius = 12.dp.toPx(), center = Offset(cx, y + 1.5f.dp.toPx()))
        drawCircle(Color.White.copy(alpha = 0.3f + 0.7f * alpha), radius = 11.dp.toPx(), center = Offset(cx, y))
        drawCircle(EqAccent.copy(alpha = alpha), radius = 4.5f.dp.toPx(), center = Offset(cx, y))
    }
}

private fun posToDb(yPx: Float, h: Float, pad: Float): Float {
    val mid = h / 2f
    return (-(yPx - mid) / (mid - pad) * EQ_MAX_DB).coerceIn(-EQ_MAX_DB, EQ_MAX_DB)
}
