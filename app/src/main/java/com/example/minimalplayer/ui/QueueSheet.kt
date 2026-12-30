package com.example.minimalplayer.ui

import androidx.compose.runtime.remember
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.Player

/** 0 - по порядку (старое значение, считается как 2), 1 - одна песня по кругу, 2 - весь список по кругу, 3 - вперемешку */
fun applyPlayMode(p: Player, mode: Int) {
    when (mode) {
        1 -> { p.repeatMode = Player.REPEAT_MODE_ONE; p.shuffleModeEnabled = false }
        2 -> { p.repeatMode = Player.REPEAT_MODE_ALL; p.shuffleModeEnabled = false }
        3 -> { p.repeatMode = Player.REPEAT_MODE_ALL; p.shuffleModeEnabled = true }
        else -> { p.repeatMode = Player.REPEAT_MODE_OFF; p.shuffleModeEnabled = false }
    }
}

/** Рисованные значки режима, как в Lark: повтор всех, повтор одной, вперемешку. */
@Composable
fun PlayModeIcon(mode: Int, color: Color, modifier: Modifier = Modifier.size(26.dp)) {
    androidx.compose.foundation.Canvas(modifier) {
        val w = size.width
        val h = size.height
        val sw = w * 0.085f
        val st = androidx.compose.ui.graphics.drawscope.Stroke(
            width = sw,
            cap = androidx.compose.ui.graphics.StrokeCap.Round,
            join = androidx.compose.ui.graphics.StrokeJoin.Round
        )
        fun pt(x: Float, y: Float) = androidx.compose.ui.geometry.Offset(w * x, h * y)
        fun arrow(tipX: Float, tipY: Float, dx: Float, dy: Float) {
            // наконечник: две линии назад от острия под 45°
            val len = 0.13f
            val p = androidx.compose.ui.graphics.Path().apply {
                moveTo(w * (tipX - dx * len - dy * len), h * (tipY - dy * len + dx * len))
                lineTo(w * tipX, h * tipY)
                lineTo(w * (tipX - dx * len + dy * len), h * (tipY - dy * len - dx * len))
            }
            drawPath(p, color, style = st)
        }
        if (mode == 3) {
            val a = androidx.compose.ui.graphics.Path().apply {
                moveTo(w * 0.12f, h * 0.30f)
                lineTo(w * 0.28f, h * 0.30f)
                cubicTo(w * 0.52f, h * 0.30f, w * 0.52f, h * 0.70f, w * 0.76f, h * 0.70f)
                lineTo(w * 0.86f, h * 0.70f)
            }
            val b = androidx.compose.ui.graphics.Path().apply {
                moveTo(w * 0.12f, h * 0.70f)
                lineTo(w * 0.28f, h * 0.70f)
                cubicTo(w * 0.52f, h * 0.70f, w * 0.52f, h * 0.30f, w * 0.76f, h * 0.30f)
                lineTo(w * 0.86f, h * 0.30f)
            }
            drawPath(a, color, style = st)
            drawPath(b, color, style = st)
            arrow(0.88f, 0.30f, 1f, 0f)
            arrow(0.88f, 0.70f, 1f, 0f)
        } else {
            val top = androidx.compose.ui.graphics.Path().apply {
                moveTo(w * 0.16f, h * 0.58f)
                lineTo(w * 0.16f, h * 0.46f)
                quadraticTo(w * 0.16f, h * 0.30f, w * 0.32f, h * 0.30f)
                lineTo(w * 0.82f, h * 0.30f)
            }
            val bottom = androidx.compose.ui.graphics.Path().apply {
                moveTo(w * 0.84f, h * 0.42f)
                lineTo(w * 0.84f, h * 0.54f)
                quadraticTo(w * 0.84f, h * 0.70f, w * 0.68f, h * 0.70f)
                lineTo(w * 0.18f, h * 0.70f)
            }
            drawPath(top, color, style = st)
            drawPath(bottom, color, style = st)
            arrow(0.84f, 0.30f, 1f, 0f)
            arrow(0.16f, 0.70f, -1f, 0f)
            if (mode == 1) {
                val one = androidx.compose.ui.graphics.Path().apply {
                    moveTo(w * 0.44f, h * 0.46f)
                    lineTo(w * 0.52f, h * 0.40f)
                    lineTo(w * 0.52f, h * 0.61f)
                }
                drawPath(one, color, style = androidx.compose.ui.graphics.drawscope.Stroke(width = sw * 0.8f, cap = androidx.compose.ui.graphics.StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QueueSheet(
    player: Player?,
    ui: PlayerUi,
    mode: Int,
    onMode: (Int) -> Unit,
    onDismiss: () -> Unit
) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val accent = MaterialTheme.colorScheme.primary
    val count = player?.mediaItemCount ?: 0
    val cur = player?.currentMediaItemIndex ?: 0
    val listState = rememberLazyListState()
    // порядок, в котором песни реально будут играть (при «вперемешку» — случайный)
    val order = remember(mode, count, player?.currentTimeline) {
        val timeline = player?.currentTimeline
        if (mode != 3 || timeline == null || timeline.isEmpty) List(count) { it }
        else buildList {
            var i = timeline.getFirstWindowIndex(true)
            while (i != androidx.media3.common.C.INDEX_UNSET && size < count) {
                add(i)
                i = timeline.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, true)
            }
        }
    }
    val place = order.indexOf(cur).coerceAtLeast(0)
    LaunchedEffect(mode) {
        listState.scrollToItem((place - 1).coerceAtLeast(0))
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheet,
        containerColor = Color(0xFF262426),
        contentColor = Color.White
    ) {
        Column(Modifier.fillMaxHeight(0.88f).padding(horizontal = 16.dp)) {
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Очередь", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
                if (count > 0) Text("${place + 1} / $count", color = Color.White.copy(alpha = 0.6f))
            }
            Spacer(Modifier.height(6.dp))
            LazyColumn(Modifier.weight(1f), state = listState) {
                items(order.size) { row ->
                    val p = player ?: return@items
                    val i = order[row]
                    val item = p.getMediaItemAt(i)
                    val md = item.mediaMetadata
                    val isCur = i == cur
                    val mediaUri = md.extras?.getString("media_uri")?.let { Uri.parse(it) }
                        ?: item.localConfiguration?.uri
                    Row(
                        Modifier.fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .clickable {
                                p.seekTo(i, 0L)
                                p.play()
                            }
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val thumbMod = Modifier.size(52.dp).clip(RoundedCornerShape(10.dp))
                        if (mediaUri != null && mediaUri.scheme == "content") MediaThumb(mediaUri, thumbMod, "♪", 120, md.title?.toString(), md.artist?.toString().orEmpty())
                        else Box(thumbMod.background(Color.White.copy(alpha = 0.08f)), contentAlignment = Alignment.Center) {
                            Text("♪", color = Color.White.copy(alpha = 0.5f), fontSize = 22.sp)
                        }
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                md.title?.toString().orEmpty().ifBlank { "Без названия" },
                                color = if (isCur) accent else Color.White,
                                fontSize = 17.sp,
                                fontWeight = if (isCur) FontWeight.SemiBold else FontWeight.Normal,
                                maxLines = 1, overflow = TextOverflow.Ellipsis
                            )
                            val sub = md.artist?.toString().orEmpty()
                            if (sub.isNotBlank()) Text(
                                sub, color = Color.White.copy(alpha = 0.6f), fontSize = 13.sp,
                                maxLines = 1, overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (isCur) Text("▶", color = accent, fontSize = 16.sp, modifier = Modifier.padding(end = 8.dp))
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(
                Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                listOf(1, 2, 3).forEach { m ->
                    val sel = mode == m
                    val bg by androidx.compose.animation.animateColorAsState(
                        if (sel) accent else Color.White.copy(alpha = 0.10f), label = "mode"
                    )
                    Box(
                        Modifier.weight(1f).height(56.dp)
                            .clip(RoundedCornerShape(28.dp))
                            .background(bg)
                            .clickable { onMode(m) },
                        contentAlignment = Alignment.Center
                    ) {
                        PlayModeIcon(m, if (sel) Color.Black else Color.White.copy(alpha = 0.85f), Modifier.size(28.dp))
                    }
                }
            }
        }
    }
}
