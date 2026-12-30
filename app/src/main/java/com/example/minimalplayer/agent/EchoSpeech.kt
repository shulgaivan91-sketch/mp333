package com.example.minimalplayer.agent

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.Handler
import android.os.Looper
import org.vosk.Recognizer
import org.vosk.android.RecognitionListener
import java.io.IOException
import kotlin.concurrent.thread

/** Микрофон с подавлением эха: так имя лучше слышно поверх своей же музыки. */
class EchoSpeech(
    private val recognizer: Recognizer,
    private val rate: Int,
    /** Второй распознаватель знает только имя: поэтому слышит его и сквозь музыку. */
    private val wake: Recognizer,
    private val name: String,
    private val onWake: () -> Unit,
    /** Имя услышано без музыки: следующую фразу считаем обращённой к нам. */
    private val onNamed: () -> Unit,
    private val onInterrupt: () -> Unit
) {
    /** Что Егор сейчас говорит вслух; пустая строка — молчит. */
    @Volatile var speaking = ""
    @Volatile var music = false
    /** Микрофон отдан распознавателю Google. */
    @Volatile var released = false
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var running = false
    @Volatile private var paused = false
    private var worker: Thread? = null

    /** Поток распознавания действительно жив (а не умер молча из-за занятого микрофона). */
    fun isRunning(): Boolean = running && worker?.isAlive == true

    @SuppressLint("MissingPermission")
    fun startListening(listener: RecognitionListener) {
        if (running) return
        running = true
        worker = thread(name = "egor-mic") {
            val buffer = ShortArray(rate / 5)
            var mic: Mic? = null
            var source = -1
            var skipped = false
            var quietUntil = 0L
            var lastSwitch = 0L
            var failures = 0
            // о сбое сообщаем один раз за серию, а не каждые полсекунды
            fun reportError(e: Exception) {
                if (failures == 1) main.post { if (running) listener.onError(e) }
            }
            try {
                while (running) {
                    // открыли камеру, включили музыку или освободили микрофон — берём его заново
                    if (released) {
                        mic?.close()
                        mic = null
                        source = -1
                        skipped = true
                        Thread.sleep(100)
                        continue
                    }
                    val want = wanted()
                    // не дёргаем источник чаще чем раз в 1,5 секунды: переключение дорогое
                    if (mic == null || (want != source && System.currentTimeMillis() - lastSwitch > 1500)) {
                        mic?.close()
                        mic = null
                        source = want
                        lastSwitch = System.currentTimeMillis()
                        try {
                            mic = Mic(source)
                            failures = 0
                        } catch (e: Exception) {
                            mic = null
                            failures++
                            reportError(if (e is IOException) e else IOException(e.message ?: "Микрофон занят"))
                            // микрофон занят другим приложением — ждём и пробуем снова, поток не умирает
                            Thread.sleep(minOf(1000L * failures, 5000L))
                            continue
                        }
                    }
                    val read = try {
                        mic?.record?.read(buffer, 0, buffer.size) ?: -1
                    } catch (e: Exception) {
                        -1
                    }
                    if (read < 0) {
                        mic?.close()
                        mic = null
                        source = -1
                        failures++
                        reportError(IOException("Ошибка чтения микрофона"))
                        Thread.sleep(minOf(1000L * failures, 5000L))
                        continue
                    }
                    if (paused) { skipped = true; continue }
                    // после паузы не склеиваем старую фразу с новой
                    if (skipped) { recognizer.reset(); skipped = false }
                    val said = speaking
                    if (said.isNotEmpty()) {
                        // перебивает любая новая фраза: слова, которых Егор сам сейчас не произносит
                        val json = org.json.JSONObject(if (recognizer.acceptWaveForm(buffer, read)) recognizer.result else recognizer.partialResult)
                        val words = json.optString("partial", json.optString("text")).split(" ").filter { it.length > 1 }
                        val alien = words.filter { it !in said }
                        if (alien.size >= 3 || alien.any { it == "стоп" || it == "хватит" || it == name }) {
                            speaking = ""
                            recognizer.reset()
                            main.post { if (running) onInterrupt() }
                        }
                        skipped = true
                        continue
                    }
                    if (!music) {
                        val heard = if (wake.acceptWaveForm(buffer, read)) wake.result else wake.partialResult
                        if (name in heard) {
                            wake.reset()
                            main.post { if (running) onNamed() }
                        }
                    }
                    if (music && System.currentTimeMillis() > quietUntil) {
                        val heard = if (wake.acceptWaveForm(buffer, read)) wake.result else wake.partialResult
                        if ("\"$name\"" in heard || " $name" in heard || "$name " in heard) {
                            quietUntil = System.currentTimeMillis() + 8000
                            wake.reset()
                            // команду слушаем с чистого листа, уже на приглушённой музыке
                            recognizer.reset()
                            main.post { if (running) onWake() }
                            continue
                        }
                    }
                    if (recognizer.acceptWaveForm(buffer, read)) {
                        val result = recognizer.result
                        main.post { if (running) listener.onResult(result) }
                    } else {
                        val partial = recognizer.partialResult
                        main.post { if (running) listener.onPartialResult(partial) }
                    }
                }
            } catch (e: Exception) {
                main.post { listener.onError(e) }
            } finally {
                mic?.close()
            }
        }
    }

    /** С камерой эхоподавление мешает: такой режим Android не даёт делить с камерой. */
    private fun wanted() = if ((music || speaking.isNotEmpty()) && ControlService.instance?.cameraOpen != true)
        MediaRecorder.AudioSource.VOICE_COMMUNICATION else MediaRecorder.AudioSource.VOICE_RECOGNITION

    @SuppressLint("MissingPermission")
    private inner class Mic(source: Int) {
        val record: AudioRecord
        private val echo: AcousticEchoCanceler?
        private val noise: NoiseSuppressor?

        init {
            val format = AudioFormat.Builder().setSampleRate(rate)
                .setChannelMask(AudioFormat.CHANNEL_IN_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build()
            val size = maxOf(rate / 5 * 2, AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT))
            val builder = AudioRecord.Builder().setAudioSource(source).setAudioFormat(format).setBufferSizeInBytes(size * 2)
            // разрешаем записывать одновременно с другим приложением
            if (Build.VERSION.SDK_INT >= 30) builder.setPrivacySensitive(false)
            record = builder.build()
            if (record.state != AudioRecord.STATE_INITIALIZED) {
                record.release()
                throw IOException("Микрофон занят")
            }
            val withEcho = source == MediaRecorder.AudioSource.VOICE_COMMUNICATION
            echo = if (withEcho && AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(record.audioSessionId) else null
            noise = if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(record.audioSessionId) else null
            echo?.enabled = true
            noise?.enabled = true
            record.startRecording()
        }

        fun close() {
            runCatching { record.stop() }
            echo?.release()
            noise?.release()
            record.release()
        }
    }

    fun setPause(value: Boolean) { paused = value }

    fun stop() {
        running = false
        worker?.join(1000)
        worker = null
    }

    fun shutdown() = stop()
}
