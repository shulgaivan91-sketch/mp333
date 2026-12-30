package com.example.minimalplayer.agent

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.app.NotificationManager
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.provider.CalendarContract
import android.app.KeyguardManager
import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.os.BatteryManager
import android.provider.AlarmClock
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.MediaStore
import android.provider.Settings
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Команды управления телефоном. Разбираются на самом телефоне, нейросеть не нужна. */
class PhoneCommands(private val context: Context, private val say: (String) -> Unit, private val suggest: (String) -> Unit) {

    private val aliases = mapOf(
        "ютуб" to "youtube", "ютюб" to "youtube", "телеграм" to "telegram", "телеграмм" to "telegram",
        "ватсап" to "whatsapp", "вотсап" to "whatsapp", "вацап" to "whatsapp", "вк" to "vk", "вконтакте" to "vk",
        "хром" to "chrome", "инстаграм" to "instagram", "тикток" to "tiktok", "тик ток" to "tiktok",
        "гугл" to "google", "макс" to "max", "вайбер" to "viber", "озон" to "ozon", "авито" to "авито"
    )

    /** true — команда выполнена (или объяснено, почему не получилось). */
    suspend fun handle(spoken: String): Boolean {
        // вежливые слова не должны мешать распознать команду
        val command = spoken.split(" ").filterNot { it in listOf("пожалуйста", "мне", "ка", "ну", "давай-ка") }.joinToString(" ")
        if (Session.pending("AWAITING_CONFIRMATION")) {
            val goal = Session.target
            Session.clear()
            if (command.startsWith("да")) {
                say(if (ControlService.instance?.click(goal) == true) "Нажал" else "Не вижу кнопку $goal")
                return true
            }
            if (command.startsWith("нет")) { say("Не нажимаю"); return true }
        }
        val words = command.split(" ")
        fun has(vararg keys: String) = words.any { w -> keys.any { w.startsWith(it) } }
        fun after(vararg starts: String): String? = starts.firstOrNull { command == it || command.startsWith("$it ") }
            ?.let { command.removePrefix(it).trim() }

        val web = after("найди в интернете", "поищи в интернете", "найди в браузере", "поиск в интернете", "загугли", "погугли", "поиск")
        val video = after("найди на ютубе", "поищи на ютубе", "включи на ютубе", "найди в ютубе")
        val route = after("проложи маршрут до", "маршрут до", "построй маршрут до", "поехали в")
        val call = after("позвони", "набери", "вызови")
        val sms = after("напиши сообщение", "отправь сообщение", "напиши смс", "напиши")
        if (system(command)) return true
        val mail = after("напиши письмо", "открой почту")
        val event = after("напомни мне", "напомни", "добавь в календарь", "добавь напоминание", "добавь встречу")
        var open = after("открой приложение", "запусти приложение", "включи приложение", "зайди в приложение", "открой", "запусти", "зайди в")
        // «включи ютуб» — это приложение, а не песня
        val named = after("включи")
        if (open == null && named != null && (named in aliases || named == "камеру" || named == "браузер")) open = named

        when {
            mail != null -> launch(Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:")), "Открываю почту")
            event != null && event.isNotBlank() -> launch(
                Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI).putExtra(CalendarContract.Events.TITLE, event),
                "Проверьте время и сохраните: $event")
            command.startsWith("запиши видео") || command.startsWith("сними видео") ->
                launch(Intent(MediaStore.INTENT_ACTION_VIDEO_CAMERA), "Открываю видеокамеру")
            video != null && video.isNotBlank() ->
                launch(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=" + Uri.encode(video))), "Ищу на ютубе: $video")
            web != null && web.isNotBlank() -> search(web)
            route != null && route.isNotBlank() ->
                launch(Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(route))), "Открываю карту: $route")
            call != null && call.isNotBlank() -> contact(call, message = false)
            call != null -> say("Кому позвонить?")
            command == "напиши" || command == "напиши сообщение" || command == "отправь сообщение" -> say("Кому написать?")
            sms != null && sms.isNotBlank() -> contact(sms, message = true)
            has("фонар") -> torch(!has("выключ", "погаси", "отключ"))
            has("будильник") -> alarm(words)
            has("таймер") && !has("музык", "выключ") -> timer(words)
            "заряд" in command || has("батаре") -> {
                val level = context.getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
                say("Заряд $level процентов")
            }
            has("вайфай", "блютуз", "блютус") || "вай фай" in command ->
                // с Android 10 приложения не могут сами переключать Wi-Fi и Bluetooth
                launch(Intent(if (has("блют")) Settings.ACTION_BLUETOOTH_SETTINGS else Settings.ACTION_WIFI_SETTINGS), "Открываю настройки, переключите сами")
            has("сфотограф") -> launch(Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA), "Открываю камеру")
            open != null && open.isNotBlank() -> return openApp(open)
            else -> return false
        }
        return true
    }

    /** Экран, кнопки телефона, яркость и режимы звука. */
    private suspend fun system(command: String): Boolean {
        val action = when (command) {
            "домой", "на главный экран", "главный экран", "открой главный экран", "открой рабочий стол", "сверни", "сверни все" -> AccessibilityService.GLOBAL_ACTION_HOME
            "вернись назад", "кнопка назад", "нажми назад" -> AccessibilityService.GLOBAL_ACTION_BACK
            "последние приложения", "покажи последние приложения" -> AccessibilityService.GLOBAL_ACTION_RECENTS
            "покажи уведомления", "открой уведомления" -> AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
            "открой шторку", "быстрые настройки" -> AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS
            "заблокируй", "заблокируй телефон", "заблокируй экран" -> AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN
            "скриншот", "сделай скриншот", "снимок экрана", "сделай снимок экрана" -> AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT
            else -> null
        }
        val scroll = swipeDirection(command)
        val press = if (command.startsWith("нажми ")) command.removePrefix("нажми на ").removePrefix("нажми ") else null
        if (action != null || scroll != null || press != null) {
            val service = ControlService.instance
            when {
                service == null -> say("Не могу выполнить: нет разрешения Android на управление экраном")
                action != null -> {
                    // своё облачко не должно попасть на скриншот
                    val shot = action == AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT
                    if (shot) Handler(Looper.getMainLooper()).postDelayed({ service.performGlobalAction(action) }, 2500)
                    else withContext(Dispatchers.IO) { service.performGlobalAction(action) }
                    say(if (shot) "Делаю скриншот" else "Готово")
                }
                scroll != null -> {
                    val sent = withContext(Dispatchers.IO) {
                        when (scroll) {
                            "up" -> service.swipe(down = true)
                            "down" -> service.swipe(down = false)
                            else -> service.swipeSide(left = scroll == "left")
                        }
                    }
                    if (!sent) say("Android не принял жест. Выключите и снова включите управление экраном")
                }
                press != null -> if (Session.risky(press)) {
                    Session.await("AWAITING_CONFIRMATION", press)
                    say("Нажать «$press»?")
                } else {
                    val clicked = withContext(Dispatchers.IO) { service.click(press) }
                    if (clicked) say("Нажал") else {
                        Session.await("LEARN_ACTION", command)
                        say("Не вижу кнопку $press. Покажете, как это делается?")
                    }
                }
            }
            return true
        }

        val words = command.split(" ")
        if (words.any { it.startsWith("яркост") } || "ярче" in words || "темнее" in words) {
            if (!Settings.System.canWrite(context)) {
                say("Не могу выполнить: нет разрешения Android менять яркость")
                return true
            }
            val resolver = context.contentResolver
            val now = Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS, 128)
            val value = when {
                words.any { it.startsWith("максим") || it == "полную" } -> 255
                words.any { it.startsWith("миним") } -> 10
                listOf("меньше", "темнее", "убавь", "уменьши").any { it in words } -> now - 60
                else -> now + 60
            }.coerceIn(10, 255)
            Settings.System.putInt(resolver, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
            Settings.System.putInt(resolver, Settings.System.SCREEN_BRIGHTNESS, value)
            say("Готово")
            return true
        }

        val mode = when {
            "без звука" in command || "беззвучн" in command -> AudioManager.RINGER_MODE_SILENT
            "вибро" in command || "режим вибрации" in command -> AudioManager.RINGER_MODE_VIBRATE
            "обычный режим" in command || "включи звонок" in command -> AudioManager.RINGER_MODE_NORMAL
            else -> return false
        }
        if (!context.getSystemService(NotificationManager::class.java).isNotificationPolicyAccessGranted)
            say("Не могу выполнить: нет разрешения Android на режимы звука")
        else {
            context.getSystemService(AudioManager::class.java).ringerMode = mode
            say("Готово")
        }
        return true
    }

    fun search(query: String) =
        launch(Intent(Intent.ACTION_WEB_SEARCH).putExtra(SearchManager.QUERY, query), "Ищу: $query")

    private fun launch(intent: Intent, answer: String) {
        if (!Settings.canDrawOverlays(context)) return say("Не могу выполнить: нет разрешения Android на показ поверх окон")
        val locked = context.getSystemService(KeyguardManager::class.java).isKeyguardLocked
        try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            say(if (locked) "$answer. Разблокируйте телефон" else answer)
        } catch (e: Exception) {
            say("На телефоне нечем это открыть")
        }
    }

    private suspend fun openApp(spoken: String): Boolean {
        when {
            spoken.startsWith("телефон") || spoken.startsWith("звонил") || spoken.startsWith("набор номер") ->
                { launch(Intent(Intent.ACTION_DIAL), "Открываю телефон"); return true }
            spoken.startsWith("браузер") ->
                { launch(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com")), "Открываю браузер"); return true }
            spoken.startsWith("камер") -> { launch(Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA), "Открываю камеру"); return true }
            spoken.startsWith("настройк") -> { launch(Intent(Settings.ACTION_SETTINGS), "Открываю настройки"); return true }
        }
        var wanted = spoken
        aliases.forEach { (ru, en) -> if (wanted == ru || wanted.startsWith("$ru ")) wanted = en }
        val manager = context.packageManager
        val found = withContext(Dispatchers.IO) {
            manager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
                .map { it.loadLabel(manager).toString() to it.activityInfo.packageName }
                .map { (label, pkg) -> Triple(score(wanted, label), label, pkg) }
                .filter { it.first > 0 }
                .maxByOrNull { it.first }
        } ?: return false
        val intent = manager.getLaunchIntentForPackage(found.third) ?: return false
        val pkg = found.third
        val question = when {
            "camera" in pkg -> "Сделать фото или видео?"
            listOf("telegram", "whatsapp", "vkontakte", "viber").any { it in pkg } -> "Открыть чат или группу, или написать сообщение?"
            else -> ""
        }
        if (question.isNotEmpty()) suggest("Открыто приложение ${found.second}. Ты спросил: $question")
        launch(intent, "Открываю ${found.second}. $question")
        return true
    }

    private fun score(wanted: String, label: String): Int {
        val a = latin(wanted)
        val b = latin(label)
        return when {
            a.isEmpty() || b.isEmpty() -> 0
            a == b -> 100
            a.length >= 3 && b.startsWith(a) -> 80
            a.length >= 4 && b.contains(a) -> 60
            a.length >= 5 && distance(a, b) <= a.length / 4 -> 50
            else -> 0
        }
    }

    private fun latin(text: String): String {
        val from = "абвгдежзийклмнопрстуфхцчшщъыьэюя"
        val to = listOf("a", "b", "v", "g", "d", "e", "zh", "z", "i", "i", "k", "l", "m", "n", "o", "p", "r", "s", "t", "u", "f", "h", "c", "ch", "sh", "sh", "", "i", "", "e", "yu", "ya")
        return text.lowercase().replace('ё', 'е').map { c ->
            val i = from.indexOf(c)
            if (i >= 0) to[i] else if (c.isLetterOrDigit()) c.toString() else ""
        }.joinToString("")
    }

    private fun distance(a: String, b: String): Int {
        var row = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val next = IntArray(b.length + 1)
            next[0] = i
            for (j in 1..b.length)
                next[j] = minOf(next[j - 1] + 1, row[j] + 1, row[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            row = next
        }
        return row[b.length]
    }

    /** «маме» совпадает с «Мама», «саше» с «Саша»: окончания могут отличаться. */
    private fun same(spoken: String, name: String): Boolean {
        val prefix = spoken.commonPrefixWith(name).length
        return spoken == name || (prefix >= 2 && prefix >= minOf(spoken.length, name.length) - 2 &&
            kotlin.math.abs(spoken.length - name.length) <= 2)
    }

    private suspend fun contact(spoken: String, message: Boolean) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED)
            return say("Не могу выполнить: нет разрешения Android на контакты")
        val words = spoken.split(" ").filter { it.length > 1 }
        val best = withContext(Dispatchers.IO) {
            val all = ArrayList<Triple<Int, String, String>>()
            context.contentResolver.query(Phone.CONTENT_URI, arrayOf(Phone.DISPLAY_NAME, Phone.NUMBER), null, null,
                "${Phone.IS_SUPER_PRIMARY} DESC")?.use { c ->
                while (c.moveToNext()) {
                    val name = c.getString(0) ?: continue
                    val number = c.getString(1) ?: continue
                    val parts = name.lowercase().replace('ё', 'е').split(" ").filter { it.isNotBlank() }
                    // при «напиши маме привет» имя — только первые слова
                    val used = if (message) words.takeWhile { w -> parts.any { same(w, it) } } else words
                    if (used.isEmpty() || !used.all { w -> parts.any { same(w, it) } }) continue
                    val exact = used.count { it in parts }
                    all += Triple(used.size * 10 + exact - (parts.size - used.size), name, number)
                }
            }
            val top = all.maxOfOrNull { it.first }
            all.filter { it.first == top }.distinctBy { it.second }
        }
        if (best.isEmpty()) return say("Не нашёл контакт $spoken")
        if (best.size > 1) return say("Кому ${if (message) "написать" else "позвонить"}: ${best.take(3).joinToString(", ") { it.second }}? Назовите полностью")
        val (_, name, number) = best.first()
        // «позвони ему» / «напиши ей» в следующей команде — про этого человека
        Session.rememberEntity(name)
        if (message) {
            val parts = name.lowercase().replace('ё', 'е').split(" ")
            val text = words.dropWhile { w -> parts.any { same(w, it) } }.joinToString(" ")
            // само не отправляет: вы проверяете текст и нажимаете «отправить»
            launch(Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", number, null)).putExtra("sms_body", text), "Сообщение для $name готово")
        } else {
            val direct = ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
            launch(Intent(if (direct) Intent.ACTION_CALL else Intent.ACTION_DIAL, Uri.fromParts("tel", number, null)), "Звоню: $name")
        }
    }

    private fun torch(on: Boolean) {
        val done = runCatching {
            val cameras = context.getSystemService(CameraManager::class.java)
            val id = cameras.cameraIdList.first {
                cameras.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            }
            cameras.setTorchMode(id, on)
        }.isSuccess
        say(if (!done) "Фонарик сейчас занят" else if (on) "Фонарик включён" else "Фонарик выключен")
    }

    private fun alarm(words: List<String>) {
        val n = parseNumbers(words)
        var hour = n.getOrNull(0) ?: if ("час" in words) 1 else return say("Скажите время, например: будильник на семь тридцать")
        val minute = n.getOrNull(1) ?: 0
        if (("вечера" in words || "дня" in words) && hour < 12) hour += 12
        if (hour !in 0..23 || minute !in 0..59) return say("Не понял время")
        val intent = Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, hour).putExtra(AlarmClock.EXTRA_MINUTES, minute)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        launch(intent, "Будильник на %d:%02d".format(hour, minute))
    }

    private fun timer(words: List<String>) {
        val n = parseNumbers(words).firstOrNull() ?: 1
        val (unit, label) = when {
            words.any { it.startsWith("секунд") } -> 1 to "секунд"
            words.any { it.startsWith("час") } -> 3600 to "часов"
            words.any { it.startsWith("минут") } || parseNumbers(words).isNotEmpty() -> 60 to "минут"
            else -> return say("Скажите, на сколько поставить таймер")
        }
        val intent = Intent(AlarmClock.ACTION_SET_TIMER)
            .putExtra(AlarmClock.EXTRA_LENGTH, n * unit).putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        launch(intent, "Таймер: $n $label")
    }
}

/** Числа словами: «двадцать три тридцать» → 23, 30. */
internal fun parseNumbers(words: List<String>): List<Int> {
    val small = listOf("ноль", "один", "два", "три", "четыре", "пять", "шесть", "семь", "восемь", "девять", "десять",
        "одиннадцать", "двенадцать", "тринадцать", "четырнадцать", "пятнадцать", "шестнадцать", "семнадцать",
        "восемнадцать", "девятнадцать")
    val tens = mapOf("двадцать" to 20, "тридцать" to 30, "сорок" to 40, "пятьдесят" to 50)
    val out = ArrayList<Int>()
    var open = false
    for (word in words) {
        val w = when (word) { "одну" -> "один"; "две" -> "два"; else -> word }
        val unit = small.indexOf(w)
        when {
            w in tens -> { out += tens.getValue(w); open = true }
            unit >= 0 -> {
                if (open && unit in 1..9) out[out.lastIndex] += unit else out += unit
                open = false
            }
            else -> open = false
        }
    }
    return out
}
