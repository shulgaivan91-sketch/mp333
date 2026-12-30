package com.example.minimalplayer.ui

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.util.LruCache
import android.util.Size
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.grid.itemsIndexed as gridItemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.Player
import com.example.minimalplayer.music.LocalTrack
import com.example.minimalplayer.music.LocalVideo
import com.example.minimalplayer.music.MusicScanner
import com.example.minimalplayer.music.MusicViewModel
import com.example.minimalplayer.music.SortMode
import com.example.minimalplayer.music.loadTracks
import com.example.minimalplayer.music.loadVideos
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val HubBg = Color(0xFF1C1411)
private val HubCard = Color(0xFF2D211C)
private val HubAccent = Color(0xFFFF9A3C)

private enum class HubTab(val label: String) {
    VIDEO("Видео"), SONGS("Песни"), PLAYLISTS("Плейлисты"), FOLDERS("Папки"), ARTISTS("Исполнители")
}

// ---------- миниатюры ----------

// ограничиваем кэш миниатюр по памяти, а не по количеству: одна картинка может быть и 20 КБ, и 4 МБ
private val thumbCache = object : LruCache<String, Bitmap>(16 * 1024 * 1024) {
    override fun sizeOf(key: String, value: Bitmap) = value.byteCount
}
private val thumbMiss = java.util.Collections.synchronizedSet(HashSet<String>())

@Composable
fun MediaThumb(uri: Uri, modifier: Modifier, glyph: String, px: Int = 200, title: String? = null, artist: String = "") {
    val context = LocalContext.current
    val key = uri.toString()
    var bmp by remember(key) { mutableStateOf(thumbCache.get(key)) }
    LaunchedEffect(key) {
        if (bmp == null) {
            val b = withContext(Dispatchers.IO) {
                (if (key !in thumbMiss) {
                    if ("/audio/" in key) embeddedArt(context, uri)
                    else runCatching { context.contentResolver.loadThumbnail(uri, Size(px, px), null) }.getOrNull()
                } else null)
                    ?: title?.let { com.example.minimalplayer.art.CoverRepo.cached(context, it, artist) }
            }
            if (b != null) {
                thumbCache.put(key, b)
                bmp = b
            } else {
                thumbMiss.add(key)
                // в файле картинки нет — ищем в интернете для песен, которые сейчас на экране
                if ("/audio/" in key && title != null) {
                    com.example.minimalplayer.art.CoverRepo.findSlowly(context.applicationContext, title, artist)?.let {
                        thumbCache.put(key, it)
                        bmp = it
                    }
                }
            }
        }
    }
    Box(modifier.background(Color.White.copy(alpha = 0.08f)), contentAlignment = Alignment.Center) {
        val b = bmp
        if (b != null) Image(b.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Text(glyph, color = Color.White.copy(alpha = 0.5f), fontSize = 22.sp)
    }
}

// ---------- действия над файлами ----------

internal fun shareUri(context: Context, uri: Uri, mime: String) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = mime
        putExtra(Intent.EXTRA_STREAM, uri)
        clipData = ClipData.newRawUri("", uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    val chooser = Intent.createChooser(send, "Поделиться").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(chooser) }
        .onFailure { Toast.makeText(context, "Не удалось поделиться", Toast.LENGTH_SHORT).show() }
}

