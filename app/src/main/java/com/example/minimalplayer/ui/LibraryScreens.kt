package com.example.minimalplayer.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.Player
import com.example.minimalplayer.epg.ChannelSearchResult
import com.example.minimalplayer.epg.EpgSyncPreferences
import com.example.minimalplayer.epg.EpgSyncScheduler
import com.example.minimalplayer.epg.SearchMatchKind
import com.example.minimalplayer.epg.resolveNowNext
import com.example.minimalplayer.epg.searchChannelsAndEpg
import com.example.minimalplayer.playlist.loadChannels

private const val EPG_BASE = "https://epgshare01.online/epgshare01/"
private val EPG_PRESETS = listOf(
    "Спорт (США)" to EPG_BASE + "epg_ripper_US_SPORTS1.xml.gz",
    "США" to EPG_BASE + "epg_ripper_US2.xml.gz",
    "Британия" to EPG_BASE + "epg_ripper_UK1.xml.gz",
    "Германия" to EPG_BASE + "epg_ripper_DE1.xml.gz",
    "Франция" to EPG_BASE + "epg_ripper_FR1.xml.gz",
    "Испания" to EPG_BASE + "epg_ripper_ES1.xml.gz",
    "Италия" to EPG_BASE + "epg_ripper_IT1.xml.gz",
    "Турция" to EPG_BASE + "epg_ripper_TR1.xml.gz",
    "Al Jazeera" to EPG_BASE + "epg_ripper_ALJAZEERA1.xml.gz"
)

private const val NO_GROUP = "Без категории"

private enum class Section(val label: String) { TV("📺 ТВ"), RADIO("📻 Радио"), FAV("★ Избранное") }

private val CAT_RU = mapOf(
    "News" to "Новости", "Sports" to "Спорт", "Music" to "Музыка", "Movies" to "Кино", "Series" to "Сериалы",
    "Kids" to "Детские", "Entertainment" to "Развлечения", "General" to "Общие", "Documentary" to "Документальные",
    "Education" to "Образование", "Religious" to "Религия", "Comedy" to "Комедия", "Lifestyle" to "Стиль жизни",
    "Culture" to "Культура", "Weather" to "Погода", "Cooking" to "Кулинария", "Travel" to "Путешествия",
    "Science" to "Наука", "Animation" to "Мультфильмы", "Business" to "Бизнес", "Outdoor" to "Природа",
    "Relax" to "Релакс", "Family" to "Семейные", "Legislative" to "Парламент", "Classic" to "Классика",
    "Auto" to "Авто", "Shop" to "Магазины", "Public" to "Общественные", "Undefined" to "Без категории", "Interactive" to "Интерактив"
)
private fun catLabel(c: String) = CAT_RU[c] ?: c
private fun cats(group: String?): List<String> = (group ?: "").split(';', ',').map { it.trim() }.filter { it.isNotEmpty() }
private val CAT_FIRST = listOf("News", "Sports", "Music", "Movies", "Series", "Kids", "Entertainment", "Documentary")

