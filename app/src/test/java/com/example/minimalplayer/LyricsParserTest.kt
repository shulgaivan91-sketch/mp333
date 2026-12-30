package com.example.minimalplayer

import com.example.minimalplayer.lyrics.LyricsRepo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsParserTest {
    @Test
    fun parsesTimedLinesAndSorts() {
        val lrc = "[00:12.50]Вторая\n[00:01.00]Первая\n[00:20.00][00:40.00]Припев\n"
        val lyrics = LyricsRepo.parse(lrc)
        assertNotNull(lyrics)
        assertTrue(lyrics!!.synced)
        assertEquals(listOf(1000L, 12500L, 20000L, 40000L), lyrics.lines.map { it.timeMs })
        assertEquals("Первая", lyrics.lines[0].text)
        assertEquals("Припев", lyrics.lines.last().text)
    }

    @Test
    fun parsesPlainTextWhenNoTimestamps() {
        val lyrics = LyricsRepo.parse("Первая строка\nВторая строка")
        assertNotNull(lyrics)
        assertFalse(lyrics!!.synced)
        assertEquals(2, lyrics.lines.size)
        assertEquals("Первая строка", lyrics.lines[0].text)
    }

    @Test
    fun stripsMetadataAndEmptyInput() {
        assertNull(LyricsRepo.parse("[ar:Исполнитель]\n[ti:Название]"))
        assertNull(LyricsRepo.parse(""))
    }

    @Test
    fun parsesEnhancedWordTimings() {
        val lyrics = LyricsRepo.parse("[00:01.00]<00:01.00>Привет <00:02.00>мир<00:03.00>")
        assertNotNull(lyrics)
        val line = lyrics!!.lines[0]
        assertEquals("Привет мир", line.text)
        assertEquals(2, line.words.size)
        assertEquals(1000L, line.words[0].startMs)
        assertEquals(2000L, line.words[0].endMs)
    }
}
