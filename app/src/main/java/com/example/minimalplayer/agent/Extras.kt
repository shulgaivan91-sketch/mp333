package com.example.minimalplayer.agent

import android.Manifest
import android.app.KeyguardManager
import android.app.Notification
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.CalendarContract.Instances
import android.service.notification.NotificationListenerService
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/** Доступ к уведомлениям, чтобы читать их вслух по просьбе. */
class NoticeService : NotificationListenerService() {
    override fun onListenerConnected() { instance = this }
    override fun onListenerDisconnected() { instance = null }

    companion object {
        var instance: NoticeService? = null
    }
}

/** Погода, календарь, заметки, уведомления, экран и диктовка. */
class Extras(
    private val context: Context,
    private val say: (String) -> Unit,
    /** Чтение чужого текста: вопросы внутри него не должны запускать ожидание ответа. */
    private val read: (String) -> Unit,
    private val explain: (String) -> Unit
) {
    private val prefs = context.getSharedPreferences("egor_extras", Context.MODE_PRIVATE)
    private val locked get() = context.getSystemService(KeyguardManager::class.java).isKeyguardLocked

    suspend fun handle(command: String): Boolean {
        fun rest(vararg starts: String) = starts.firstOrNull { command == it || command.startsWith("$it ") }
            ?.let { command.removePrefix(it).trim() }

        val note = rest("запиши заметку", "добавь в список", "запиши")
        val typing = rest("напечатай", "введи")
        val weather = rest("какая погода", "погода", "прогноз погоды")
        when {
            weather != null -> weather(weather)
            "что у меня сегодня" in command || "планы на сегодня" in command -> calendar(0)
            "что у меня завтра" in command || "планы на завтра" in command -> calendar(1)
            command in listOf("прочитай список", "что в списке", "прочитай заметки", "мои заметки") -> {
                val items = prefs.getString("notes", "").orEmpty()
                read(if (items.isBlank()) "Список пуст" else "В списке: " + items.replace("\n", ", "))
            }
            command == "очисти список" || command == "удали заметки" -> {
                prefs.edit().remove("notes").apply()
                say("Список очищен")
            }
            note != null && note.isNotBlank() && !note.startsWith("видео") -> {
                val old = prefs.getString("notes", "").orEmpty()
                prefs.edit().putString("notes", if (old.isBlank()) note else "$old\n$note").apply()
                read("Записал: $note")
            }
            command in listOf("прочитай уведомления", "прочитай сообщения", "что нового") -> notices()
            command == "прочитай экран" -> screen()?.let { read(it.take(900)) }
            command == "что на экране" || command == "объясни экран" -> screen()?.let { explain(it.take(2500)) }
            typing != null && typing.isNotBlank() -> type(typing)
            else -> return false
        }
        return true
    }

    private fun allowed(permission: String) =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    /** GET с таймаутами: раньше зависший сокет мог держать команду бесконечно. */
    private fun httpText(url: String, connectMs: Int = 8000, readMs: Int = 8000): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = connectMs
        c.readTimeout = readMs
        c.instanceFollowRedirects = true
        try {
            if (c.responseCode !in 200..299) error("HTTP ${c.responseCode}")
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally {
            c.disconnect()
        }
    }

    private suspend fun weather(rest: String) {
        val words = rest.split(" ").filter { it !in listOf("", "в", "во", "на", "сегодня", "сейчас", "завтра", "городе") }
        val asked = words.joinToString(" ")
        val city = asked.ifBlank { prefs.getString("city", "").orEmpty() }
        if (city.isBlank()) return say("Погода для какого города?")
        val tomorrow = "завтра" in rest
        // прогноз не меняется каждую минуту: десять минут отдаём из кэша
        val cacheKey = "weather:${city.lowercase()}:${if (tomorrow) 1 else 0}"
        val cached = prefs.getString(cacheKey, null)
        if (cached != null && System.currentTimeMillis() - prefs.getLong("$cacheKey:at", 0L) < 10 * 60_000L) return say(cached)
        val answer = withContext(Dispatchers.IO) {
            runCatching {
                withTimeout(15_000) {
                    // «в москве» → «москва», «в новосибирске» → «новосибирск»
                    val names = buildList {
                        if (city.endsWith("е")) { add(city.dropLast(1) + "а"); add(city.dropLast(1)) }
                        if (city.endsWith("и")) add(city.dropLast(1) + "ь")
                        add(city)
                    }
                    val place = names.firstNotNullOfOrNull { name ->
                        JSONObject(httpText("https://geocoding-api.open-meteo.com/v1/search?count=1&language=ru&name=" + Uri.encode(name)))
                            .optJSONArray("results")?.optJSONObject(0)
                    } ?: return@withTimeout "Не нашёл город $city"
                    prefs.edit().putString("city", place.getString("name").lowercase()).apply()
                    val data = JSONObject(
                        httpText("https://api.open-meteo.com/v1/forecast?latitude=${place.getDouble("latitude")}&longitude=${place.getDouble("longitude")}" +
                            "&current=temperature_2m,wind_speed_10m&daily=temperature_2m_max,temperature_2m_min,precipitation_probability_max" +
                            "&wind_speed_unit=ms&timezone=auto")
                    )
                    val day = data.getJSONObject("daily")
                    val i = if (tomorrow) 1 else 0
                    fun value(key: String) = day.getJSONArray(key).optDouble(i, 0.0).roundToInt()
                    val now = data.getJSONObject("current")
                    val current = if (tomorrow) "завтра " else
                        "сейчас ${now.getDouble("temperature_2m").roundToInt()} градусов, ветер ${now.getDouble("wind_speed_10m").roundToInt()} метров в секунду. Сегодня "
                    "${place.getString("name")}: ${current}от ${value("temperature_2m_min")} до ${value("temperature_2m_max")}, " +
                        "вероятность осадков ${value("precipitation_probability_max")} процентов"
                }
            }.getOrNull()
        }
        if (answer == null) return say("Не получилось узнать погоду, проверьте интернет")
        if (!answer.startsWith("Не нашёл город")) {
            prefs.edit().putString(cacheKey, answer).putLong("$cacheKey:at", System.currentTimeMillis()).apply()
        }
        say(answer)
    }

    private suspend fun calendar(shift: Int) {
        if (!allowed(Manifest.permission.READ_CALENDAR)) return say("Не могу выполнить: нет разрешения Android на календарь")
        if (locked) return say("Сначала разблокируйте телефон")
        val start = Calendar.getInstance().apply {
            add(Calendar.DAY_OF_YEAR, shift)
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0)
        }.timeInMillis
        val uri = Instances.CONTENT_URI.buildUpon().also {
            ContentUris.appendId(it, start)
            ContentUris.appendId(it, start + 86_400_000L - 1000)
        }.build()
        val events = withContext(Dispatchers.IO) {
            val list = ArrayList<String>()
            context.contentResolver.query(uri, arrayOf(Instances.TITLE, Instances.BEGIN, Instances.ALL_DAY), null, null, Instances.BEGIN)?.use {
                while (it.moveToNext() && list.size < 6) {
                    val time = if (it.getInt(2) == 1) "весь день" else SimpleDateFormat("HH:mm", Locale("ru")).format(Date(it.getLong(1)))
                    list += "$time, ${it.getString(0).orEmpty()}"
                }
            }
            list
        }
        val day = if (shift == 0) "Сегодня" else "Завтра"
        read(if (events.isEmpty()) "$day событий нет" else "$day: ${events.joinToString("; ")}")
    }

    private suspend fun notices() {
        val service = NoticeService.instance ?: return say("Не могу выполнить: нет разрешения Android на уведомления")
        if (locked) return say("Сначала разблокируйте телефон")
        // запрос к системе уведомлений — не на главном потоке
        val items = withContext(Dispatchers.IO) {
            runCatching { service.activeNotifications.orEmpty() }.getOrDefault(emptyArray())
                .filter { !it.isOngoing && it.packageName != context.packageName && it.notification.flags and Notification.FLAG_GROUP_SUMMARY == 0 }
                .sortedByDescending { it.postTime }
                .mapNotNull {
                    val extras = it.notification.extras
                    val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
                    val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
                    if (title.isBlank() && text.isBlank()) null else "$title: ${text.take(150)}"
                }
        }
        read(if (items.isEmpty()) "Новых уведомлений нет" else items.take(4).joinToString(". "))
    }

    /** Текст с экрана без полей паролей. Обход дерева — в фоне. */
    private suspend fun screen(): String? {
        val root = withContext(Dispatchers.IO) { ControlService.instance?.rootInActiveWindow }
        if (root == null || locked) {
            say("Нужно разблокировать телефон и включить управление экраном")
            return null
        }
        val lines = withContext(Dispatchers.IO) {
            val found = LinkedHashSet<String>()
            fun walk(node: AccessibilityNodeInfo, depth: Int) {
                if (depth > 40 || node.isPassword || found.size > 80) return
                if (node.isVisibleToUser) (node.text ?: node.contentDescription)?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { found += it }
                for (i in 0 until node.childCount) node.getChild(i)?.let { walk(it, depth + 1) }
            }
            walk(root, 0)
            found
        }
        if (lines.isEmpty()) { say("На экране нет текста"); return null }
        return lines.joinToString(". ")
    }

    private suspend fun type(text: String) {
        val done = withContext(Dispatchers.IO) {
            val field = ControlService.instance?.rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
            field?.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args) == true
        }
        say(if (done) "Напечатал" else "Сначала нажмите на поле ввода и проверьте управление экраном")
    }
}
