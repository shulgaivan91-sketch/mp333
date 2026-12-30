package com.example.minimalplayer

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.minimalplayer.agent.VoiceAgentService
import com.example.minimalplayer.music.MusicScanner
import com.example.minimalplayer.music.MusicViewModel
import androidx.compose.runtime.collectAsState
import com.example.minimalplayer.music.toMediaItem
import com.example.minimalplayer.ui.DynamicBackground
import com.example.minimalplayer.ui.MainPlayerNavigationShell
import com.example.minimalplayer.ui.Onboarding
import com.example.minimalplayer.ui.PlayerViewModel
import com.example.minimalplayer.ui.rememberArtTheme
import com.example.minimalplayer.ui.rememberMediaController
import com.example.minimalplayer.ui.rememberPlaybackService
import com.example.minimalplayer.ui.rememberPlayerUi

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        super.onCreate(savedInstanceState)
        setContent { AppRoot() }
    }

    /**
     * Если помощника включили и не поставили на паузу, поднимаем его снова.
     * По умолчанию микрофон выключен: Егор включается только осознанно (онбординг или настройки).
     */
    override fun onResume() {
        super.onResume()
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        if (prefs.getLong("agent_paused_until", 0L) > System.currentTimeMillis()) return
        val on = prefs.getBoolean("agent_on", false)
        if (on && !VoiceAgentService.active &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        ) runCatching { ContextCompat.startForegroundService(this, Intent(this, VoiceAgentService::class.java)) }
    }
}

