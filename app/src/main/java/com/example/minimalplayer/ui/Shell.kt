package com.example.minimalplayer.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarDefaults
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.input.nestedscroll.nestedScroll
import kotlinx.coroutines.launch
import com.example.minimalplayer.music.MusicViewModel
import androidx.media3.common.Player
import com.example.minimalplayer.PlaybackService
import com.example.minimalplayer.audio.eqIsActive

enum class MainTab(val label: String, val glyph: String) {
    CHANNELS("ТВ", "📺"),
    MUSIC("Музыка", "🎵")
}

@Composable
fun MainPlayerNavigationShell(
    player: Player?,
    ui: PlayerUi,
    art: ArtTheme,
    service: PlaybackService?,
    vm: PlayerViewModel,
    music: MusicViewModel
) {
    val context = LocalContext.current
    val uiPrefs = remember { context.getSharedPreferences("ui_state", android.content.Context.MODE_PRIVATE) }
    val pager = rememberPagerState(initialPage = uiPrefs.getInt("last_page", 0).coerceIn(0, MainTab.entries.size - 1)) { MainTab.entries.size }
    val scope = rememberCoroutineScope()
    var fullscreen by rememberSaveable { mutableStateOf(false) }

    // ---- плеер-«шторка»: 0 = свёрнут, 1 = открыт; тянется пальцем, как в Lark ----
    var openSaved by rememberSaveable { mutableStateOf(false) }
    val expand = remember { Animatable(if (openSaved) 1f else 0f) }
    var hPx by remember { mutableFloatStateOf(2000f) }
    val openSpec = spring<Float>(dampingRatio = 0.86f, stiffness = 420f)
    val burst = remember { Animatable(1f) }
    var burstTop by remember { mutableFloatStateOf(0f) }
    fun settle(target: Float, velocityPx: Float = 0f) {
        if (target < 0.5f && expand.value > 0.05f) {
            burstTop = ((1f - expand.value) * hPx).coerceIn(hPx * 0.05f, hPx * 0.55f)
            scope.launch(FullMotion) {
                burst.snapTo(0f)
                burst.animateTo(1f, tween(850, easing = androidx.compose.animation.core.LinearEasing))
            }
        }
        openSaved = target > 0.5f
        scope.launch(FullMotion) { expand.animateTo(target, openSpec, initialVelocity = velocityPx / hPx) }
    }
    val openPlayer: () -> Unit = { settle(1f) }
    val closePlayer: () -> Unit = { settle(0f) }
    fun dragBy(dyPx: Float) {
        scope.launch { expand.snapTo((expand.value - dyPx / hPx).coerceIn(0f, 1f)) }
    }
    fun release(velocityY: Float) {
        // velocityY > 0 — палец вниз (закрыть), < 0 — вверх (открыть)
        val target = when {
            velocityY > 900f -> 0f
            velocityY < -900f -> 1f
            expand.value > 0.5f -> 1f
            else -> 0f
        }
        settle(target, -velocityY)
    }
    val dragState = rememberDraggableState { d -> dragBy(d) }
    val ex = expand.value
    val playerVisible = ex > 0.001f
    val playerOpen = openSaved
    val showViewer = !PipState.active && player != null && playerOpen && playerVisible && !ui.isLive && ui.mediaUri.contains("/video/")

    val liked by music.liked.collectAsState()
    val playlists by music.playlists.collectAsState()
    val channels by vm.channels.collectAsState()
    var pickFor by remember { mutableStateOf<Long?>(null) }
    var showEq by remember { mutableStateOf(false) }
    val eqName by music.eqPreset.collectAsState()
    var playMode by remember {
        mutableIntStateOf(uiPrefs.getInt("play_mode", 2).let { if (it in 1..3) it else 2 })
    }
    LaunchedEffect(player) { if (player != null) applyPlayMode(player, playMode) }
    SubtitleTrackSync(player)
    if (showEq) EqSheet(music) { showEq = false }
    val trackId = if ("/audio/" in ui.mediaUri) ui.mediaUri.substringAfterLast('/').toLongOrNull() else null
    val channel = if (ui.isLive && ui.streamUrl.isNotBlank()) channels.firstOrNull { it.streamUrl == ui.streamUrl } else null
    val extraMenu = buildList<Pair<String, () -> Unit>> {
        if (!ui.isLive && !ui.hasVideo) add("Эквалайзер" to { showEq = true })
        if (trackId != null) {
            add((if (trackId in liked) "Убрать из понравившихся" else "Понравилось") to { music.toggleLike(trackId) })
            add("В плейлист…" to { pickFor = trackId })
        }
        if (channel != null) {
            add((if (channel.isFavorite) "Убрать из избранного" else "В избранное") to { vm.toggleFavorite(channel) })
        }
        if (ui.mediaUri.isNotBlank()) {
            add("Поделиться" to { shareUri(context, android.net.Uri.parse(ui.mediaUri), if ("/video/" in ui.mediaUri) "video/*" else "audio/*") })
        }
        if (trackId != null) add("Скрыть" to { music.hide(trackId); player?.seekToNextMediaItem() })
    }
    pickFor?.let { id ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { pickFor = null },
            title = { Text("Добавить в плейлист") },
            text = {
                Column {
                    if (playlists.isEmpty()) Text("Нет плейлистов. Создайте во вкладке «Музыка → Плейлисты».")
                    playlists.keys.forEach { n ->
                        androidx.compose.material3.TextButton(onClick = { music.addToPlaylist(n, id); pickFor = null }) { Text(n) }
                    }
                }
            },
            confirmButton = { androidx.compose.material3.TextButton(onClick = { pickFor = null }) { Text("Закрыть") } }
        )
    }
    LaunchedEffect(pager.currentPage) { uiPrefs.edit().putInt("last_page", pager.currentPage).apply() }
    androidx.activity.compose.BackHandler(enabled = playerOpen) { closePlayer() }

    Box(Modifier.fillMaxSize().onSizeChanged { hPx = it.height.toFloat().coerceAtLeast(1f) }) {
        Scaffold(
            containerColor = Color.Transparent,
            contentColor = Color.White,
            contentWindowInsets = WindowInsets.safeDrawing,
            bottomBar = {
                Column(
                    Modifier.graphicsLayer {
                        alpha = (1f - ex * 1.6f).coerceIn(0f, 1f)
                        translationY = ex * 120.dp.toPx()
                    }
                ) {
                    AnimatedVisibility(
                        visible = ui.hasMedia,
                        enter = slideInVertically { it } + fadeIn(),
                        exit = slideOutVertically { it } + fadeOut()
                    ) {
                        MiniPlayer(
                            player, ui, art,
                            onOpen = openPlayer,
                            modifier = Modifier.draggable(
                                state = dragState,
                                orientation = Orientation.Vertical,
                                onDragStopped = { v -> release(v) }
                            )
                        )
                    }
                    BottomTabs(
                        pagerPos = pager.currentPage + pager.currentPageOffsetFraction,
                        onSelect = { i ->
                            closePlayer()
                            scope.launch(FullMotion) { pager.animateScrollToPage(i, animationSpec = spring(dampingRatio = 0.9f, stiffness = 380f)) }
                        }
                    )
                }
            }
        ) { pad ->
            HorizontalPager(
                state = pager,
                userScrollEnabled = !playerOpen,
                beyondViewportPageCount = 1,
                modifier = Modifier.padding(pad).fillMaxSize().graphicsLayer {
                    val sc = 1f - 0.05f * ex
                    scaleX = sc; scaleY = sc
                    alpha = 1f - 0.7f * ex
                }
            ) { page ->
                Box(
                    Modifier.graphicsLayer {
                        val off = (pager.currentPage - page) + pager.currentPageOffsetFraction
                        val a = kotlin.math.abs(off).coerceIn(0f, 1f)
                        alpha = 1f - 0.4f * a
                    }
                ) {
                    when (page) {
                        0 -> ChannelsScreen(player, vm, onPlayed = openPlayer)
                        else -> LibraryHub(player, music, onClose = null, onPlayed = openPlayer)
                    }
                }
            }
        }

        // затемнение под шторкой
        if (playerVisible) {
            Box(Modifier.fillMaxSize().graphicsLayer { alpha = ex }.background(Color.Black.copy(alpha = 0.55f)))
        }

        if (playerVisible && !showViewer && !PipState.active) {
            val radius = 28.dp * (1f - ex).coerceIn(0f, 1f)
            Box(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        translationY = (1f - ex) * size.height
                        shape = RoundedCornerShape(topStart = radius, topEnd = radius)
                        clip = true
                    }
                    .background(
                        androidx.compose.ui.graphics.Brush.verticalGradient(
                            listOf(
                                androidx.compose.ui.graphics.lerp(art.primary, Color.Black, 0.35f),
                                androidx.compose.ui.graphics.lerp(art.primary, Color.Black, 0.82f),
                                Color(0xFF0E0C0F)
                            )
                        )
                    )
                    .draggable(
                        state = dragState,
                        orientation = Orientation.Vertical,
                        onDragStopped = { v -> release(v) }
                    )
            ) {
                if (!ui.hasVideo) {
                    val glow by androidx.compose.animation.animateColorAsState(art.accent, tween(900), label = "glow")
                    VisualizerBars(
                        service, ui.isPlaying, glow,
                        Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(0.26f)
                            .graphicsLayer { alpha = 0.6f }
                    )
                    BassGlow(service, ui.isPlaying, glow, Modifier.fillMaxSize())
                }
                PlayerTab(
                    player, ui, art, service,
                    modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing),
                    onOpenLibrary = closePlayer,
                    fullscreen = fullscreen,
                    onFullscreen = { fullscreen = true },
                    extraMenu = extraMenu,
                    liked = when {
                        channel != null -> channel.isFavorite
                        trackId != null -> trackId in liked
                        else -> false
                    },
                    onLike = when {
                        channel != null -> ({ vm.toggleFavorite(channel) })
                        trackId != null -> ({ music.toggleLike(trackId) })
                        else -> null
                    },
                    likeIsStar = channel != null,
                    onEq = { showEq = true },
                    eqOn = eqIsActive(eqName),
                    playMode = playMode,
                    onPlayMode = { m ->
                        playMode = m
                        uiPrefs.edit().putInt("play_mode", m).apply()
                        player?.let { applyPlayMode(it, m) }
                    }
                )
            }
        }
        // верх закрывающегося плеера разлетается кубиками
        if (burst.isRunning) {
            androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
                val p = burst.value
                val cols = 18
                val cell = size.width / cols
                val rnd = kotlin.random.Random(7)
                for (r in 0 until 5) for (c in 0 until cols) {
                    val dx = (rnd.nextFloat() - 0.5f) * cell * 5f
                    val up = (1f + rnd.nextFloat() * 6f) * cell
                    val spin = (rnd.nextFloat() - 0.5f) * 360f
                    val tone = rnd.nextFloat()
                    val side = cell * 0.9f * (1f - 0.6f * p)
                    val x = c * cell + dx * p
                    val y = burstTop + r * cell - up * p + cell * 14f * p * p
                    val pivot = androidx.compose.ui.geometry.Offset(x + side / 2f, y + side / 2f)
                    drawContext.canvas.save()
                    drawContext.transform.rotate(spin * p, pivot)
                    drawRect(
                        color = androidx.compose.ui.graphics.lerp(art.accent, art.primary, tone),
                        topLeft = androidx.compose.ui.geometry.Offset(x, y),
                        size = androidx.compose.ui.geometry.Size(side, side),
                        alpha = (1f - p) * (1f - r * 0.15f)
                    )
                    drawContext.canvas.restore()
                }
            }
        }
        if (showViewer && player != null) {
            VideoViewer(player, ui, onClose = closePlayer, volume = service?.volume)
        }
        if (player != null && !PipState.active && !playerVisible && !fullscreen && ui.hasMedia && ui.hasVideo) {
            FloatingVideo(
                player, ui,
                onExpand = { if (ui.isLive) fullscreen = true else openPlayer() },
                onClose = {
                    context.getSharedPreferences("last_media", android.content.Context.MODE_PRIVATE).edit().clear().apply()
                    player.stop()
                    player.clearMediaItems()
                }
            )
        }
        if (fullscreen && player != null && !PipState.active) {
            FullscreenVideo(player, ui) { fullscreen = false }
        }
        // самым последним: в окошке на рабочем столе видно только видео
        if (!PipState.active) com.example.minimalplayer.agent.AssistantGlow()
        PictureInPicture(player, ui)
        com.example.minimalplayer.agent.AutoBackup()
    }
}

