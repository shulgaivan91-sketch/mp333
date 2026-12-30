package com.example.minimalplayer

import com.example.minimalplayer.audio.VolumeController
import com.example.minimalplayer.sleep.SleepTimerController
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class VolumeAndSleepTimerTest {
    @Test
    fun volumeMultipliesBaseDuckFadeAndMute() {
        val applied = ArrayList<Float>()
        val v = VolumeController { applied += it }
        assertEquals(1f, v.volume, 0f)
        v.setDuck(0.05f)
        assertEquals(0.05f, v.volume, 0.0001f)
        v.setFade(0.5f)
        assertEquals(0.025f, v.volume, 0.0001f)
        v.setMuted(true)
        assertEquals(0f, v.volume, 0f)
        v.setMuted(false)
        v.setFade(1f)
        v.setDuck(1f)
        assertEquals(1f, v.volume, 0f)
        assertEquals(1f, applied.last(), 0f)
    }

    @Test
    fun volumeClampsAndResetRestoresEverything() {
        val applied = ArrayList<Float>()
        val v = VolumeController { applied += it }
        v.setDuck(5f)
        assertEquals(1f, v.volume, 0f)
        v.setDuck(-1f)
        assertEquals(0f, v.volume, 0f)
        v.setDuck(0.05f)
        v.setFade(0.1f)
        v.setMuted(true)
        v.reset()
        assertEquals(1f, v.volume, 0f)
        assertEquals(1f, applied.last(), 0f)
        assertFalse(v.isDucked)
        assertFalse(v.isFading)
    }

    @Test
    fun sleepTimerFadesAtTheEndAndPauses() = runTest {
        val applied = ArrayList<Float>()
        val volume = VolumeController { applied += it }
        var finished = 0
        val timer = SleepTimerController(this, volume, { finished++ }, fadeOutDurationMs = 2_000L, tickStepMs = 1_000L)
        timer.startTimer(15_000L)
        runCurrent()
        assertTrue(timer.isRunning)

        // до 12 секунд затухание ещё не начинается: остаётся 3 секунды при окне 2
        advanceTimeBy(12_000L)
        runCurrent()
        assertTrue(timer.isRunning)
        assertEquals(1f, volume.volume, 0f)

        // на 13-й секунде остаётся 2 секунды — плавно гасим
        advanceTimeBy(1_000L)
        runCurrent()
        advanceTimeBy(500L)
        runCurrent()
        assertTrue("громкость должна уменьшаться", volume.volume < 1f)

        // через 15 секунд — пауза и возврат громкости
        advanceTimeBy(5_000L)
        runCurrent()
        assertFalse(timer.isRunning)
        assertEquals(1, finished)
        assertEquals(1f, volume.volume, 0f)
    }

    @Test
    fun sleepTimerCancelRestoresVolume() = runTest {
        val applied = ArrayList<Float>()
        val volume = VolumeController { applied += it }
        var finished = 0
        val timer = SleepTimerController(this, volume, { finished++ }, fadeOutDurationMs = 2_000L, tickStepMs = 1_000L)
        timer.startTimer(5_000L)
        runCurrent()
        advanceTimeBy(3_500L)
        runCurrent()
        assertTrue(timer.isRunning)
        assertTrue(volume.volume < 1f)
        timer.cancelTimer()
        assertFalse(timer.isRunning)
        assertEquals(1f, volume.volume, 0f)
        assertEquals(0, finished)
    }

    @Test
    fun sleepTimerAddMinutesKeepsRemainingTime() = runTest {
        val volume = VolumeController { }
        val timer = SleepTimerController(this, volume, { }, fadeOutDurationMs = 2_000L, tickStepMs = 1_000L)
        timer.startTimer(60_000L)
        runCurrent()
        advanceTimeBy(10_000L)
        runCurrent()
        timer.addMinutes(5)
        runCurrent()
        val state = timer.state.value
        assertTrue(state is com.example.minimalplayer.sleep.SleepTimerState.Running)
        val remaining = (state as com.example.minimalplayer.sleep.SleepTimerState.Running).remainingMs
        assertTrue("остаток должен учитывать прошедшее время: $remaining", remaining in 349_000L..351_000L)
        timer.cancelTimer()
    }
}
