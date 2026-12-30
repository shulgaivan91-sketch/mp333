package com.example.minimalplayer

import android.app.PendingIntent
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.example.minimalplayer.audio.CallAndFocusGuard
import com.example.minimalplayer.audio.VisualizerEngine
import com.example.minimalplayer.audio.VolumeController
import com.example.minimalplayer.recording.RadioStreamRecorder
import com.example.minimalplayer.sleep.SleepTimerController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

sealed interface ReconnectStatus {
    data object Idle : ReconnectStatus
    data object Connected : ReconnectStatus
    data class Reconnecting(val attempt: Int, val delayMs: Long, val reason: String) : ReconnectStatus
    data class Failed(val message: String) : ReconnectStatus
}

fun friendlyReason(e: PlaybackException): String {
    val http = (e.cause as? androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException)?.responseCode
    return when {
        http == 401 || http == 403 -> "Трансляция закрыта: доступ запрещён или канал недоступен в вашем регионе (код $http)."
        http == 404 || http == 410 -> "Канал больше не вещает: адрес трансляции не найден (код $http)."
        http != null && http >= 500 -> "Сервер канала сейчас не работает (код $http). Попробуйте позже."
        e.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
            e.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ->
            "Сервер канала не отвечает. Канал отключён, перегружен или закрыт для вашей сети."
        e.errorCode == PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED -> "Канал использует небезопасное соединение, которое запрещено."
        e.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED ||
            e.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED ||
            e.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
            e.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED ->
            "Канал вещает в формате, который не удалось прочитать."
        e.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED ||
            e.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
            e.errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ->
            "Телефон не смог показать этот поток: формат не поддерживается."
        e.errorCode == PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND -> "Файл не найден: возможно, он был удалён или перемещён."
        else -> "Канал сейчас недоступен."
    }
}

class StreamReconnectManager(
    private val scope: CoroutineScope,
    private val playerProvider: () -> Player?,
    private val onStatus: (ReconnectStatus) -> Unit
) {
    private var job: Job? = null
    private var attempts = 0
    private var userPaused = false

    fun onMediaChanged() { cancel(); attempts = 0; onStatus(ReconnectStatus.Idle) }

    fun onPlayWhenReady(playWhenReady: Boolean) {
        userPaused = !playWhenReady
        if (userPaused) { cancel(); attempts = 0; onStatus(ReconnectStatus.Idle) }
    }

    fun onPlaying(isPlaying: Boolean) {
        if (isPlaying) { cancel(); attempts = 0; onStatus(ReconnectStatus.Connected) }
    }

    fun onError(error: PlaybackException) {
        val player = playerProvider() ?: return
        val scheme = player.currentMediaItem?.localConfiguration?.uri?.scheme?.lowercase()
        val isNetwork = scheme == "http" || scheme == "https" || scheme == "rtsp"
        if (userPaused || !isNetwork) { onStatus(ReconnectStatus.Failed(friendlyReason(error))); return }

        if (attempts >= 4) { onStatus(ReconnectStatus.Failed(friendlyReason(error))); return }
        val delayMs = (2_000L shl attempts.coerceAtMost(4)).coerceAtMost(30_000L)
        attempts++
        onStatus(ReconnectStatus.Reconnecting(attempts, delayMs, friendlyReason(error)))
        job?.cancel()
        job = scope.launch {
            delay(delayMs)
            playerProvider()?.let { it.seekToDefaultPosition(); it.prepare(); it.play() }
        }
    }

    fun cancel() { job?.cancel(); job = null }
    fun destroy() = cancel()
}

class PlaybackService : MediaSessionService() {

    inner class ServiceBinder : Binder() {
        fun getService(): PlaybackService = this@PlaybackService
    }

    private val binder = ServiceBinder()
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var mediaSession: MediaSession? = null
    private var exoPlayer: ExoPlayer? = null
    private var autoplayListener: android.content.SharedPreferences.OnSharedPreferenceChangeListener? = null
    private var reconnect: StreamReconnectManager? = null
    private var callGuard: CallAndFocusGuard? = null

    lateinit var recorder: RadioStreamRecorder
        private set
    /** Единственный владелец громкости: помощник, таймер сна и видео больше не перетирают друг друга. */
    val volume = VolumeController { value -> exoPlayer?.volume = value }
    val sleepTimer = SleepTimerController(serviceScope, volume, { exoPlayer?.pause() })
    val visualizer = VisualizerEngine()
    val equalizer = com.example.minimalplayer.audio.EqualizerEngine()

    private val _reconnectStatus = MutableStateFlow<ReconnectStatus>(ReconnectStatus.Idle)
    val reconnectStatus: StateFlow<ReconnectStatus> = _reconnectStatus.asStateFlow()
    private val _inCall = MutableStateFlow(false)
    val inCall: StateFlow<Boolean> = _inCall.asStateFlow()

