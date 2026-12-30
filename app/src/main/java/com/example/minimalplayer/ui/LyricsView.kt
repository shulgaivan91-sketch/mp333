package com.example.minimalplayer.ui

import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.Player
import com.example.minimalplayer.lyrics.Lyrics

sealed interface LyricsState {
    data object Off : LyricsState
    data object Loading : LyricsState
    data class Found(val lyrics: Lyrics) : LyricsState
    data object NotFound : LyricsState
    data object NoNetwork : LyricsState
}

@Composable
fun LyricsPanel(
    state: LyricsState,
    player: Player?,
    positionMs: Long,
    accent: Color,
    onPickFile: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier.fillMaxSize()
) {
    Surface(
        color = Color.Transparent,
        contentColor = Color.White,
        shape = RoundedCornerShape(24.dp),
        modifier = modifier
    ) {
        when (val s = state) {
            LyricsState.Off, LyricsState.Loading -> LyricsLoading(accent)
            LyricsState.NotFound, LyricsState.NoNetwork -> Column(
                Modifier.fillMaxSize().padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(if (s == LyricsState.NoNetwork) "Нет связи" else "Текст не найден", style = MaterialTheme.typography.titleMedium)
                Text(
                    if (s == LyricsState.NoNetwork) "Проверьте интернет и попробуйте снова."
                    else "Для этой песни текста в интернете нет. Можно загрузить свой файл.",
                    color = Color.White.copy(alpha = 0.65f), textAlign = TextAlign.Center,
                    modifier = Modifier.padding(vertical = 8.dp)
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onRetry) { Text("Искать снова") }
                    Button(onClick = onPickFile, colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = Color.Black)) {
                        Text("Загрузить .lrc")
                    }
                }
            }
            is LyricsState.Found -> LyricsList(s.lyrics, player, positionMs, accent, onPickFile)
        }
    }
}

@Composable
private fun LyricsList(l: Lyrics, player: Player?, positionMs: Long, accent: Color, onPickFile: () -> Unit) {
    val listState = rememberLazyListState()
    val current = if (!l.synced) -1 else {
        var idx = -1
        for (i in l.lines.indices) if (l.lines[i].timeMs <= positionMs + 200) idx = i else break
        idx
    }
    LaunchedEffect(current) {
        if (current >= 0) {
            val half = listState.layoutInfo.viewportSize.height / 2
            listState.animateScrollToItem(current, -(half - 80))
        }
    }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 90.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            itemsIndexed(l.lines) { i, line ->
                val text = line.text.ifBlank { "♪" }
                val isCur = i == current
                if (isCur && line.words.isNotEmpty()) {
                    // сколько букв уже спето — по времени каждого слова
                    var sung = 0
                    for (w in line.words) {
                        val part = ((positionMs - w.startMs).toFloat() / (w.endMs - w.startMs).coerceAtLeast(1)).coerceIn(0f, 1f)
                        sung += (w.text.length * part).toInt()
                        if (part < 1f) break
                    }
                    val cut = sung.coerceIn(0, text.length)
                    Text(
                        androidx.compose.ui.text.buildAnnotatedString {
                            append(text)
                            addStyle(androidx.compose.ui.text.SpanStyle(color = Color.White.copy(alpha = 0.85f)), 0, text.length)
                            addStyle(androidx.compose.ui.text.SpanStyle(color = accent), 0, cut)
                        },
                        textAlign = TextAlign.Center, fontSize = 23.sp, fontWeight = FontWeight.Bold, lineHeight = 29.sp,
                        modifier = Modifier.clickable(enabled = l.synced) { player?.seekTo(line.timeMs) }
                    )
                } else if (isCur) {
                    val next = l.lines.getOrNull(i + 1)?.timeMs ?: (line.timeMs + 4000)
                    val p = ((positionMs - line.timeMs).toFloat() / (next - line.timeMs).coerceAtLeast(1)).coerceIn(0f, 1f)
                    val brush = Brush.horizontalGradient(
                        colorStops = arrayOf(0f to accent, p to accent, (p + 0.001f).coerceAtMost(1f) to Color.White.copy(alpha = 0.85f), 1f to Color.White.copy(alpha = 0.85f))
                    )
                    Text(
                        text, textAlign = TextAlign.Center,
                        style = TextStyle(brush = brush, fontSize = 23.sp, fontWeight = FontWeight.Bold, lineHeight = 29.sp),
                        modifier = Modifier.clickable(enabled = l.synced) { player?.seekTo(line.timeMs) }
                    )
                } else {
                    val col by animateColorAsState(Color.White.copy(alpha = if (l.synced) 0.4f else 0.85f), label = "lyr")
                    Text(
                        text, textAlign = TextAlign.Center, color = col,
                        fontSize = 18.sp, lineHeight = 24.sp,
                        modifier = Modifier.clickable(enabled = l.synced) { player?.seekTo(line.timeMs) }
                    )
                }
            }
        }
        TextButton(onClick = onPickFile, modifier = Modifier.align(Alignment.BottomEnd)) {
            Text("Другой .lrc", color = Color.White.copy(alpha = 0.6f), fontSize = 12.sp)
        }
    }
}

/** Красивое ожидание: пульсирующие «строки» текста и подпись. */
@Composable
fun LyricsLoading(accent: Color, modifier: Modifier = Modifier.fillMaxSize()) {
    val t = androidx.compose.animation.core.rememberInfiniteTransition(label = "lyrLoad")
    val phase by t.animateFloat(
        initialValue = 0f, targetValue = 1f,
        animationSpec = androidx.compose.animation.core.infiniteRepeatable(
            androidx.compose.animation.core.tween(1200, easing = androidx.compose.animation.core.LinearEasing)
        ),
        label = "ph"
    )
    Column(
        modifier.padding(28.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        listOf(0.72f, 0.9f, 0.6f, 0.8f).forEachIndexed { i, w ->
            val local = ((phase - i * 0.18f) % 1f + 1f) % 1f
            val a = 0.15f + 0.45f * (1f - kotlin.math.abs(local * 2f - 1f))
            Box(
                Modifier.fillMaxWidth(w).height(14.dp)
                    .background(Color.White.copy(alpha = a), RoundedCornerShape(7.dp))
            )
            Spacer(Modifier.height(12.dp))
        }
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(color = accent, strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(10.dp))
            Text("Ищем текст в интернете…", color = Color.White.copy(alpha = 0.85f), fontSize = 14.sp)
        }
    }
}
