package com.example.minimalplayer

import com.example.minimalplayer.audio.EQ_CUSTOM
import com.example.minimalplayer.audio.EQ_PRESETS
import com.example.minimalplayer.audio.EqPreset
import com.example.minimalplayer.audio.eqEncode
import com.example.minimalplayer.audio.eqEnabled
import com.example.minimalplayer.audio.eqIsActive
import com.example.minimalplayer.audio.eqPresetByName
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EqTest {
    @Test
    fun findsPresetByNameAndFallsBackToFlat() {
        assertEquals("Рок", eqPresetByName("Рок").name)
        assertEquals(EQ_PRESETS[0].name, eqPresetByName("Такого нет").name)
        assertEquals("Обычный", eqPresetByName("!Обычный").name)
    }

    @Test
    fun decodesCustomPreset() {
        val p = eqPresetByName("Свой:5,3,-1,3,5")
        assertEquals(EQ_CUSTOM, p.name)
        assertEquals(listOf(5f, 3f, -1f, 3f, 5f), p.gains)
    }

    @Test
    fun decodesGarbageCustomPresetToFlat() {
        val p = eqPresetByName("Свой:5,3")
        assertEquals(EQ_PRESETS[0].name, p.name)
    }

    @Test
    fun encodesAndDecodesRoundTrip() {
        val custom = EqPreset(EQ_CUSTOM, listOf(5f, 3f, -1f, 3f, 5f))
        val encoded = eqEncode(true, custom)
        assertEquals(custom.gains, eqPresetByName(encoded).gains)
        assertTrue(eqEnabled(encoded))
        val off = eqEncode(false, EqPreset("Рок", listOf(5f, 3f, -1f, 3f, 5f)))
        assertFalse(eqEnabled(off))
        assertFalse(eqIsActive(off))
        assertTrue(eqIsActive("Рок"))
        assertFalse(eqIsActive("Обычный"))
    }
}
