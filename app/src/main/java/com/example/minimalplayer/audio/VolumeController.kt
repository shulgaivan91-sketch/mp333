package com.example.minimalplayer.audio

/**
 * Единственный владелец громкости плеера.
 *
 * Раньше громкость писали сразу трое (голосовой помощник, таймер сна и просмотр видео) и перетирали
 * друг друга. Теперь у каждого своя «ручка», а итоговая громкость считается как
 * база × приглушение Егора × затухание таймера сна × выключатель звука.
 */
class VolumeController(private val applyVolume: (Float) -> Unit) {
    private var base = 1f
    private var duck = 1f
    private var fade = 1f
    private var muted = false

    val volume: Float get() = (base * duck * fade * if (muted) 0f else 1f).coerceIn(0f, 1f)
    val isDucked: Boolean get() = duck < 1f
    val isFading: Boolean get() = fade < 1f

    /** Приглушение, пока Егор слушает или говорит (например 0.05). */
    fun setDuck(value: Float) {
        duck = value.coerceIn(0f, 1f)
        publish()
    }

    /** Плавное затухание таймера сна: 1 — полная громкость, 0 — тишина. */
    fun setFade(value: Float) {
        fade = value.coerceIn(0f, 1f)
        publish()
    }

    /** Кнопка «без звука» в просмотре видео. */
    fun setMuted(value: Boolean) {
        muted = value
        publish()
    }

    fun setBase(value: Float) {
        base = value.coerceIn(0f, 1f)
        publish()
    }

    /** Вернуть всё как было: новый трек, конец разговора, ошибка. */
    fun reset() {
        duck = 1f
        fade = 1f
        muted = false
        publish()
    }

    private fun publish() = applyVolume(volume)
}