private fun openExternal(context: Context, uri: Uri, mime: String) {
    val view = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uri, mime)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching { context.startActivity(Intent.createChooser(view, "Открыть в приложении").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        .onFailure { Toast.makeText(context, "Нет подходящего приложения", Toast.LENGTH_SHORT).show() }
}

private fun menuIconPath(label: String): String = when {
    label.startsWith("Играть") || label.startsWith("Воспроизвести") -> "M8 5 L19 12 L8 19 Z"
    label.startsWith("Открыть") -> "M7 17 L17 7 M9 7 H17 V15"
    label.startsWith("Поделиться") -> "M12 15 V4 M8 8 L12 4 L16 8 M5 12 V18 Q5 20 7 20 H17 Q19 20 19 18 V12"
    label.startsWith("Информация") -> "M12 3 C17 3 21 7 21 12 C21 17 17 21 12 21 C7 21 3 17 3 12 C3 7 7 3 12 3 Z M12 11 V17 M12 7.5 V7.6"
    label.startsWith("Скрыть текст") || label.startsWith("Текст") -> "M5 6 H19 M5 10 H19 M5 14 H15 M5 18 H12"
    label.startsWith("Скрыть") -> "M3 12 C5 8 8 6 12 6 C16 6 19 8 21 12 C19 16 16 18 12 18 C8 18 5 16 3 12 Z M4 4 L20 20"
    label.startsWith("Понравилось") || label.startsWith("Убрать из понрав") ->
        "M12 20 C7 16.5 3.5 13 3.5 9 C3.5 6.5 5.5 4.5 8 4.5 C9.8 4.5 11.2 5.5 12 7 C12.8 5.5 14.2 4.5 16 4.5 C18.5 4.5 20.5 6.5 20.5 9 C20.5 13 17 16.5 12 20 Z"
    label.startsWith("В избранное") || label.startsWith("Убрать из избранного") ->
        "M12 3.5 L14.6 9 L20.5 9.8 L16.2 13.9 L17.3 19.8 L12 16.9 L6.7 19.8 L7.8 13.9 L3.5 9.8 L9.4 9 Z"
    label.startsWith("В плейлист") -> "M4 6 H16 M4 11 H16 M4 16 H11 M17 14 V20 M14 17 H20"
    label.startsWith("Убрать из плейлиста") -> "M4 6 H16 M4 11 H16 M4 16 H11 M14 17 H20"
    label.startsWith("Таймер") -> "M20 14.5 C19 15 17.8 15.3 16.5 15.3 C12 15.3 8.7 12 8.7 7.5 C8.7 6.2 9 5 9.5 4 C6.3 5.2 4 8.3 4 12 C4 16.6 7.6 20 12 20 C15.7 20 18.8 17.7 20 14.5 Z"
    label.startsWith("Запись") -> "M12 7 C15 7 17 9 17 12 C17 15 15 17 12 17 C9 17 7 15 7 12 C7 9 9 7 12 7 Z"
    label.startsWith("Эквалайзер") -> "M6 4 V11 M6 15 V20 M12 4 V6 M12 10 V20 M18 4 V13 M18 17 V20 M4 13 H8 M10 8 H14 M16 15 H20"
    label.startsWith("Субтитры") -> "M5 5 H19 Q21 5 21 7 V17 Q21 19 19 19 H5 Q3 19 3 17 V7 Q3 5 5 5 Z M7 11 H10 M13 11 H17 M7 15 H14"
    else -> "M12 11 V13"
}

/** Тонкий контурный значок пункта меню (поле 24×24). */
@Composable
private fun MenuGlyph(label: String, color: Color, modifier: Modifier = Modifier.size(26.dp)) {
    val path = remember(label) {
        androidx.compose.ui.graphics.vector.PathParser().parsePathString(menuIconPath(label)).toPath()
    }
    androidx.compose.foundation.Canvas(modifier) {
        val k = size.minDimension / 24f
        drawContext.transform.scale(k, k, androidx.compose.ui.geometry.Offset.Zero)
        drawPath(
            path, color,
            style = androidx.compose.ui.graphics.drawscope.Stroke(
                width = 1.8f,
                cap = androidx.compose.ui.graphics.StrokeCap.Round,
                join = androidx.compose.ui.graphics.StrokeJoin.Round
            )
        )
        drawContext.transform.scale(1f / k, 1f / k, androidx.compose.ui.geometry.Offset.Zero)
    }
}

@Composable
internal fun MoreMenu(items: List<Pair<String, () -> Unit>>, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        IconButton(onClick = { open = true }) { Text("⋮", fontSize = 22.sp, color = Color.White) }
        DropdownMenu(
            expanded = open,
            onDismissRequest = { open = false },
            shape = RoundedCornerShape(22.dp),
            containerColor = Color(0xF2241B22),
            tonalElevation = 0.dp,
            shadowElevation = 16.dp,
            border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = 0.12f))
        ) {
            items.forEach { (label, act) ->
                DropdownMenuItem(
                    leadingIcon = { MenuGlyph(label, HubAccent) },
                    text = { Text(label, color = Color.White) },
                    onClick = { open = false; act() }
                )
            }
        }
    }
}

