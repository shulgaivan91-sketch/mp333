package com.example.minimalplayer.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.text.CueGroup
import com.example.minimalplayer.subs.SubCue
import com.example.minimalplayer.subs.SubParser
import com.example.minimalplayer.subs.SubTranslator
import com.example.minimalplayer.subs.SubsState

private val SubYellow = Color(0xFFFFE08A)

/** Включает/выключает дорожку субтитров в плеере и сама выбирает первую подходящую. */
@Composable
fun SubtitleTrackSync(player: Player?) {
    val ctx = LocalContext.current
    remember { SubsState.init(ctx) }
    val enabled by SubsState.enabled.collectAsState()
    DisposableEffect(player, enabled) {
        val p = player ?: return@DisposableEffect onDispose { }
        var tries = 0
        fun apply() {
            val b = p.trackSelectionParameters.buildUpon()
            if (!enabled) {
                b.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).clearOverridesOfType(C.TRACK_TYPE_TEXT)
            } else {
                b.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                    .setPreferredTextLanguages("ru", "en")
                    .setSelectUndeterminedTextLanguage(true)
                val groups = p.currentTracks.groups.filter { it.type == C.TRACK_TYPE_TEXT && it.isSupported }
                if (groups.isNotEmpty() && groups.none { it.isSelected }) {
                    val g = groups.firstOrNull { it.getTrackFormat(0).language?.startsWith("ru") == true } ?: groups.first()
                    b.setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, 0))
                }
            }
            p.trackSelectionParameters = b.build()
        }
        runCatching { apply() }
        val l = object : Player.Listener {
            override fun onTracksChanged(tracks: Tracks) {
                val text = tracks.groups.filter { it.type == C.TRACK_TYPE_TEXT && it.isSupported }
                if (enabled && text.isNotEmpty() && text.none { it.isSelected } && tries < 3) {
                    tries++
                    runCatching { apply() }
                }
            }
            override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) {
                tries = 0
                SubTranslator.reset()
            }
        }
        p.addListener(l)
        onDispose { p.removeListener(l) }
    }
}

@Composable
fun rememberTextTrackCount(player: Player?): Int {
    var n by remember(player) { mutableIntStateOf(0) }
    DisposableEffect(player) {
        val p = player ?: return@DisposableEffect onDispose { }
        fun count(t: Tracks) = t.groups.count { it.type == C.TRACK_TYPE_TEXT && it.isSupported }
        n = count(p.currentTracks)
        val l = object : Player.Listener {
            override fun onTracksChanged(tracks: Tracks) { n = count(tracks) }
        }
        p.addListener(l)
        onDispose { p.removeListener(l) }
    }
    return n
}

/** Текущая фраза из дорожки плеера (ТВ, встроенные субтитры видео). */
@Composable
private fun rememberPlayerCue(player: Player?): SubCue? {
    var cue by remember(player) { mutableStateOf<SubCue?>(null) }
    DisposableEffect(player) {
        val p = player ?: return@DisposableEffect onDispose { }
        val l = object : Player.Listener {
            override fun onCues(cueGroup: CueGroup) {
                val text = cueGroup.cues.mapNotNull { it.text?.toString()?.trim() }.filter { it.isNotEmpty() }.joinToString("\n")
                cue = if (text.isEmpty()) null else {
                    val start = p.currentPosition
                    // конец фразы плеер не сообщает — оцениваем по длине (для режима караоке)
                    val dur = (text.length * 70L).coerceIn(1500L, 6000L)
                    SubCue(start, start + dur, text)
                }
            }
        }
        p.addListener(l)
        onDispose { p.removeListener(l) }
    }
    return cue
}

/**
 * Субтитры поверх видео: компактная плашка внизу, 2 строки максимум,
 * перевод — жёлтым над оригиналом. Режим караоке подсвечивает фразу по мере звучания.
 */
