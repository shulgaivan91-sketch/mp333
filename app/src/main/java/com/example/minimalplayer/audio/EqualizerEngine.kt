package com.example.minimalplayer.audio

import android.media.audiofx.Equalizer
import kotlin.math.ln

/** Пресет задаётся усилением (дБ) на 5 опорных частотах: 60, 230, 910, 3600, 14000 Гц. */
data class EqPreset(val name: String, val gains: List<Float>)

private val REF_FREQ = listOf(60f, 230f, 910f, 3600f, 14000f)

val EQ_PRESETS = listOf(
    EqPreset("Обычный", listOf(0f, 0f, 0f, 0f, 0f)),
    EqPreset("Рок", listOf(5f, 3f, -1f, 3f, 5f)),
    EqPreset("Поп", listOf(-1f, 2f, 4f, 2f, -1f)),
    EqPreset("Джаз", listOf(3f, 2f, -2f, 2f, 4f)),
    EqPreset("Классика", listOf(3f, 2f, 0f, 2f, 3f)),
    EqPreset("Танцы", listOf(6f, 4f, 0f, 3f, 4f)),
    EqPreset("Хип-хоп", listOf(5f, 4f, 0f, 1f, 3f)),
    EqPreset("Бас", listOf(7f, 5f, 0f, 0f, 0f)),
    EqPreset("Вокал", listOf(-2f, -1f, 3f, 4f, 1f))
)

const val EQ_CUSTOM = "Свой"
val EQ_FREQ_LABELS = listOf("60", "230", "910", "3.6к", "14к")

/**
 * Строка настройки: "Рок", "Свой:5,3,-1,3,5"; "!" в начале — эквалайзер выключен.
 */
fun eqPresetByName(name: String): EqPreset {
    val n = name.removePrefix("!")
    if (n.startsWith("$EQ_CUSTOM:")) {
        val g = n.substringAfter(':').split(',').mapNotNull { it.trim().toFloatOrNull() }
        if (g.size == 5) return EqPreset(EQ_CUSTOM, g)
    }
    return EQ_PRESETS.firstOrNull { it.name == n } ?: EQ_PRESETS[0]
}

fun eqEnabled(name: String): Boolean = !name.startsWith("!")
fun eqIsActive(name: String): Boolean = eqEnabled(name) && eqPresetByName(name).gains.any { it != 0f }
fun eqEncode(enabled: Boolean, preset: EqPreset): String {
    val body = if (preset.name == EQ_CUSTOM) "$EQ_CUSTOM:" + preset.gains.joinToString(",") { "%.1f".format(java.util.Locale.US, it) } else preset.name
    return (if (enabled) "" else "!") + body
}

/** Усиление в дБ на произвольной частоте: линейная интерполяция по логарифму частоты. */
private fun EqPreset.gainAt(freqHz: Float): Float {
    if (freqHz <= REF_FREQ.first()) return gains.first()
    if (freqHz >= REF_FREQ.last()) return gains.last()
    for (i in 0 until REF_FREQ.size - 1) {
        val a = REF_FREQ[i]
        val b = REF_FREQ[i + 1]
        if (freqHz in a..b) {
            val t = (ln(freqHz) - ln(a)) / (ln(b) - ln(a))
            return gains[i] + (gains[i + 1] - gains[i]) * t
        }
    }
    return 0f
}

class EqualizerEngine {
    private var eq: Equalizer? = null
    private var session = 0
    private var current: EqPreset = EQ_PRESETS[0]
    private var on = true

    fun bind(sessionId: Int) {
        if (sessionId <= 0) return
        if (sessionId == session && eq != null) return
        release()
        eq = runCatching { Equalizer(0, sessionId) }.getOrNull()
        session = sessionId
        apply()
    }

    fun setPreset(name: String) {
        current = eqPresetByName(name)
        on = eqEnabled(name)
        apply()
    }

    private fun apply() {
        val e = eq ?: return
        runCatching {
            val range = e.bandLevelRange
            for (b in 0 until e.numberOfBands) {
                val hz = e.getCenterFreq(b.toShort()) / 1000f
                val level = ((if (on) current.gainAt(hz) else 0f) * 100f).toInt().coerceIn(range[0].toInt(), range[1].toInt())
                e.setBandLevel(b.toShort(), level.toShort())
            }
            e.enabled = on
        }
    }

    fun release() {
        runCatching { eq?.release() }
        eq = null
        session = 0
    }
}
