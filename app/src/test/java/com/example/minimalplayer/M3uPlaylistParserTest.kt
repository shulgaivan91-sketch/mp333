package com.example.minimalplayer

import com.example.minimalplayer.playlist.M3uPlaylistParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

class M3uPlaylistParserTest {
    private fun parse(text: String) = M3uPlaylistParser.parse(ByteArrayInputStream(text.toByteArray()))

    @Test
    fun parsesExtinfAttributesAndGroups() {
        val m3u = listOf(
            "#EXTM3U",
            "#EXTINF:-1 tvg-id=\"ch1\" tvg-name=\"Первый\" tvg-logo=\"http://logo\" group-title=\"ТВ\",Первый канал",
            "https://example.com/1.m3u8",
            "#EXTINF:-1,Эхо Москвы",
            "#EXTGRP:Радио",
            "https://example.com/radio.mp3"
        ).joinToString("\n")
        val list = parse(m3u)
        assertEquals(2, list.size)
        assertEquals("Первый канал", list[0].name)
        assertEquals("ch1", list[0].tvgId)
        assertEquals("http://logo", list[0].logoUrl)
        assertEquals("ТВ", list[0].group)
        assertEquals("https://example.com/1.m3u8", list[0].streamUrl)
        assertFalse(list[0].isRadio)
        // #EXTGRP действует на следующий канал
        assertEquals("Эхо Москвы", list[1].name)
        assertEquals("Радио", list[1].group)
        assertTrue(list[1].isRadio)
    }

    @Test
    fun understandsCommaInsideQuotedAttribute() {
        val m3u = "#EXTINF:-1 group-title=\"Кино, сериалы\",Фильмовый канал\nhttps://example.com/f.m3u8\n"
        val list = parse(m3u)
        assertEquals(1, list.size)
        assertEquals("Фильмовый канал", list[0].name)
        assertEquals("Кино, сериалы", list[0].group)
    }

    @Test
    fun skipsLinesWithoutExtinfAndHandlesBom() {
        val m3u = "\uFEFF#EXTM3U\n#EXTINF:-1,Канал\nhttps://example.com/a.ts\nhttps://example.com/orphan.ts\n"
        val list = parse(m3u)
        assertEquals(1, list.size)
        assertEquals("Канал", list[0].name)
        assertEquals("https://example.com/a.ts", list[0].streamUrl)
    }
}
