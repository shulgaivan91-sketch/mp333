package com.example.minimalplayer.audio

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.audiofx.Visualizer
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

const val VIZ_BARS = 32

/** Настоящий спектр звука через android.media.audiofx.Visualizer (нужен RECORD_AUDIO). */
class VisualizerEngine {
    private var viz: Visualizer? = null
    private var sessionId = C.AUDIO_SESSION_ID_UNSET
    private var active = false

    @Volatile var levels: FloatArray = FloatArray(VIZ_BARS)
        private set
    val hasData = MutableStateFlow(false)

    private val listener = object : Visualizer.OnDataCaptureListener {
        override fun onWaveFormDataCapture(v: Visualizer?, waveform: ByteArray?, samplingRate: Int) {}

        override fun onFftDataCapture(v: Visualizer?, fft: ByteArray?, samplingRate: Int) {
            if (fft == null) return
            val half = fft.size / 2
            if (half < 4) return
            val prev = levels
            val next = FloatArray(VIZ_BARS)
            for (b in 0 until VIZ_BARS) {
                val lo = 1 + (((b.toFloat() / VIZ_BARS).pow(2f)) * (half - 2)).toInt()
                val hi = max(lo + 1, 1 + ((((b + 1f) / VIZ_BARS).pow(2f)) * (half - 2)).toInt())
                var m = 0f
                for (k in lo until min(hi, half)) {
                    val re = fft[2 * k].toFloat()
                    val im = fft[2 * k + 1].toFloat()
                    m = max(m, sqrt(re * re + im * im))
                }
                val v1 = (m / 120f).coerceIn(0f, 1f).pow(0.7f)
                next[b] = max(v1, prev[b] * 0.8f)
            }
            levels = next
        }
    }

    fun bind(context: Context, session: Int) {
        if (session == C.AUDIO_SESSION_ID_UNSET || session == 0) return
        if (viz != null && session == sessionId) return
        release()
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (!granted) return
        sessionId = session
        viz = runCatching {
            Visualizer(session).apply {
                val r = Visualizer.getCaptureSizeRange()
                captureSize = 1024.coerceIn(r[0], r[1])
                setDataCaptureListener(listener, Visualizer.getMaxCaptureRate() / 2, false, true)
                enabled = active
            }
        }.getOrNull()
        hasData.value = viz != null
    }

    fun setActive(isActive: Boolean) {
        active = isActive
        runCatching { viz?.enabled = isActive }
        if (!isActive) levels = FloatArray(VIZ_BARS)
    }

    fun release() {
        runCatching { viz?.enabled = false }
        runCatching { viz?.release() }
        viz = null
        sessionId = C.AUDIO_SESSION_ID_UNSET
        hasData.value = false
        levels = FloatArray(VIZ_BARS)
    }
}