@Composable
fun ChannelsScreen(player: Player?, vm: PlayerViewModel, onPlayed: () -> Unit = {}, initialSection: Int = 0, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val channels by vm.channels.collectAsState()
    val sources by vm.sources.collectAsState()
    val epg by vm.epg.collectAsState()
    val load by vm.loadState.collectAsState()

    var customUrl by rememberSaveable { mutableStateOf("") }
    var customName by rememberSaveable { mutableStateOf("") }
    var customKind by rememberSaveable { mutableStateOf(SourceKind.AUTO) }
    var epgUrl by rememberSaveable { mutableStateOf(EpgSyncPreferences(context).epgUrl) }
    var query by rememberSaveable { mutableStateOf("") }
    val uiPrefs = remember { context.getSharedPreferences("ui_state", android.content.Context.MODE_PRIVATE) }
    var section by remember {
        mutableStateOf(runCatching { Section.valueOf(uiPrefs.getString("ch_section", "TV").orEmpty()) }.getOrDefault(Section.TV))
    }
    var showSources by rememberSaveable { mutableStateOf(false) }

    var onlyWorking by rememberSaveable { mutableStateOf(false) }
    val russian = vm.russianUrls.value

    var cat by remember { mutableStateOf(uiPrefs.getString("ch_cat", null)) }
    val sectionList = remember(channels, section) {
        when (section) {
            Section.RADIO -> channels.filter { it.isRadio }
            Section.TV -> channels.filter { !it.isRadio }
            Section.FAV -> channels.filter { it.isFavorite }
        }
    }
    val catList = remember(sectionList) {
        val counts = HashMap<String, Int>()
        sectionList.forEach { ch -> cats(ch.group).distinct().forEach { counts[it] = (counts[it] ?: 0) + 1 } }
        val pri = CAT_FIRST.filter { it in counts }
        pri + counts.keys.filter { it !in pri }.sortedByDescending { counts[it] }.take(25)
    }
    val dead = if (onlyWorking) StreamCheck.results.filterValues { !it }.keys.toSet() else emptySet()
    val results = remember(sectionList, epg, query, cat, russian, dead) {
        val base = sectionList.filter { ch ->
            ch.streamUrl !in dead && when (cat) {
                null -> true
                "RUS" -> ch.streamUrl in russian || ch.name.any { it in 'А'..'я' }
                else -> cats(ch.group).any { it == cat }
            }
        }
        if (query.isBlank()) base.map { ChannelSearchResult(it, null, SearchMatchKind.CHANNEL_NAME) }
        else searchChannelsAndEpg(query, base, epg)
    }

    Column(modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Эфир", style = MaterialTheme.typography.headlineSmall, color = Color.White, modifier = Modifier.weight(1f))
            TextButton(onClick = { showSources = !showSources }) {
                Text(if (showSources) "Скрыть ▴" else "Источники ▾", color = Color.White.copy(alpha = 0.85f))
            }
        }

        if (showSources) {
            Surface(color = Color.Black.copy(alpha = 0.32f), contentColor = Color.White, shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth().weight(1f)) {
                Column(
                    Modifier.padding(14.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("Готовые источники (нажмите — загрузятся)", style = MaterialTheme.typography.labelLarge)
                    SOURCE_PRESETS.chunked(2).forEach { row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            row.forEach { p ->
                                SourceButton(
                                    label = p.label,
                                    loading = vm.busyPreset.value == p.label,
                                    done = sources.any { it.title == p.title },
                                    failed = vm.failedPreset.value == p.label,
                                    enabled = load !is LoadState.Loading,
                                    modifier = Modifier.weight(1f)
                                ) { vm.loadPreset(p) }
                            }
                            if (row.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }
                    when (val l = load) {
                        is LoadState.Loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                        is LoadState.Error -> Text(l.message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                        LoadState.Idle -> Unit
                    }

                    HorizontalDivider(color = Color.White.copy(alpha = 0.2f))
                    Text("Добавить свою ссылку M3U", style = MaterialTheme.typography.labelLarge)
                    OutlinedTextField(
                        value = customName, onValueChange = { customName = it }, singleLine = true,
                        label = { Text("Название (необязательно)") }, modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = customUrl, onValueChange = { customUrl = it }, singleLine = true,
                        label = { Text("Ссылка https://…m3u") }, modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SourceKind.entries.forEach { k ->
                            FilterChip(
                                selected = customKind == k, onClick = { customKind = k },
                                label = { Text(when (k) { SourceKind.AUTO -> "Авто"; SourceKind.TV -> "ТВ"; SourceKind.RADIO -> "Радио" }) }
                            )
                        }
                    }
                    Button(
                        onClick = {
                            vm.loadPlaylist(customUrl.trim().trimEnd(')'), customName, customKind)
                            customUrl = ""; customName = ""
                        },
                        enabled = customUrl.isNotBlank() && load !is LoadState.Loading,
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Добавить") }

                    if (sources.isNotEmpty()) {
                        HorizontalDivider(color = Color.White.copy(alpha = 0.2f))
                        Text("Мои источники", style = MaterialTheme.typography.labelLarge)
                        sources.forEach { s ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(s.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(s.url, maxLines = 1, overflow = TextOverflow.Ellipsis, color = Color.White.copy(alpha = 0.5f), style = MaterialTheme.typography.bodySmall)
                                }
                                TextButton(onClick = { vm.deleteSource(s.id) }) { Text("✕", color = Color.White) }
                            }
                        }
                    }

                    HorizontalDivider(color = Color.White.copy(alpha = 0.2f))
                    Text("Телепрограмма (EPG)", style = MaterialTheme.typography.labelLarge)
                    Text("Готовые телепрограммы (нажмите — подставится ссылка):", style = MaterialTheme.typography.bodySmall)
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        EPG_PRESETS.forEach { (n, u) ->
                            AssistChip(onClick = { epgUrl = u }, label = { Text(n) })
                        }
                    }
                    OutlinedTextField(
                        value = epgUrl, onValueChange = { epgUrl = it }, singleLine = true,
                        label = { Text("Ссылка на EPG (XMLTV, можно .gz)") }, modifier = Modifier.fillMaxWidth()
                    )
                    EpgButton(context, epgUrl) {
                        EpgSyncScheduler.schedulePeriodic(context, epgUrl, EpgSyncPreferences.DEFAULT_HOURS)
                        EpgSyncScheduler.syncNow(context, epgUrl)
                    }
                }
            }
        }

        if (!showSources) {
        OutlinedTextField(
            value = query, onValueChange = { query = it }, singleLine = true,
            label = { Text("Поиск по каналам и передачам") }, modifier = Modifier.fillMaxWidth()
        )
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Section.entries.forEach { s ->
                FilterChip(selected = section == s, onClick = { section = s; cat = null; uiPrefs.edit().putString("ch_section", s.name).remove("ch_cat").apply() }, label = { Text(s.label) })
            }
        }
        FilterChip(selected = onlyWorking, onClick = { onlyWorking = !onlyWorking }, label = { Text("Скрыть неработающие") })
        if (catList.isNotEmpty()) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(selected = cat == null, onClick = { cat = null; uiPrefs.edit().remove("ch_cat").apply() }, label = { Text("Все категории") })
                if (section != Section.RADIO) FilterChip(selected = cat == "RUS", onClick = { cat = "RUS"; uiPrefs.edit().putString("ch_cat", "RUS").apply() }, label = { Text("🇷🇺 На русском") })
                catList.forEach { c ->
                    FilterChip(selected = cat == c, onClick = { cat = c; uiPrefs.edit().putString("ch_cat", c).apply() }, label = { Text(catLabel(c)) })
                }
            }
        }
        Text("${results.size} шт.", color = Color.White.copy(alpha = 0.6f), style = MaterialTheme.typography.bodySmall)

        if (results.isEmpty()) {
            Text(
                if (channels.isEmpty()) "Пока пусто. Откройте «Источники» и нажмите на готовый список или добавьте свою ссылку." else "Ничего не найдено",
                color = Color.White.copy(alpha = 0.6f),
                modifier = Modifier.padding(top = 24.dp)
            )
        }

        LazyColumn(Modifier.fillMaxSize()) {
            itemsIndexed(results, key = { _, r -> r.channel.id }) { index, r ->
                val ch = r.channel
                val prog = r.programme ?: resolveNowNext(ch.tvgId, epg).current
                val now = System.currentTimeMillis()
                val progLine = prog?.let {
                    val prefix = when {
                        r.kind == SearchMatchKind.UPCOMING_PROGRAMME -> "В ${formatClock(it.startEpochMs)}: "
                        it.startEpochMs <= now -> "Сейчас: "
                        else -> "Далее ${formatClock(it.startEpochMs)}: "
                    }
                    prefix + it.title
                }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable {
                            player?.loadChannels(results.map { it.channel }, index)
                            onPlayed()
                        }
                        .padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    LaunchedEffect(ch.streamUrl) { StreamCheck.check(ch.streamUrl) }
                    Column(Modifier.weight(1f)) {
                        val alive = StreamCheck.results[ch.streamUrl]
                        Text(
                            when (alive) { true -> "● работает"; false -> "● не отвечает"; null -> "○ проверяю…" },
                            color = when (alive) { true -> Color(0xFF66BB6A); false -> Color(0xFFEF5350); null -> Color.Gray },
                            style = MaterialTheme.typography.labelSmall
                        )
                        Text(ch.name, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                        Text(
                            (ch.group ?: NO_GROUP) + if (ch.isRadio) " • Радио" else " • ТВ",
                            color = Color.White.copy(alpha = 0.6f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodySmall
                        )
                        if (progLine != null) {
                            Text(
                                progLine, color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                    TextButton(onClick = { vm.toggleFavorite(ch) }) {
                        Text(if (ch.isFavorite) "★" else "☆", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleLarge, fontSize = 29.sp)
                    }
                }
            }
            item { Spacer(Modifier.height(16.dp)) }
        }
        }
    }
}