/** Нижнее меню с «пилюлей», которая едет за пальцем при свайпе страниц. */
@Composable
private fun BottomTabs(pagerPos: Float, onSelect: (Int) -> Unit) {
    val accent = MaterialTheme.colorScheme.primary
    Box(
        Modifier
            .fillMaxWidth()
            .windowInsetsPadding(
                NavigationBarDefaults.windowInsets
                    .union(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))
            )
            .padding(horizontal = 56.dp, vertical = 8.dp)
    ) {
        BoxWithConstraints(
            Modifier
                .fillMaxWidth()
                .height(54.dp)
                .clip(RoundedCornerShape(27.dp))
                .background(Color(0xCC1E1620))
                .border(1.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(27.dp))
                .padding(5.dp)
        ) {
            val n = MainTab.entries.size
            val w = maxWidth / n
            Box(
                Modifier
                    .offset { IntOffset((pagerPos * w.toPx()).roundToInt(), 0) }
                    .width(w)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(22.dp))
                    .background(accent)
            )
            Row(Modifier.fillMaxSize()) {
                MainTab.entries.forEachIndexed { i, t ->
                    val sel = (1f - kotlin.math.abs(pagerPos - i)).coerceIn(0f, 1f)
                    Row(
                        Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(22.dp))
                            .clickable { onSelect(i) },
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(t.glyph, fontSize = 18.sp)
                        Spacer(Modifier.width(7.dp))
                        Text(
                            t.label,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = androidx.compose.ui.graphics.lerp(Color.White.copy(alpha = 0.85f), Color.Black, sel)
                        )
                    }
                }
            }
        }
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
private fun FullscreenVideo(player: Player, ui: PlayerUi, onExit: () -> Unit) {
    val activity = LocalContext.current as? android.app.Activity
    val view = androidx.compose.ui.platform.LocalView.current
    DisposableEffect(Unit) {
        activity?.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        val ctrl = activity?.window?.let { androidx.core.view.WindowCompat.getInsetsController(it, view) }
        ctrl?.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        ctrl?.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        onDispose {
            ctrl?.show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            activity?.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }
    androidx.activity.compose.BackHandler(onBack = onExit)
    var controls by remember { mutableStateOf(true) }
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .clickable(
                interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                indication = null
            ) { controls = !controls },
        contentAlignment = Alignment.Center
    ) {
        val a = ui.videoAspect
        androidx.media3.ui.compose.PlayerSurface(
            player = player,
            modifier = if (a > 0f) Modifier.aspectRatio(a) else Modifier.fillMaxSize()
        )
        SubtitleOverlay(
            player, ui.mediaUri, MaterialTheme.colorScheme.primary, fullscreen = true,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = if (controls) 64.dp else 0.dp)
        )
        if (controls) {
            androidx.compose.material3.TextButton(
                onClick = onExit,
                modifier = Modifier.align(Alignment.TopEnd).padding(16.dp)
            ) { Text("✕", color = Color.White, fontSize = 26.sp) }
            CcBadge(
                onClick = { com.example.minimalplayer.subs.SubsState.setEnabled(!com.example.minimalplayer.subs.SubsState.enabled.value) },
                modifier = Modifier.align(Alignment.TopStart).padding(24.dp)
            )
            Row(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp)
                    .background(Color.Black.copy(alpha = 0.35f), RoundedCornerShape(16.dp)),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = { player.togglePlay() }) { PlayPauseIcon(ui.isPlaying, Color.White, Modifier.size(30.dp)) }
                if (!ui.isLive && ui.durationMs > 0L) {
                    Text(formatTime(ui.positionMs), color = Color.White, modifier = Modifier.padding(horizontal = 8.dp))
                    androidx.compose.material3.Slider(
                        value = (ui.positionMs.toFloat() / ui.durationMs).coerceIn(0f, 1f),
                        onValueChange = { player.seekTo((it * ui.durationMs).toLong()) },
                        modifier = Modifier.weight(1f)
                    )
                    Text(formatTime(ui.durationMs), color = Color.White, modifier = Modifier.padding(horizontal = 8.dp))
                } else {
                    Text("● В ЭФИРЕ", color = Color.White, modifier = Modifier.padding(start = 8.dp))
                }
            }
        }
    }
}