private fun resLabel(v: LocalVideo): String {
    val p = minOf(v.width, v.height)
    return if (p > 0) "${p}P" else "—"
}

// ---------- главный экран библиотеки ----------

@Composable
fun LibraryHub(player: Player?, music: MusicViewModel, onClose: (() -> Unit)? = null, onPlayed: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val uiPrefs = remember { context.getSharedPreferences("ui_state", Context.MODE_PRIVATE) }
    var tab by remember {
        mutableStateOf(runCatching { HubTab.valueOf(uiPrefs.getString("hub_tab", "SONGS").orEmpty()) }.getOrDefault(HubTab.SONGS))
    }
    var detail by rememberSaveable { mutableStateOf<String?>(null) }
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var showSort by remember { mutableStateOf(false) }
    var showEq by remember { mutableStateOf(false) }
    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }

    val audioGranted by music.audioGranted.collectAsState()
    val videoGranted by music.videoGranted.collectAsState()
    val audioLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { music.refresh() }
    val videoLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { music.refresh() }

    BackHandler(enabled = detail != null || showSettings || onClose != null) {
        when {
            detail != null -> detail = null
            showSettings -> showSettings = false
            else -> onClose?.invoke()
        }
    }

    Surface(color = HubBg, contentColor = Color.White, modifier = modifier.fillMaxSize()) {
        if (showSettings) {
            LibrarySettings(music, onBack = { showSettings = false })
            return@Surface
        }
        Column(Modifier.fillMaxSize()) {
            // шапка: потянуть вверх — закрыть
            Row(
                Modifier
                    .fillMaxWidth()
                    .pointerInput(Unit) {
                        var total = 0f
                        detectVerticalDragGestures(
                            onDragStart = { total = 0f },
                            onDragEnd = { if (total < -80f) onClose?.invoke() },
                            onVerticalDrag = { _, d -> total += d }
                        )
                    }
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (detail != null) {
                    IconButton(onClick = { detail = null }) { Text("←", fontSize = 22.sp, color = Color.White) }
                    Text(detailTitle(detail!!), style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                } else {
                    Text("Библиотека", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f).padding(start = 8.dp))
                    IconButton(onClick = { searching = !searching; if (!searching) query = "" }) { Text("🔍", fontSize = 18.sp) }
                    if (tab == HubTab.VIDEO || tab == HubTab.SONGS) {
                        IconButton(onClick = { showSort = true }) { Text("⇅", fontSize = 22.sp, color = Color.White) }
                    }
                    IconButton(onClick = { showEq = true }) { Text("🎚", fontSize = 18.sp) }
                    IconButton(onClick = { showSettings = true }) { Text("⚙", fontSize = 22.sp, color = Color.White) }
                    if (onClose != null) IconButton(onClick = onClose) { Text("▴", fontSize = 22.sp, color = Color.White) }
                }
            }

            if (detail == null) {
                if (searching) {
                    OutlinedTextField(
                        value = query, onValueChange = { query = it }, singleLine = true,
                        placeholder = { Text("Поиск") },
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)
                    )
                }
                Row(
                    Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    HubTab.entries.forEach { t ->
                        FilterChip(
                            selected = tab == t, onClick = { tab = t; uiPrefs.edit().putString("hub_tab", t.name).apply() }, label = { Text(t.label) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = HubAccent, selectedLabelColor = Color.Black,
                                containerColor = HubCard, labelColor = Color.White
                            ),
                            border = null
                        )
                    }
                }
            }

            Box(Modifier.weight(1f).fillMaxWidth()) {
                val d = detail
                if (d != null) {
                    DetailList(player, music, d, onPlayed)
                } else when (tab) {
                    HubTab.VIDEO -> VideoTab(player, music, query, videoGranted, { videoLauncher.launch(MusicScanner.videoPermission()) }, onPlayed)
                    HubTab.SONGS -> SongsTab(player, music, query, audioGranted, { audioLauncher.launch(MusicScanner.audioPermission()) }, onPlayed)
                    HubTab.PLAYLISTS -> PlaylistsTab(music) { detail = it }
                    HubTab.FOLDERS -> FoldersTab(music, audioGranted, { audioLauncher.launch(MusicScanner.audioPermission()) }) { detail = it }
                    HubTab.ARTISTS -> ArtistsTab(music, audioGranted, { audioLauncher.launch(MusicScanner.audioPermission()) }) { detail = it }
                }
            }
        }

        if (showEq) EqDialog(music) { showEq = false }
        if (showSort) {
            val isVideo = tab == HubTab.VIDEO
            val current by (if (isVideo) music.videoSort else music.songSort).collectAsState()
            AlertDialog(
                onDismissRequest = { showSort = false },
                title = { Text("Сортировка") },
                text = {
                    Column {
                        SortMode.entries.forEach { m ->
                            Row(
                                Modifier.fillMaxWidth().clickable {
                                    if (isVideo) music.setVideoSort(m) else music.setSongSort(m)
                                    showSort = false
                                },
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                RadioButton(selected = current == m, onClick = null)
                                Text(m.label, Modifier.padding(start = 12.dp, top = 10.dp, bottom = 10.dp))
                            }
                        }
                    }
                },
                confirmButton = { TextButton(onClick = { showSort = false }) { Text("Закрыть") } }
            )
        }
    }
}

