package com.example.minimalplayer

import com.example.minimalplayer.subs.SubParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SubParserTest {
    @Test
    fun parsesSrtWithTagsAndPlaces() {
        val raw = listOf(
            "1",
            "00:00:01,500 --> 00:00:03,000",
            "<i>Привет</i> мир",
            "",
            "2",
            "00:00:04,250 --> 00:00:05,000",
            "Вторая строка"
        ).joinToString("\n")
        val cues = SubParser.parse(raw)
        assertEquals(2, cues.size)
        assertEquals(1500L, cues[0].startMs)
        assertEquals(3000L, cues[0].endMs)
        assertEquals("Привет мир", cues[0].text)
        assertEquals(4250L, cues[1].startMs)
    }

    @Test
    fun parsesVttShortTimestamps() {
        val raw = "WEBVTT\n\n00:01.000 --> 00:02.500\nПривет\n"
        val cues = SubParser.parse(raw)
        assertEquals(1, cues.size)
        assertEquals(1000L, cues[0].startMs)
        assertEquals(2500L, cues[0].endMs)
        assertEquals("Привет", cues[0].text)
    }

    @Test
    fun skipsBlocksWithoutTiming() {
        assertEquals(0, SubParser.parse("просто текст\n\nбез времени").size)
    }

    @Test
    fun findsCueAtPositionByBinarySearch() {
        val raw = "1\n00:00:01,000 --> 00:00:02,000\nраз\n\n2\n00:00:05,000 --> 00:00:06,000\nдва\n"
        val cues = SubParser.parse(raw)
        assertNotNull(SubParser.at(cues, 1500))
        assertEquals("раз", SubParser.at(cues, 1500)?.text)
        assertNotNull(SubParser.at(cues, 2000))
        assertNull(SubParser.at(cues, 3000))
        assertEquals("два", SubParser.at(cues, 5000)?.text)
        assertNull(SubParser.at(cues, 100))
    }

    @Test
    fun sortsCuesByStartTime() {
        val raw = "1\n00:00:05,000 --> 00:00:06,000\nвторой\n\n2\n00:00:01,000 --> 00:00:02,000\nпервый\n"
        val cues = SubParser.parse(raw)
        assertEquals(listOf("первый", "второй"), cues.map { it.text })
        assertTrue(cues[0].startMs < cues[1].startMs)
    }
}
