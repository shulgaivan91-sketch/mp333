package com.example.minimalplayer

import com.example.minimalplayer.agent.parseNumbers
import com.example.minimalplayer.agent.swipeDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CommandParsingTest {
    @Test
    fun swipeDirectionNamesFingerMovement() {
        assertEquals("up", swipeDirection("свайп вверх"))
        assertEquals("down", swipeDirection("свайп вниз"))
        assertEquals("left", swipeDirection("свайп влево"))
        assertEquals("right", swipeDirection("смахни вправо"))
        assertEquals("up", swipeDirection("свайп"))
        assertEquals("left", swipeDirection("смахни налево"))
        assertNull(swipeDirection("включи музыку"))
        assertNull(swipeDirection(""))
    }

    @Test
    fun swipeDirectionInvertsScrollDirection() {
        // «листай вверх» — это смотреть выше, значит палец едет вниз
        assertEquals("down", swipeDirection("листай вверх"))
        assertEquals("up", swipeDirection("листай вниз"))
        assertEquals("up", swipeDirection("листай"))
        assertEquals("right", swipeDirection("пролистай влево"))
        assertEquals("left", swipeDirection("прокрути вправо"))
    }

    @Test
    fun parseNumbersCombinesTensAndUnits() {
        assertEquals(listOf(23, 30), parseNumbers(listOf("двадцать", "три", "тридцать")))
        assertEquals(listOf(7), parseNumbers(listOf("семь")))
        assertEquals(listOf(30), parseNumbers(listOf("час", "тридцать")))
        assertEquals(listOf(0, 10), parseNumbers(listOf("ноль", "десять")))
        assertEquals(listOf(2, 5), parseNumbers(listOf("две", "и", "пять")))
        assertEquals(listOf(11), parseNumbers(listOf("одиннадцать")))
        assertEquals(listOf(21), parseNumbers(listOf("двадцать", "одну")))
        assertTrue(parseNumbers(emptyList()).isEmpty())
    }
}