private fun detailTitle(key: String): String = when {
    key == "p:liked" -> "Понравившиеся песни"
    key == "p:recent" -> "Недавно играл"
    key == "p:top" -> "Наиболее воспроизводимые"
    key.startsWith("u:") -> key.removePrefix("u:")
    key.startsWith("f:") -> key.removePrefix("f:").trim('/').substringAfterLast('/').ifBlank { "Корень" }
    key.startsWith("a:") -> key.removePrefix("a:")
    else -> ""
}

@Composable
private fun PermissionCard(text: String, onGrant: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(text, color = Color.White.copy(alpha = 0.7f))
        Button(onClick = onGrant, colors = ButtonDefaults.buttonColors(containerColor = HubAccent, contentColor = Color.Black)) { Text("Разрешить доступ") }
    }
}

// ---------- видео ----------

@Composable
private fun VideoTab(player: Player?, music: MusicViewModel, query: String, granted: Boolean, grant: () -> Unit, onPlayed: () -> Unit) {
    val context = LocalContext.current
    val all by music.videos.collectAsState()
    val grid by music.videoGrid.collectAsState()
    val loading by music.loading.collectAsState()
    var info by remember { mutableStateOf<LocalVideo?>(null) }

    if (!granted) {
        PermissionCard("Разрешите доступ к видео, чтобы показать все ролики телефона", grant)
        return
    }
    val list = remember(all, query) { if (query.isBlank()) all else all.filter { it.title.contains(query, true) } }

    fun menuFor(v: LocalVideo, index: Int): List<Pair<String, () -> Unit>> = listOf(
        "Воспроизвести" to { player?.loadVideos(list, index); onPlayed() },
        "Открыть в другом приложении" to { openExternal(context, v.uri, v.mime) },
        "Поделиться" to { shareUri(context, v.uri, v.mime) },
        "Информация" to { info = v }
    )

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (loading) "Сканирую…" else "${list.size} видео", color = Color.White.copy(alpha = 0.7f), modifier = Modifier.weight(1f))
            TextButton(onClick = { music.setVideoGrid(!grid) }) {
                Text(if (grid) "☰ Список" else "▦ Ячейки", color = HubAccent)
            }
        }
        if (list.isEmpty()) {
            Text("Видео не найдено", color = Color.White.copy(alpha = 0.6f), modifier = Modifier.padding(24.dp))
        } else if (grid) {
            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                modifier = Modifier.fillMaxSize(),
                horizontalArrangement = Arrangement.spacedBy(3.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                gridItemsIndexed(list, key = { _, x -> x.id }) { i, v ->
                    Box(Modifier.aspectRatio(1f).clickable { player?.loadVideos(list, i); onPlayed() }) {
                        MediaThumb(v.uri, Modifier.fillMaxSize(), "▶", 320)
                        Text(
                            formatTime(v.durationMs),
                            fontSize = 11.sp,
                            modifier = Modifier.align(Alignment.BottomStart).padding(4.dp)
                                .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(4.dp)).padding(horizontal = 4.dp)
                        )
                        MoreMenu(menuFor(v, i), Modifier.align(Alignment.TopEnd))
                    }
                }
            }
        } else {
            LazyColumn(Modifier.fillMaxSize()) {
                items(list.size, key = { list[it].id }) { i ->
                    val v = list[i]
                    Row(
                        Modifier.fillMaxWidth().clickable { player?.loadVideos(list, i); onPlayed() }.padding(horizontal = 16.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        MediaThumb(v.uri, Modifier.width(112.dp).height(64.dp).clip(RoundedCornerShape(10.dp)), "▶", 320)
                        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                            Text(v.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
                            Text("${resLabel(v)} | ${formatTime(v.durationMs)}", color = Color.White.copy(alpha = 0.6f), style = MaterialTheme.typography.bodySmall)
                        }
                        MoreMenu(menuFor(v, i))
                    }
                }
            }
        }
    }

    info?.let { v ->
        AlertDialog(
            onDismissRequest = { info = null },
            title = { Text(v.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
            text = {
                Text(
                    "Файл: ${v.fileName}\nПапка: ${v.folder.ifBlank { "—" }}\nРазмер: ${formatSize(v.sizeBytes)}\n" +
                        "Длительность: ${formatTime(v.durationMs)}\nРазрешение: ${v.width}×${v.height}\nТип: ${v.mime}"
                )
            },
            confirmButton = { TextButton(onClick = { info = null }) { Text("ОК") } }
        )
    }
}

// ---------- песни ----------

@Composable
private fun TrackRows(player: Player?, music: MusicViewModel, list: List<LocalTrack>, onPlayed: () -> Unit, playlistName: String? = null) {
    val context = LocalContext.current
    val mine by music.playlists.collectAsState()
    var pick by remember { mutableStateOf<LocalTrack?>(null) }
    pick?.let { t ->
        AlertDialog(
            onDismissRequest = { pick = null },
            title = { Text("Добавить в плейлист") },
            text = {
                Column {
                    if (mine.isEmpty()) Text("Нет плейлистов. Создайте во вкладке «Плейлисты».")
                    mine.keys.forEach { n ->
                        TextButton(onClick = { music.addToPlaylist(n, t.id); pick = null }) { Text(n) }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { pick = null }) { Text("Закрыть") } }
        )
    }
    val liked by music.liked.collectAsState()
    if (list.isEmpty()) {
        Text("Здесь пока пусто", color = Color.White.copy(alpha = 0.6f), modifier = Modifier.padding(24.dp))
        return
    }
    LazyColumn(Modifier.fillMaxSize()) {
        items(list.size, key = { list[it].id }) { i ->
            val t = list[i]
            val isLiked = t.id in liked
            Row(
                Modifier.fillMaxWidth().clickable { player?.loadTracks(list, i); onPlayed() }.padding(horizontal = 16.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                MediaThumb(t.uri, Modifier.size(52.dp).clip(RoundedCornerShape(10.dp)), "♪", 160, t.title, t.artist)
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    Text(t.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
                    Text(
                        "${t.artistKey} · ${formatTime(t.durationMs)}",
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = Color.White.copy(alpha = 0.6f), style = MaterialTheme.typography.bodySmall
                    )
                }
                if (isLiked) Text("♥", color = HubAccent)
                MoreMenu(
                    listOfNotNull(
                        "Играть" to { player?.loadTracks(list, i); onPlayed() },
                        "В плейлист…" to { pick = t },
                        playlistName?.let { n -> "Убрать из плейлиста" to { music.removeFromPlaylist(n, t.id) } },
                        (if (isLiked) "Убрать из понравившихся" else "Понравилось") to { music.toggleLike(t.id) },
                        "Поделиться" to { shareUri(context, t.uri, "audio/*") },
                        "Скрыть" to { music.hide(t.id) }
                    )
                )
            }
        }
    }
}

@Composable
private fun SongsTab(player: Player?, music: MusicViewModel, query: String, granted: Boolean, grant: () -> Unit, onPlayed: () -> Unit) {
    val all by music.tracks.collectAsState()
    val loading by music.loading.collectAsState()
    val skipped by music.filteredOutCount.collectAsState()
    if (!granted) {
        PermissionCard("Разрешите доступ к музыке, чтобы найти все песни телефона", grant)
        return
    }
    val list = remember(all, query) { if (query.isBlank()) all else all.filter { it.title.contains(query, true) || it.artist.contains(query, true) } }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                (if (loading) "Сканирую… " else "") + "${list.size} песен" + if (skipped > 0) " · скрыто фильтром: $skipped" else "",
                color = Color.White.copy(alpha = 0.7f), modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall
            )
        }
        Box(Modifier.weight(1f)) { TrackRows(player, music, list, onPlayed) }
    }
}

