package com.example.minimalplayer.agent

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

/** Распознаватель Google для команд: понимает речь лучше маленькой модели. Вызывать из главного потока. */
class CloudSpeech(
    private val context: Context,
    private val onText: (text: String, confidence: Float) -> Unit,
    private val onFail: () -> Unit
) : RecognitionListener {
    private val main = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var active = false
    private var errors = 0
    private val again = Runnable { start() }

    // сам Егор тоже числится распознавателем (так требует Android), поэтому выбираем Google явно
    private val google: ComponentName? by lazy {
        context.packageManager.queryIntentServices(Intent(RecognitionService.SERVICE_INTERFACE), 0)
            .map { it.serviceInfo }
            .filter { it.packageName.startsWith("com.google.") }
            .sortedByDescending { it.packageName == "com.google.android.googlequicksearchbox" }
            .firstOrNull()?.let { ComponentName(it.packageName, it.name) }
    }

    val available get() = google != null
    /** Человек начал говорить: таймер сна сбрасывается. */
    var onVoice: () -> Unit = {}

    private val audio = context.getSystemService(android.media.AudioManager::class.java)
    private val muted = HashSet<Int>()

    private fun mutePrefs() = context.applicationContext.getSharedPreferences(MUTE_PREFS, Context.MODE_PRIVATE)

    /** Глушим сигнал Google: он играет в этих потоках. Если идёт музыка, её поток не трогаем. */
    private fun mute(on: Boolean) {
        if (on) {
            val streams = listOf(android.media.AudioManager.STREAM_SYSTEM, android.media.AudioManager.STREAM_NOTIFICATION) +
                (if (audio.isMusicActive) emptyList() else listOf(android.media.AudioManager.STREAM_MUSIC))
            for (stream in streams) {
                if (stream in muted || audio.isStreamMute(stream)) continue
                val done = runCatching {
                    audio.adjustStreamVolume(stream, android.media.AudioManager.ADJUST_MUTE, 0)
                }.isSuccess
                if (done) muted += stream
            }
            // запоминаем, что именно заглушили: если процесс умрёт, звук вернём при следующем запуске
            if (muted.isNotEmpty()) mutePrefs().edit().putStringSet(MUTE_KEY, muted.map { it.toString() }.toSet()).apply()
        } else {
            for (stream in muted.toList()) {
                runCatching {
                    audio.adjustStreamVolume(stream, android.media.AudioManager.ADJUST_UNMUTE, 0)
                }
                muted -= stream
            }
            mutePrefs().edit().remove(MUTE_KEY).apply()
        }
    }

    fun listen() {
        active = true
        main.removeCallbacks(again)
        // даём Vosk время отпустить микрофон
        main.postDelayed(again, 350)
    }

    fun stop() {
        active = false
        main.removeCallbacks(again)
        recognizer?.cancel()
        mute(false)
    }

    fun destroy() {
        stop()
        recognizer?.destroy()
        recognizer = null
    }

    private fun start() {
        if (!active) return
        runCatching {
            val r = recognizer ?: SpeechRecognizer.createSpeechRecognizer(context, google).also {
                it.setRecognitionListener(this)
                recognizer = it
            }
            mute(true)
            r.startListening(
                Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ru-RU")
                    .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            )
        }.onFailure { fail() }
    }

    private fun fail() {
        stop()
        onFail()
    }

    override fun onResults(results: Bundle?) {
        if (!active) return
        errors = 0
        val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
        val confidence = results?.getFloatArray(SpeechRecognizer.CONFIDENCE_SCORES)?.firstOrNull() ?: -1f
        if (text.isNullOrBlank()) listen() else {
            active = false
            mute(false)
            onText(text, confidence)
        }
    }

    override fun onError(error: Int) {
        if (!active) return
        // тишина — не ошибка: разговор длится, пока его не закончат
        val silence = error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
        // нет сети — сразу переходим на офлайн-модель, разговор не прерывается
        val offline = error == SpeechRecognizer.ERROR_NETWORK || error == SpeechRecognizer.ERROR_NETWORK_TIMEOUT
        if (offline || (!silence && ++errors >= 4)) return fail()
        if (!silence) recognizer?.cancel()
        listen()
    }

    override fun onReadyForSpeech(params: Bundle?) {}
    override fun onBeginningOfSpeech() {}
    override fun onRmsChanged(rmsdB: Float) {}
    override fun onBufferReceived(buffer: ByteArray?) {}
    override fun onEndOfSpeech() {}
    override fun onPartialResults(partialResults: Bundle?) {
        if (!partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().isNullOrBlank()) onVoice()
    }
    override fun onEvent(eventType: Int, params: Bundle?) {}

    companion object {
        private const val MUTE_PREFS = "cloud_mute"
        private const val MUTE_KEY = "streams"

        /**
         * Возвращает звук уведомлений, если прошлый запуск не успел разглушить потоки
         * (например, процесс убили прямо во время прослушивания Google).
         */
        fun restoreMuted(context: Context) {
            runCatching {
                val prefs = context.applicationContext.getSharedPreferences(MUTE_PREFS, Context.MODE_PRIVATE)
                val saved = prefs.getStringSet(MUTE_KEY, null) ?: return
                val audio = context.applicationContext.getSystemService(android.media.AudioManager::class.java)
                saved.forEach { stream ->
                    stream.toIntOrNull()?.let {
                        runCatching { audio.adjustStreamVolume(it, android.media.AudioManager.ADJUST_UNMUTE, 0) }
                    }
                }
                prefs.edit().remove(MUTE_KEY).apply()
            }
        }
    }
}