@Composable
private fun MiniPlayer(player: Player?, ui: PlayerUi, art: ArtTheme, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val swipe = remember { Animatable(0f) }
    LaunchedEffect(ui.title) { swipe.snapTo(0f) }
    Surface(
        color = Color(0xE61A1519),
        contentColor = Color.White,
        shape = RoundedCornerShape(18.dp),
        modifier = modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))
            .padding(horizontal = 10.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(18.dp))
            .graphicsLayer {
                translationX = swipe.value
                alpha = (1f - kotlin.math.abs(swipe.value) / size.width).coerceIn(0f, 1f)
            }
            .pointerInput(player) {
                detectHorizontalDragGestures(
                    onDragEnd = {
                        scope.launch {
                            if (kotlin.math.abs(swipe.value) > size.width * 0.3f) {
                                swipe.animateTo(if (swipe.value > 0) size.width.toFloat() else -size.width.toFloat())
                                context.getSharedPreferences("last_media", android.content.Context.MODE_PRIVATE).edit().clear().apply()
                                player?.stop()
                                player?.clearMediaItems()
                            } else swipe.animateTo(0f)
                        }
                    },
                    onDragCancel = { scope.launch { swipe.animateTo(0f) } },
                    onHorizontalDrag = { change, d ->
                        change.consume()
                        scope.launch { swipe.snapTo(swipe.value + d) }
                    }
                )
            }
            .clickable { onOpen() }
    ) {
        Column {
            Row(Modifier.padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(art.accent.copy(alpha = 0.35f)),
                    contentAlignment = Alignment.Center
                ) {
                    val bmp = art.bitmap
                    if (bmp != null) Image(bmp.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    else Text("♪", fontSize = 22.sp)
                }
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    Text(ui.title.ifBlank { "Без названия" }, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                    if (ui.subtitle.isNotBlank()) {
                        Text(ui.subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis, color = Color.White.copy(alpha = 0.65f), style = MaterialTheme.typography.bodySmall)
                    }
                }
                IconButton(onClick = { player?.togglePlay() }) { PlayPauseIcon(ui.isPlaying, Color.White, Modifier.size(26.dp)) }
                if (ui.canNext) {
                    IconButton(onClick = { player?.seekToNextMediaItem() }) { SkipIcon(true, Color.White, Modifier.size(24.dp)) }
                }
            }
            if (!ui.isLive && ui.durationMs > 0L) {
                LinearProgressIndicator(
                    progress = { (ui.positionMs.toFloat() / ui.durationMs).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().height(2.dp)
                )
            }
        }
    }
}

/** Плавность плеера и кубиков не зависит от системной настройки «удалить анимацию». */
private object FullMotion : androidx.compose.ui.MotionDurationScale {
    override val scaleFactor: Float = 1f
}
