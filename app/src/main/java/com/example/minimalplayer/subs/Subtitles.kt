package com.example.minimalplayer.subs

import android.content.Context
import android.net.Uri
import com.google.android.gms.tasks.Task
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.languageid.LanguageIdentification
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class SubCue(val startMs: Long, val endMs: Long, val text: String)

/** Разбор .srt и .vtt (WebVTT). Теги <i>, <b>, {\an8} убираются. */
object SubParser {
    private val TIME = Regex("""(\d{1,2}):(\d{2}):(\d{2})[,.](\d{1,3})|(\d{1,2}):(\d{2})[,.](\d{1,3})""")
    private val TAGS = Regex("""<[^>]+>|\{\\[^}]*}""")

    private fun ms(m: MatchResult): Long {
        val g = m.groupValues
        return if (g[1].isNotEmpty()) {
            g[1].toLong() * 3_600_000 + g[2].toLong() * 60_000 + g[3].toLong() * 1000 + g[4].padEnd(3, '0').take(3).toLong()
        } else {
            g[5].toLong() * 60_000 + g[6].toLong() * 1000 + g[7].padEnd(3, '0').take(3).toLong()
        }
    }

    fun parse(raw: String): List<SubCue> {
        val out = ArrayList<SubCue>()
        val blocks = raw.replace("\r\n", "\n").replace('\r', '\n').split(Regex("""\n\s*\n"""))
        for (b in blocks) {
            val lines = b.lines()
            val idx = lines.indexOfFirst { "-->" in it }
            if (idx < 0) continue
            val times = TIME.findAll(lines[idx]).toList()
            if (times.size < 2) continue
            val text = lines.drop(idx + 1)
                .joinToString("\n") { TAGS.replace(it, "").trim() }
                .trim()
            if (text.isNotEmpty()) out += SubCue(ms(times[0]), ms(times[1]), text)
        }
        return out.sortedBy { it.startMs }
    }

    fun at(cues: List<SubCue>, pos: Long): SubCue? {
        var lo = 0
        var hi = cues.size - 1
        var found = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (cues[mid].startMs <= pos) { found = mid; lo = mid + 1 } else hi = mid - 1
        }
        if (found < 0) return null
        val c = cues[found]
        return if (pos <= c.endMs) c else null
    }
}

/** Настройки субтитров — общие для мини-экрана и полноэкранного видео. */
object SubsState {
    val enabled = MutableStateFlow(false)
    val karaoke = MutableStateFlow(false)
    val translate = MutableStateFlow(false)
    /** видео (uri) -> файл субтитров (uri), выбранный пользователем */
    val sidecar = MutableStateFlow<Map<String, String>>(emptyMap())
    private var ready = false
    private lateinit var appCtx: Context

    fun init(ctx: Context) {
        if (ready) return
        appCtx = ctx.applicationContext
        val p = appCtx.getSharedPreferences("subs", Context.MODE_PRIVATE)
        enabled.value = p.getBoolean("on", false)
        karaoke.value = p.getBoolean("karaoke", false)
        translate.value = p.getBoolean("translate", false)
        sidecar.value = runCatching {
            val o = JSONObject(p.getString("sidecar", "{}") ?: "{}")
            o.keys().asSequence().associateWith { o.getString(it) }
        }.getOrDefault(emptyMap())
        ready = true
    }

    private fun prefs() = appCtx.getSharedPreferences("subs", Context.MODE_PRIVATE)
    fun setEnabled(v: Boolean) { enabled.value = v; if (ready) prefs().edit().putBoolean("on", v).apply() }
    fun setKaraoke(v: Boolean) { karaoke.value = v; if (ready) prefs().edit().putBoolean("karaoke", v).apply() }
    fun setTranslate(v: Boolean) { translate.value = v; if (ready) prefs().edit().putBoolean("translate", v).apply() }
    fun setSidecar(media: String, sub: String?) {
        val m = sidecar.value.toMutableMap()
        if (sub == null) m.remove(media) else m[media] = sub
        sidecar.value = m
        if (ready) prefs().edit().putString("sidecar", JSONObject(m as Map<*, *>).toString()).apply()
    }