    @OptIn(UnstableApi::class)
    override fun onCreate() {
        super.onCreate()
        recorder = RadioStreamRecorder(applicationContext)

        val http = DefaultHttpDataSource.Factory()
            .setUserAgent("MinimalPlayer/1.0 (Android)")
            .setConnectTimeoutMs(20_000)
            .setReadTimeoutMs(25_000)
            .setAllowCrossProtocolRedirects(true)

        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(20_000, 60_000, 3_500, 6_000)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

        val player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(this).setDataSourceFactory(DefaultDataSource.Factory(this, http)))
            .setLoadControl(loadControl)
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
                /* handleAudioFocus = */ true
            )
            .setHandleAudioBecomingNoisy(true)
            .build()
        exoPlayer = player
        player.volume = volume.volume
        equalizer.bind(player.audioSessionId)

        val manager = StreamReconnectManager(serviceScope, { exoPlayer }) { _reconnectStatus.value = it }
        reconnect = manager

        val guard = CallAndFocusGuard(
            context = applicationContext,
            playerProvider = { exoPlayer },
            autoResumeAfterCall = false,
            onCallStateChanged = { _inCall.value = it }
        )
        callGuard = guard
        player.addListener(guard.playerListener)
        val settings = getSharedPreferences("settings", MODE_PRIVATE)
        fun applyAutoplay() {
            val video = player.currentMediaItem?.localConfiguration?.uri?.toString()?.contains("/video/") == true
            player.pauseAtEndOfMediaItems = video && !settings.getBoolean("video_autoplay", false)
        }
        autoplayListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> applyAutoplay() }
        settings.registerOnSharedPreferenceChangeListener(autoplayListener)
        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = applyAutoplay()
        })
        guard.start()

        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                manager.onPlaying(isPlaying)
                visualizer.setActive(isPlaying)
            }
            override fun onPlayerError(error: PlaybackException) = manager.onError(error)
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) = manager.onPlayWhenReady(playWhenReady)
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = manager.onMediaChanged()
            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                visualizer.bind(applicationContext, audioSessionId)
                equalizer.bind(audioSessionId)
                visualizer.setActive(player.isPlaying)
            }
        })

        val pi = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        mediaSession = MediaSession.Builder(this, player)
            .setSessionActivity(pi)
            .setCallback(object : MediaSession.Callback {
                @OptIn(UnstableApi::class)
                override fun onConnect(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo
                ): MediaSession.ConnectionResult {
                    // пускаем только своё приложение, систему (уведомление, экран блокировки,
                    // кнопки наушников), Bluetooth и автомобильные/носимые контроллеры
                    val allowed = controller.packageName == packageName ||
                        controller.uid == android.os.Process.myUid() ||
                        controller.uid == android.os.Process.SYSTEM_UID ||
                        controller.uid == 0 ||
                        controller.uid == 1002 || // Bluetooth (AVRCP)
                        controller.packageName in TRUSTED_CONTROLLERS ||
                        session.isMediaNotificationController(controller) ||
                        session.isAutomotiveController(controller) ||
                        session.isAutoCompanionController(controller)
                    return if (allowed) MediaSession.ConnectionResult.AcceptedResultBuilder(session).build()
                    else MediaSession.ConnectionResult.reject()
                }
            })
            .build()
    }

    fun setEqPreset(name: String) = equalizer.setPreset(name)

    fun setSkipSilence(enabled: Boolean) { exoPlayer?.skipSilenceEnabled = enabled }

    /** «Играть вместе с другими приложениями»: true = не забирать аудиофокус. */
    fun setPlayWithOthers(enabled: Boolean) {
        exoPlayer?.setAudioAttributes(
            AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
            !enabled
        )
    }

    /** Вызывать после выдачи RECORD_AUDIO, чтобы подключить анализатор спектра. */
    fun refreshVisualizer() {
        val p = exoPlayer ?: return
        visualizer.bind(applicationContext, p.audioSessionId)
        visualizer.setActive(p.isPlaying)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        callGuard?.start()
        return super.onStartCommand(intent, flags, startId)
    }

    override fun onBind(intent: Intent?): IBinder? =
        if (intent?.action == MediaSessionService.SERVICE_INTERFACE) super.onBind(intent) else binder

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (recorder.isRecording || sleepTimer.isRunning) return
        val p = mediaSession?.player
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0) stopSelf()
    }

    private companion object {
        /** Внешние плееры, которым точно можно управлять музыкой (Android Auto, Ассистент, часы). */
        val TRUSTED_CONTROLLERS = setOf(
            "com.android.systemui",
            "android",
            "com.google.android.projection.gearhead",
            "com.google.android.googlequicksearchbox",
            "com.google.android.wearable.app",
            "com.google.android.apps.wear.companion"
        )
    }

    override fun onDestroy() {
        callGuard?.stop()
        callGuard = null
        sleepTimer.release()
        visualizer.release()
        equalizer.release()
        recorder.release()
        reconnect?.destroy()
        reconnect = null
        mediaSession?.run {
            player.release()
            release()
            mediaSession = null
        }
        exoPlayer = null
        serviceScope.cancel()
        super.onDestroy()
    }
}
