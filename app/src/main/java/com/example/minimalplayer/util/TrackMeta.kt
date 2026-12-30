package com.example.minimalplayer.util

/**
 * Чистит название и исполнителя из «мусора» скачанных файлов:
 * [muzder.net], (musictime.ru), 05_, "1. ", подчёркивания, "feat." и т.п.
 * Возвращает (название, исполнитель) для поиска текста и обложки.
 */
object TrackMeta {
    private val BRACKETS_SITE = Regex("""[\[(][^\])]*\.(?:net|ru|org|com|me|cc|fm|info|biz|top|su|pro|club|io)[^\])]*[\])]""", RegexOption.IGNORE_CASE)
    private val BRACKETS_SQ = Regex("""\[[^]]*]""")
    private val SITE = Regex("""\b[\w-]+\.(?:net|ru|org|com|me|cc|fm|info|biz|top|su|pro|club|io)\b""", RegexOption.IGNORE_CASE)
    private val LEAD_NUM = Regex("""^\s*\d{1,3}\s*[._\-)\s]\s*""")
    private val NOISE = Regex("""\((?:official\s*(?:video|audio)|lyrics?|audio|video|hq|hd|320\s*kbps|remaster(?:ed)?)\)""", RegexOption.IGNORE_CASE)
    private val FEAT = Regex("""\s+(?:feat\.?|ft\.?|featuring)\s+.*$""", RegexOption.IGNORE_CASE)
    private val SPACES = Regex("""\s{2,}""")

    private fun base(s: String): String {
        var t = s.replace('_', ' ')
        t = BRACKETS_SITE.replace(t, " ")
        t = BRACKETS_SQ.replace(t, " ")
        t = NOISE.replace(t, " ")
        t = SITE.replace(t, " ")
        t = t.replace(Regex("""\.(mp3|m4a|flac|ogg|wav|aac)$""", RegexOption.IGNORE_CASE), "")
        return SPACES.replace(t, " ").trim(' ', '-', '–', '—', '.', ',')
    }

    fun clean(title: String, artist: String): Pair<String, String> {
        var t = base(title)
        var a = base(artist)
        if (a.equals("<unknown>", true) || a.equals("unknown", true) || a.lowercase() in setOf("download", "downloads", "quick share", "telegram", "bluetooth", "music", "неизвестный исполнитель")) a = ""
        t = LEAD_NUM.replace(t, "")
        val dash = Regex("""\s+[-–—]\s+""")
        if (dash.containsMatchIn(t)) {
            val parts = t.split(dash, limit = 2)
            val left = parts[0].trim()
            val right = parts[1].trim()
            if (a.isBlank() || left.equals(a, true) || a.contains(left, true) || left.contains(a, true)) {
                if (a.isBlank()) a = left
                t = right
            }
        }
        a = a.split(',', ';', '&', '/').first().trim()
        a = FEAT.replace(a, "").trim()
        t = FEAT.replace(t, "").trim()
        return t to a
    }
}