    suspend fun loadSidecar(ctx: Context, uri: String): List<SubCue> = withContext(Dispatchers.IO) {
        runCatching {
            val bytes = ctx.contentResolver.openInputStream(Uri.parse(uri))?.use { it.readBytes() } ?: return@runCatching emptyList()
            var text = String(bytes, Charsets.UTF_8)
            if ('\uFFFD' in text) text = String(bytes, charset("windows-1251")) // старые русские .srt
            SubParser.parse(text.removePrefix("\uFEFF"))
        }.getOrDefault(emptyList())
    }
}

private suspend fun <T> Task<T>.awaitT(): T = suspendCancellableCoroutine { c ->
    addOnSuccessListener { c.resume(it) }
    addOnFailureListener { c.resumeWithException(it) }
    addOnCanceledListener { c.cancel() }
}

/**
 * Перевод строк субтитров на русский прямо на телефоне (Google ML Kit).
 * При первом включении скачивается словарь (~30 МБ) для языка канала.
 */
object SubTranslator {
    /** null — всё хорошо; иначе текст статуса для пользователя */
    val status = MutableStateFlow<String?>(null)
    private val mutex = Mutex()
    private val langId by lazy { LanguageIdentification.getClient() }
    private var srcLang: String? = null
    private var translator: Translator? = null
    private val cache = object : LinkedHashMap<String, String>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > 200
    }

    fun reset() {
        srcLang = null
        runCatching { translator?.close() }
        translator = null
        synchronized(cache) { cache.clear() }
        status.value = null
    }

    /** Язык и уверенность распознавания; null — непонятно. */
    private suspend fun detect(text: String): Pair<String, Float>? =
        langId.identifyPossibleLanguages(text).awaitT()
            .firstOrNull { it.languageTag != "und" && !it.languageTag.startsWith("und-") }
            ?.let { it.languageTag to it.confidence }

    suspend fun translate(text: String): String? {
        synchronized(cache) { cache[text] }?.let { return it }
        return mutex.withLock {
            try {
                // Раньше язык фиксировался на первой же фразе: короткое «Да!» или «Okay.»
                // могло запереть переводчик на чужом языке до конца фильма.
                // Теперь язык уточняется по длинным фразам, а явная ошибка исправляется.
                if (text.length >= 12) {
                    val found = detect(text)
                    if (found != null) {
                        val (code, confidence) = found
                        val current = srcLang
                        if (current == null) {
                            srcLang = code
                        } else if (code != current && confidence >= 0.9f && text.length >= 24) {
                            runCatching { translator?.close() }
                            translator = null
                            srcLang = code
                            status.value = null
                        }
                    }
                }
                val code = srcLang ?: return@withLock null
                if (code.startsWith("ru")) { status.value = "Субтитры уже на русском"; return@withLock null }
                val src = TranslateLanguage.fromLanguageTag(code)
                if (src == null) { status.value = "Язык «$code» не поддерживается для перевода"; return@withLock null }
                var tr = translator
                if (tr == null) {
                    tr = Translation.getClient(
                        TranslatorOptions.Builder().setSourceLanguage(src).setTargetLanguage(TranslateLanguage.RUSSIAN).build()
                    )
                    translator = tr
                    status.value = "Загружаем словарь перевода…"
                    tr.downloadModelIfNeeded(DownloadConditions.Builder().build()).awaitT()
                    status.value = null
                }
                val out = tr.translate(text).awaitT()
                synchronized(cache) { cache[text] = out }
                out
            } catch (e: Exception) {
                status.value = "Перевод недоступен: нет сети или сервисов Google"
                runCatching { translator?.close() }
                translator = null
                null
            }
        }
    }
}