@Composable
private fun AppRoot() {
    val context = LocalContext.current
    val vm: PlayerViewModel = viewModel()
    val music: MusicViewModel = viewModel()
    val controller by rememberMediaController()
    val service by rememberPlaybackService()
    val ui by rememberPlayerUi(controller)
    val art = rememberArtTheme(ui)
    val accent by animateColorAsState(art.accent, tween(1100), label = "accent")

    val appPrefs = remember { context.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE) }
    var onboarding by remember { mutableStateOf(!appPrefs.getBoolean("onboarding_done", false)) }
    // выбран ли уже голосовой помощник (на онбординге или раньше): до решения микрофон не спрашиваем
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        runCatching { context.startService(Intent(context, PlaybackService::class.java)) }
        service?.refreshVisualizer()
        music.refresh()
    }

    LaunchedEffect(onboarding) {
        // пока идёт онбординг, разрешения не спрашиваем; микрофон в первый пакет не входит
        if (onboarding) return@LaunchedEffect
        val wanted = buildList {
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
            add(Manifest.permission.READ_PHONE_STATE)
            add(MusicScanner.audioPermission())
            add(MusicScanner.videoPermission())
        }.distinct().filter { ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED }
        if (wanted.isNotEmpty()) permLauncher.launch(wanted.toTypedArray())
    }

    LaunchedEffect(service) { service?.refreshVisualizer() }

    val lastRecorded = remember { arrayOf("") }
    LaunchedEffect(ui.mediaUri, ui.isPlaying) {
        if (ui.isPlaying && ui.mediaUri.contains("/audio/") && ui.mediaUri != lastRecorded[0]) {
            lastRecorded[0] = ui.mediaUri
            ui.mediaUri.substringAfterLast('/').toLongOrNull()?.let { music.recordPlay(it) }
        }
    }

    // запоминаем последнее воспроизведённое, чтобы при запуске не было пустого экрана
    val lastPrefs = remember { context.getSharedPreferences("last_media", android.content.Context.MODE_PRIVATE) }
    LaunchedEffect(ui.title, ui.streamUrl, ui.mediaUri, ui.hasMedia) {
        if (ui.hasMedia && (ui.streamUrl.isNotBlank() || ui.mediaUri.isNotBlank())) {
            lastPrefs.edit()
                .putString("title", ui.title).putString("subtitle", ui.subtitle)
                .putString("stream", ui.streamUrl).putString("media", ui.mediaUri)
                .putString("art", ui.artworkUri).putLong("pos", 0L).apply()
        }
    }
    LaunchedEffect(ui.positionMs / 5000, ui.mediaUri) {
        if (ui.mediaUri.isNotBlank() && ui.isPlaying) lastPrefs.edit().putLong("pos", ui.positionMs).apply()
    }
    var restored by remember { mutableStateOf(false) }
    var restoredAudio by remember { mutableStateOf("") }
    val allTracks by music.tracks.collectAsState()
    var appliedSort by remember { mutableStateOf(music.songSort.value) }
    LaunchedEffect(allTracks) {
        val sort = music.songSort.value
        if (sort == appliedSort) return@LaunchedEffect
        appliedSort = sort
        val c = controller ?: return@LaunchedEffect
        if (c.mediaItemCount != allTracks.size || allTracks.isEmpty()) return@LaunchedEffect
        val uriKey = com.example.minimalplayer.playlist.EXTRA_MEDIA_URI
        val current = c.currentMediaItem?.mediaMetadata?.extras?.getString(uriKey)
        val i = allTracks.indexOfFirst { it.uri.toString() == current }
        if (i < 0) return@LaunchedEffect
        val cur = c.currentMediaItemIndex
        c.removeMediaItems(cur + 1, c.mediaItemCount)
        c.removeMediaItems(0, cur)
        c.addMediaItems(0, allTracks.subList(0, i).map { it.toMediaItem() })
        c.addMediaItems(allTracks.subList(i + 1, allTracks.size).map { it.toMediaItem() })
    }
    // после перезапуска возвращаем вокруг песни всю очередь, не прерывая её
    LaunchedEffect(restoredAudio, allTracks) {
        val c = controller ?: return@LaunchedEffect
        if (restoredAudio.isBlank() || allTracks.isEmpty() || c.mediaItemCount != 1) return@LaunchedEffect
        if (c.currentMediaItem?.mediaMetadata?.extras?.getString(com.example.minimalplayer.playlist.EXTRA_MEDIA_URI) != restoredAudio) return@LaunchedEffect
        val i = allTracks.indexOfFirst { it.uri.toString() == restoredAudio }
        if (i >= 0) {
            c.addMediaItems(0, allTracks.subList(0, i).map { it.toMediaItem() })
            c.addMediaItems(allTracks.subList(i + 1, allTracks.size).map { it.toMediaItem() })
        }
        restoredAudio = ""
    }
    LaunchedEffect(controller) {
        val c = controller ?: return@LaunchedEffect
        if (restored) return@LaunchedEffect
        restored = true
        kotlinx.coroutines.delay(700)
        if (c.currentMediaItem != null) return@LaunchedEffect
        val stream = lastPrefs.getString("stream", "").orEmpty()
        val media = lastPrefs.getString("media", "").orEmpty()
        val src = media.ifBlank { stream }
        if (src.isBlank()) return@LaunchedEffect
        val extras = Bundle().apply {
            if (stream.isNotBlank()) putString(com.example.minimalplayer.playlist.EXTRA_STREAM_URL, stream)
            if (media.isNotBlank()) putString(com.example.minimalplayer.playlist.EXTRA_MEDIA_URI, media)
        }
        val item = androidx.media3.common.MediaItem.Builder()
            .setUri(src)
            .setMediaMetadata(
                androidx.media3.common.MediaMetadata.Builder()
                    .setTitle(lastPrefs.getString("title", ""))
                    .setArtist(lastPrefs.getString("subtitle", "")?.ifBlank { null })
                    .setArtworkUri(lastPrefs.getString("art", null)?.let { android.net.Uri.parse(it) })
                    .setExtras(extras)
                    .build()
            )
            .apply { if (src.contains(".m3u8", true)) setMimeType(androidx.media3.common.MimeTypes.APPLICATION_M3U8) }
            .build()
        c.setMediaItem(item, if (media.isNotBlank()) lastPrefs.getLong("pos", 0L) else 0L)
        if (media.isNotBlank()) c.prepare()
        if ("/audio/" in media) restoredAudio = media
    }
    LaunchedEffect(ui.isPlaying) {
        while (ui.isPlaying) { kotlinx.coroutines.delay(5000); music.addPlayTime(5000) }
    }
    val eqName by music.eqPreset.collectAsState()
    LaunchedEffect(service, eqName) { service?.setEqPreset(eqName) }
    val skipSil by music.skipSilence.collectAsState()
    LaunchedEffect(service, skipSil) { service?.setSkipSilence(skipSil) }
    val pwo by music.playWithOthers.collectAsState()
    LaunchedEffect(service, pwo) { service?.setPlayWithOthers(pwo) }

    val scheme = darkColorScheme(
        primary = accent,
        onPrimary = Color.Black,
        secondary = accent,
        onSecondary = Color.Black,
        tertiary = accent,
        primaryContainer = accent.copy(alpha = 0.25f),
        onPrimaryContainer = Color.White,
        secondaryContainer = accent.copy(alpha = 0.28f),
        onSecondaryContainer = Color.White
    )

    MaterialTheme(colorScheme = scheme) {
        CompositionLocalProvider(LocalContentColor provides Color.White) {
            Box(Modifier.fillMaxSize().background(Color.Black)) {
                DynamicBackground(art, ui, service)
                MainPlayerNavigationShell(controller, ui, art, service, vm, music)
                if (onboarding) Onboarding(onDone = { onboarding = false })
            }
        }
    }
}
