package com.example.minimalplayer

import com.example.minimalplayer.epg.EpgProgramme
import com.example.minimalplayer.epg.SearchMatchKind
import com.example.minimalplayer.epg.XmlTvParser
import com.example.minimalplayer.epg.resolveNowNext
import com.example.minimalplayer.epg.searchChannelsAndEpg
import com.example.minimalplayer.playlist.PlaylistChannel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EpgLogicTest {
    @Test
    fun parseTimeReadsXmlTvWithOffset() {
        assertEquals(1735732800000L, XmlTvParser.parseTime("20250101120000 +0000"))
        assertEquals(1735722000000L, XmlTvParser.parseTime("20250101120000 +0300"))
        assertNotNull(XmlTvParser.parseTime("20250101120000"))
        assertNull(XmlTvParser.parseTime("мусор"))
        assertNull(XmlTvParser.parseTime(""))
    }

    @Test
    fun resolveNowNextFindsCurrentAndNext() {
        val list = mapOf(
            "one" to listOf(
                EpgProgramme("one", "A", 100, 200),
                EpgProgramme("one", "B", 200, 300)
            )
        )
        val nn = resolveNowNext("one", list, 150)
        assertEquals("A", nn.current?.title)
        assertEquals("B", nn.next?.title)
        assertNull(resolveNowNext("one", list, 50).current)
        assertEquals("A", resolveNowNext("one", list, 50).next?.title)
        assertNull(resolveNowNext(null, list, 150).current)
        assertNull(resolveNowNext("unknown", list, 150).current)
    }

    private val channels = listOf(
        PlaylistChannel("1", "Первый канал", "https://a/1.m3u8", tvgId = "one"),
        PlaylistChannel("2", "Новости 24", "https://a/2.m3u8", tvgId = "news")
    )
    private val epg = mapOf(
        "one" to listOf(EpgProgramme("one", "Время", 900_000, 1_100_000)),
        "news" to listOf(EpgProgramme("news", "Футбол", 1_000_500, 1_200_000))
    )

    @Test
    fun searchFindsChannelByName() {
        val result = searchChannelsAndEpg("первый", channels, epg, 1_000_000)
        assertEquals(1, result.size)
        assertEquals(SearchMatchKind.CHANNEL_NAME, result[0].kind)
        assertEquals("1", result[0].channel.id)
    }

    @Test
    fun searchFindsCurrentAndUpcomingProgramme() {
        val now = searchChannelsAndEpg("время", channels, epg, 1_000_000)
        assertEquals(1, now.size)
        assertEquals(SearchMatchKind.CURRENT_PROGRAMME, now[0].kind)
        val later = searchChannelsAndEpg("футбол", channels, epg, 1_000_000)
        assertEquals(1, later.size)
        assertEquals(SearchMatchKind.UPCOMING_PROGRAMME, later[0].kind)
        assertTrue(searchChannelsAndEpg("  ", channels, epg, 1_000_000).isEmpty())
    }
}