@Composable
fun SubtitleOverlay(player: Player?, mediaUri: String, accent: Color, fullscreen: Boolean, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    remember { SubsState.init(ctx) }
    val enabled by SubsState.enabled.collectAsState()
    if (!enabled) return
    val karaoke by SubsState.karaoke.collectAsState()
    val translate by SubsState.translate.collectAsState()
    val sideMap by SubsState.sidecar.collectAsState()
    val sideUri = sideMap[mediaUri]
    val sideCues by produceState(emptyList<SubCue>(), sideUri) {
        value = if (sideUri != null) SubsState.loadSidecar(ctx, sideUri) else emptyList()
    }
    val playerCue = rememberPlayerCue(player)
    var pos by remember { mutableLongStateOf(0L) }
    LaunchedEffect(player, sideCues, karaoke) {
        while (player != null && (sideCues.isNotEmpty() || karaoke)) {
            pos = player.currentPosition
            kotlinx.coroutines.delay(80)
        }
    }
    val cue = if (sideCues.isNotEmpty()) SubParser.at(sideCues, pos) else playerCue
    val tr by produceState<String?>(null, cue?.text, translate) {
        value = null
        val t = cue?.text
        if (translate && t != null) value = SubTranslator.translate(t.replace('\n', ' '))
    }

    val main = if (fullscreen) 19.sp else 13.sp
    val small = if (fullscreen) 15.sp else 11.sp
    Box(modifier.fillMaxWidth().padding(bottom = if (fullscreen) 28.dp else 8.dp, start = 10.dp, end = 10.dp), contentAlignment = Alignment.BottomCenter) {
        AnimatedContent(
            targetState = cue,
            transitionSpec = { fadeIn(androidx.compose.animation.core.tween(160)) togetherWith fadeOut(androidx.compose.animation.core.tween(120)) },
            label = "sub"
        ) { c ->
            if (c != null) {
                Column(
                    Modifier
                        .widthIn(max = if (fullscreen) 720.dp else 340.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color.Black.copy(alpha = 0.55f))
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    val t = tr
                    if (translate && t != null) {
                        Text(
                            t, color = SubYellow, fontSize = main, fontWeight = FontWeight.SemiBold,
                            textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis
                        )
                    }
                    val origSize = if (translate && t != null) small else main
                    val origAlpha = if (translate && t != null) 0.75f else 1f
                    if (karaoke) {
                        val p = ((pos - c.startMs).toFloat() / (c.endMs - c.startMs).coerceAtLeast(1)).coerceIn(0f, 1f)
                        val brush = Brush.horizontalGradient(
                            0f to accent, p to accent,
                            (p + 0.001f).coerceAtMost(1f) to Color.White.copy(alpha = origAlpha), 1f to Color.White.copy(alpha = origAlpha)
                        )
                        Text(
                            c.text, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis,
                            style = TextStyle(brush = brush, fontSize = origSize, fontWeight = FontWeight.SemiBold)
                        )
                    } else {
                        Text(
                            c.text, color = Color.White.copy(alpha = origAlpha), fontSize = origSize,
                            textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

/** Значок «CC» для угла видео. */
@Composable
fun CcBadge(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val enabled by SubsState.enabled.collectAsState()
    Box(
        modifier
            .clip(RoundedCornerShape(6.dp))
            .background(if (enabled) Color.White else Color.Black.copy(alpha = 0.45f))
            .clickable { onClick() }
            .padding(horizontal = 7.dp, vertical = 3.dp)
    ) {
        Text("CC", color = if (enabled) Color.Black else Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SubtitleSheet(player: Player?, ui: PlayerUi, accent: Color, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    remember { SubsState.init(ctx) }
    val enabled by SubsState.enabled.collectAsState()
    val karaoke by SubsState.karaoke.collectAsState()
    val translate by SubsState.translate.collectAsState()
    val sideMap by SubsState.sidecar.collectAsState()
    val trStatus by SubTranslator.status.collectAsState()
    val tracks = rememberTextTrackCount(player)
    val isLocal = ui.mediaUri.startsWith("content://")
    val side = sideMap[ui.mediaUri]
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            runCatching { ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            SubsState.setSidecar(ui.mediaUri, uri.toString())
            SubsState.setEnabled(true)
        }
    }
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet, containerColor = Color(0xFF1C1619), contentColor = Color.White) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).navigationBarsPadding().padding(bottom = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Субтитры", fontSize = 24.sp, fontWeight = FontWeight.Bold)
                    val info = when {
                        side != null -> "Файл субтитров подключён"
                        tracks > 0 -> "Найдено дорожек: $tracks"
                        ui.isLive -> "Этот канал не передаёт субтитры"
                        else -> "В видео нет субтитров — выберите файл .srt"
                    }
                    Text(info, color = if (side != null || tracks > 0) accent else Color.White.copy(alpha = 0.55f), fontSize = 14.sp)
                }
                Switch(
                    checked = enabled, onCheckedChange = { SubsState.setEnabled(it) },
                    colors = SwitchDefaults.colors(checkedTrackColor = accent, checkedThumbColor = Color.White, uncheckedBorderColor = Color.Transparent, uncheckedTrackColor = Color.White.copy(alpha = 0.15f))
                )
            }
            Spacer(Modifier.height(18.dp))
            Text("Стиль", color = Color.White.copy(alpha = 0.6f), fontSize = 13.sp)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                listOf(false to "Обычные", true to "Караоке").forEach { (k, label) ->
                    val sel = karaoke == k
                    Box(
                        Modifier.weight(1f).height(48.dp).clip(RoundedCornerShape(24.dp))
                            .background(if (sel) accent else Color.White.copy(alpha = 0.08f))
                            .clickable { SubsState.setKaraoke(k) },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(label, color = if (sel) Color.Black else Color.White, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Перевод на русский", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        trStatus ?: "Перевод появится жёлтым над оригиналом. При первом включении скачивается словарь (~30 МБ).",
                        color = Color.White.copy(alpha = 0.55f), fontSize = 12.sp
                    )
                }
                Switch(
                    checked = translate, onCheckedChange = { SubsState.setTranslate(it); if (it) SubsState.setEnabled(true) },
                    colors = SwitchDefaults.colors(checkedTrackColor = accent, checkedThumbColor = Color.White, uncheckedBorderColor = Color.Transparent, uncheckedTrackColor = Color.White.copy(alpha = 0.15f))
                )
            }
            if (isLocal) {
                Spacer(Modifier.height(14.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { picker.launch(arrayOf("*/*")) }) {
                        Text(if (side == null) "＋ Выбрать файл .srt / .vtt" else "Заменить файл субтитров", color = accent)
                    }
                    if (side != null) {
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = { SubsState.setSidecar(ui.mediaUri, null) }) { Text("Убрать", color = Color.White.copy(alpha = 0.7f)) }
                    }
                }
            }
            Spacer(Modifier.height(4.dp))
            Row {
                Spacer(Modifier.weight(1f))
                TextButton(onClick = onDismiss) { Text("Готово", color = accent, fontWeight = FontWeight.Bold) }
            }
        }
    }
}