// ---------- плейлисты / папки / исполнители ----------

@Composable
private fun PlaylistsTab(music: MusicViewModel, open: (String) -> Unit) {
    val mine by music.playlists.collectAsState()
    var creating by remember { mutableStateOf(false) }
    var newName by remember { mutableStateOf("") }
    val liked by music.likedTracks.collectAsState()
    val recent by music.recentTracks.collectAsState()
    val top by music.topTracks.collectAsState()
    val cards = listOf(
        Triple("p:liked", "♥  Понравившиеся песни", liked.size),
        Triple("p:recent", "🕘  Недавно играл", recent.size),
        Triple("p:top", "🔥  Наиболее воспроизводимые", top.size)
    ) + mine.map { (n, ids) -> Triple("u:$n", "🎼  $n", ids.size) }
    if (creating) {
        AlertDialog(
            onDismissRequest = { creating = false },
            title = { Text("Новый плейлист") },
            text = { OutlinedTextField(value = newName, onValueChange = { newName = it }, singleLine = true, label = { Text("Название") }) },
            confirmButton = { TextButton(onClick = { music.createPlaylist(newName); newName = ""; creating = false }) { Text("Создать") } },
            dismissButton = { TextButton(onClick = { creating = false }) { Text("Отмена") } }
        )
    }
    LazyVerticalGrid(
        columns = GridCells.Fixed(2), modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        gridItems(cards) { (key, title, count) ->
            Surface(color = HubCard, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().aspectRatio(1.2f).clickable { open(key) }) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.SpaceBetween) {
                    Text(title, style = MaterialTheme.typography.titleMedium)
                    Text("$count песен", color = Color.White.copy(alpha = 0.6f), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        item {
            Surface(color = HubCard, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().aspectRatio(1.2f).clickable { creating = true }) {
                Box(contentAlignment = Alignment.Center) { Text("＋  Добавить новый", color = HubAccent, style = MaterialTheme.typography.titleMedium) }
            }
        }
    }
}

@Composable
private fun FoldersTab(music: MusicViewModel, granted: Boolean, grant: () -> Unit, open: (String) -> Unit) {
    val tracks by music.tracks.collectAsState()
    if (!granted) { PermissionCard("Разрешите доступ к музыке", grant); return }
    val groups = remember(tracks) { tracks.groupBy { it.folder }.entries.sortedBy { it.key.lowercase() } }
    if (groups.isEmpty()) { Text("Папок с музыкой нет", color = Color.White.copy(alpha = 0.6f), modifier = Modifier.padding(24.dp)); return }
    LazyColumn(Modifier.fillMaxSize()) {
        items(groups, key = { it.key }) { g ->
            val name = g.key.trim('/').substringAfterLast('/').ifBlank { "Корень" }
            Row(Modifier.fillMaxWidth().clickable { open("f:${g.key}") }.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("📁", fontSize = 26.sp)
                Column(Modifier.weight(1f).padding(start = 14.dp)) {
                    Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("${g.key.ifBlank { "/" }} · ${g.value.size} песен", maxLines = 1, overflow = TextOverflow.Ellipsis, color = Color.White.copy(alpha = 0.55f), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
private fun ArtistsTab(music: MusicViewModel, granted: Boolean, grant: () -> Unit, open: (String) -> Unit) {
    val tracks by music.tracks.collectAsState()
    if (!granted) { PermissionCard("Разрешите доступ к музыке", grant); return }
    val groups = remember(tracks) { tracks.groupBy { it.artistKey }.entries.sortedBy { it.key.lowercase() } }
    if (groups.isEmpty()) { Text("Исполнителей нет", color = Color.White.copy(alpha = 0.6f), modifier = Modifier.padding(24.dp)); return }
    LazyColumn(Modifier.fillMaxSize()) {
        items(groups, key = { it.key }) { g ->
            Row(Modifier.fillMaxWidth().clickable { open("a:${g.key}") }.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                MediaThumb(g.value.first().uri, Modifier.size(48.dp).clip(RoundedCornerShape(24.dp)), "🎤", 120)
                Column(Modifier.weight(1f).padding(start = 14.dp)) {
                    Text(g.key, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("${g.value.size} песен", color = Color.White.copy(alpha = 0.55f), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
private fun DetailList(player: Player?, music: MusicViewModel, key: String, onPlayed: () -> Unit) {
    val tracks by music.tracks.collectAsState()
    val liked by music.likedTracks.collectAsState()
    val recent by music.recentTracks.collectAsState()
    val top by music.topTracks.collectAsState()
    val mine by music.playlists.collectAsState()
    val list = remember(key, tracks, liked, recent, top, mine) {
        when {
            key.startsWith("u:") -> { val ids = mine[key.removePrefix("u:")].orEmpty(); val by = tracks.associateBy { it.id }; ids.mapNotNull { by[it] } }
            key == "p:liked" -> liked
            key == "p:recent" -> recent
            key == "p:top" -> top
            key.startsWith("f:") -> tracks.filter { it.folder == key.removePrefix("f:") }
            key.startsWith("a:") -> tracks.filter { it.artistKey == key.removePrefix("a:") }
            else -> emptyList()
        }
    }
    val plName = if (key.startsWith("u:")) key.removePrefix("u:") else null
    Column(Modifier.fillMaxSize()) {
        if (plName != null) {
            TextButton(onClick = { music.deletePlaylist(plName) }) { Text("Удалить плейлист", color = HubAccent) }
        }
        Box(Modifier.weight(1f)) { TrackRows(player, music, list, onPlayed, plName) }
    }
}

// ---------- настройки ----------

@Composable
private fun LibrarySettings(music: MusicViewModel, onBack: () -> Unit) {
    val pwo by music.playWithOthers.collectAsState()
    val minDur by music.minDurationSec.collectAsState()
    val minSize by music.minSizeMb.collectAsState()
    val skipped by music.filteredOutCount.collectAsState()
    val hiddenList by music.hiddenTracks.collectAsState()
    val skipSil by music.skipSilence.collectAsState()
    val playTime by music.playTimeMs.collectAsState()

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Text("←", fontSize = 22.sp, color = Color.White) }
            Text("Настройки", style = MaterialTheme.typography.titleLarge)
        }
        com.example.minimalplayer.agent.AgentSettings()
        com.example.minimalplayer.agent.ExtraSettings()

        var showEqS by remember { mutableStateOf(false) }
        if (showEqS) EqDialog(music) { showEqS = false }
        Surface(color = HubCard, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().clickable { showEqS = true }) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Эквалайзер", style = MaterialTheme.typography.titleMedium)
                    Text("Рок, поп, джаз и другие пресеты", color = Color.White.copy(alpha = 0.55f), style = MaterialTheme.typography.bodySmall)
                }
                Text("🎚", fontSize = 22.sp)
            }
        }

        Surface(color = HubCard, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) {
                Text("Время игры", style = MaterialTheme.typography.titleMedium)
                val mins = playTime / 60000
                Text("Всего: ${mins / 60} ч ${mins % 60} мин", color = HubAccent)
            }
        }

        Surface(color = HubCard, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Воспроизведение без пауз")
                    Text("Пропускать тишину в записи", color = Color.White.copy(alpha = 0.55f), style = MaterialTheme.typography.bodySmall)
                }
                Switch(checked = skipSil, onCheckedChange = { music.setSkipSilence(it) })
            }
        }

        Surface(color = HubCard, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Играть вместе с другими приложениями")
                    Text("Не останавливать чужой звук при запуске", color = Color.White.copy(alpha = 0.55f), style = MaterialTheme.typography.bodySmall)
                }
                Switch(checked = pwo, onCheckedChange = { music.setPlayWithOthers(it) })
            }
        }

        Surface(color = HubCard, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Фильтр музыки", style = MaterialTheme.typography.titleMedium)
                Text("Не добавлять в «Песни» короткие файлы (голосовые, рингтоны, нарезки)", color = Color.White.copy(alpha = 0.55f), style = MaterialTheme.typography.bodySmall)
                Text("Минимальная длительность")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(0 to "Все", 30 to "30 с", 60 to "60 с").forEach { (v, l) ->
                        FilterChip(selected = minDur == v, onClick = { music.setMinDuration(v) }, label = { Text(l) })
                    }
                }
                Text("Минимальный размер")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(0 to "Все", 1 to "1 МБ", 3 to "3 МБ").forEach { (v, l) ->
                        FilterChip(selected = minSize == v, onClick = { music.setMinSize(v) }, label = { Text(l) })
                    }
                }
                Text("Скрыто фильтром: $skipped", color = HubAccent)
            }
        }

        Surface(color = HubCard, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Скрытые / недавно удалённые (${hiddenList.size})", style = MaterialTheme.typography.titleMedium)
                if (hiddenList.isEmpty()) Text("Нет", color = Color.White.copy(alpha = 0.55f))
                hiddenList.forEach { t ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(t.title, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        TextButton(onClick = { music.unhide(t.id) }) { Text("Показать", color = HubAccent) }
                    }
                }
            }
        }

        Button(
            onClick = { music.refresh() },
            colors = ButtonDefaults.buttonColors(containerColor = HubAccent, contentColor = Color.Black),
            modifier = Modifier.fillMaxWidth()
        ) { Text("Пересканировать телефон") }
    }
}


@Composable
internal fun EqDialog(music: MusicViewModel, onDismiss: () -> Unit) = EqSheet(music, onDismiss)
