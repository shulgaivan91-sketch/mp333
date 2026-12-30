package com.example.minimalplayer.sleep

import com.example.minimalplayer.audio.VolumeController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

sealed interface SleepTimerState {
    data object Inactive : SleepTimerState
    data class Running(val remainingMs: Long, val isFadingOut: Boolean) : SleepTimerState
}

/**
 * Таймер сна: плавно гасит громкость через [VolumeController] (не трогая приглушение Егора
 * и кнопку «без звука») и в конце ставит музыку на паузу.
 */
class SleepTimerController(
    private val scope: CoroutineScope,
    private val volume: VolumeController,
    /** Чем закончить: обычно `{ exoPlayer?.pause() }`. */
    private val onFinish: () -> Unit,
    private val fadeOutDurationMs: Long = 15_000L,
    private val tickStepMs: Long = 1_000L
) {
    private var timerJob: Job? = null

    private val _state = MutableStateFlow<SleepTimerState>(SleepTimerState.Inactive)
    val state: StateFlow<SleepTimerState> = _state.asStateFlow()
    val isRunning: Boolean get() = _state.value is SleepTimerState.Running

    fun startTimer(durationMs: Long) {
        cancelTimer()
        if (durationMs <= 0L) return

        val fadeMs = fadeOutDurationMs.coerceAtMost(durationMs).coerceAtLeast(1L)
        timerJob = scope.launch {
            var remaining = durationMs
            while (remaining > 0L) {
                val fading = remaining <= fadeMs
                if (fading) volume.setFade((remaining.toFloat() / fadeMs).coerceIn(0f, 1f))
                _state.value = SleepTimerState.Running(remaining, fading)
                // вне затухания достаточно одного тика в секунду, во время затухания — плавнее
                val step = remaining.coerceAtMost(if (fading) 200L else tickStepMs)
                delay(step)
                remaining -= step
            }
            onFinish()
            volume.setFade(1f)
            _state.value = SleepTimerState.Inactive
            timerJob = null
        }
    }

    fun addMinutes(extraMinutes: Int) {
        val current = _state.value
        val base = if (current is SleepTimerState.Running) current.remainingMs else 0L
        startTimer(base + extraMinutes * 60_000L)
    }

    fun cancelTimer() {
        timerJob?.cancel()
        timerJob = null
        volume.setFade(1f)
        _state.value = SleepTimerState.Inactive
    }

    fun release() = cancelTimer()
}
