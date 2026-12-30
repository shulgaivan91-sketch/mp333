package com.example.minimalplayer.agent

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.KeyguardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.Settings
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.delay
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

/** Фото голосом и отправка скриншота в мессенджер. */
class Actions(private val context: Context, private val say: (String) -> Unit, private val hideIsland: () -> Unit,
    /** Закончить разговор и замолчать, чтобы не попасть в запись. */
    private val quiet: () -> Unit) {
    /** null — записи не ждём; true — кружок, false — голосовое. */
    private var circle: Boolean? = null
    private var circleUntil = 0L

    private fun isMode(command: String) =
        ("режим" in command || "переключи" in command) && ("видео" in command || "фото" in command)

    private fun isChat(command: String) =
        listOf("открой контакт ", "открой чат ", "открой диалог ", "открой группу ").any { command.startsWith(it) }

    fun isRecording(command: String) = isMode(command) || isChat(command) ||
        listOf("кружо", "голосов", "видеосообщ", "запиши аудио", "отправь запись", "удали запись").any { it in command }
    /** Пакет мессенджера, где ждём «да» перед отправкой. */
    private var pending: String? = null
    private var pendingUntil = 0L

    /** Шаг разговора: камера → режим → запись → что сделать → кому → где. */
    private var step = ""
    private var stepUntil = 0L
    private var seconds = 20
    private var count = 10
    private var who: List<String> = emptyList()

    fun wants(command: String) = (step.isNotEmpty() && System.currentTimeMillis() < stepUntil) || "сек" in command || "удали" in command

    private fun ask(next: String, question: String) {
        step = next
        stepUntil = System.currentTimeMillis() + 60_000
        say(question)
    }

    private fun number(command: String, default: Int): Int {
        Regex("\\d+").find(command)?.let { return it.value.toInt() }
        val words = listOf("пять" to 5, "десять" to 10, "пятнадцать" to 15, "двадцать" to 20, "тридцать" to 30, "сорок" to 40, "минут" to 60)
        return words.firstOrNull { (word, _) -> command.split(" ").any { it.startsWith(word) } }?.second ?: default
    }

    private fun app(command: String) = when {
        "телеграм" in command || "telegram" in command -> "org.telegram.messenger"
        listOf("ватсап", "вотсап", "вацап", "whatsapp").any { it in command } -> "com.whatsapp"
        else -> null
    }

    /** Открыть системную камеру: только с разрешением «поверх окон» и без падений сервиса. */
    private fun openCamera(): Boolean {
        if (!Settings.canDrawOverlays(context)) {
            say("Не могу выполнить: нет разрешения Android на показ поверх окон")
            return false
        }
        return runCatching {
            context.startActivity(Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.isSuccess
    }

    private suspend fun dialog(command: String): Boolean {
        val current = if (System.currentTimeMillis() < stepUntil) step else ""
        val yes = command.startsWith("да") || command == "начинай"
        when {
            command == "открой камеру" -> {
                if (!openCamera()) return true
                ask("mode", "Какой режим: фото или видео?")
            }
            "удали" in command && "последн" in command -> {
                count = number(command, 10).coerceIn(1, 50)
                ask("delete", "Перемещу в корзину последние $count фото и видео. Нажимаю удалить?")
            }
            "видео" in command && "сек" in command -> {
                seconds = number(command, 20).coerceIn(3, 180)
                ask("start", "Видео на $seconds секунд. Начинаю?")
            }
            current.isNotEmpty() && (command.startsWith("нет") || command == "отмена") -> { step = ""; say("Хорошо") }
            current == "mode" && "видео" in command -> {
                seconds = number(command, 20).coerceIn(3, 180)
                ask("start", "Видео на $seconds секунд. Начинаю?")
            }
            current == "mode" && "фото" in command -> { step = ""; photo() }
            current == "start" && yes -> { step = ""; video() }
            current == "delete" && yes -> { step = ""; trash() }
            current == "after" && command.startsWith("отправь") -> {
                who = command.split(" ").drop(1).filter { it !in listOf("это", "видео", "его", "в") && app(it) == null }
                    .map { if (it == "мне" || it == "себе") "я" else it }
                val target = app(command)
                if (target == null) ask("app", "В каком мессенджере: телеграм или ватсап?") else sendVideo(target)
            }
            current == "app" && app(command) != null -> sendVideo(app(command)!!)
            else -> return false
        }
        return true
    }

    private fun shutter(service: ControlService): Boolean {
        val button = nodes(service.rootInActiveWindow).firstOrNull { node ->
            val text = label(node) + " " + node.viewIdResourceName.orEmpty().lowercase()
            listOf("shutter", "затвор", "спуск", "record", "запис", "stop", "остановить").any { it in text }
        }
        if (button != null && press(button)) return true
        val screen = context.resources.displayMetrics
        val path = Path().apply { moveTo(screen.widthPixels / 2f, screen.heightPixels * 0.86f) }
        return service.dispatchGesture(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, 80)).build(), null, null)
    }

    private suspend fun video() {
        val service = ready() ?: return
        // пока камера пишет звук, разговор выключаем
        quiet()
        if (!mode(true)) return
        delay(2500)
        if (service.rootInActiveWindow?.packageName?.contains("camera", ignoreCase = true) != true) return say("Камера не открылась")
        shutter(service)
        delay(seconds * 1000L)
        shutter(service)
        delay(2000)
        ask("after", "Видео записано. Что сделать?")
    }

    private suspend fun sendVideo(target: String) {
        step = ""
        ready() ?: return
        val uri = runCatching {
            context.contentResolver.query(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.Video.Media._ID), null, null,
                "${MediaStore.Video.Media.DATE_ADDED} DESC")?.use {
                if (it.moveToFirst()) android.content.ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, it.getLong(0)) else null
            }
        }.getOrNull() ?: return say("Не могу выполнить: нет разрешения Android на фото и видео")
        deliver(uri, "video/*", target, who)
    }

    private fun trash() {
        if (Build.VERSION.SDK_INT < 30) return say("На этой версии Android удалите вручную")
        val files = MediaStore.Files.getContentUri("external")
        val uris = ArrayList<Uri>()
        runCatching {
            context.contentResolver.query(files, arrayOf("_id", "media_type"), "media_type IN (1,3)", null, "date_added DESC")?.use {
                while (it.moveToNext() && uris.size < count) {
                    val base = if (it.getInt(1) == 1) MediaStore.Images.Media.EXTERNAL_CONTENT_URI else MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                    uris += android.content.ContentUris.withAppendedId(base, it.getLong(0))
                }
            }
        }
        if (uris.isEmpty()) return say("Не могу выполнить: нет разрешения Android на фото и видео")
        val options = android.app.ActivityOptions.makeBasic()
        if (Build.VERSION.SDK_INT >= 34)
            options.setPendingIntentBackgroundActivityStartMode(android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
        val done = runCatching {
            MediaStore.createTrashRequest(context.contentResolver, uris, true).send(context, 0, null, null, null, null, options.toBundle())
        }.isSuccess
        say(if (done) "Подтвердите удаление в окне Android" else "Не получилось открыть окно удаления")
    }

    private suspend fun deliver(uri: Uri, type: String, app: String, name: List<String>) {
        val intent = Intent(Intent.ACTION_SEND).setType(type).setPackage(app).putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (runCatching { context.startActivity(intent) }.isFailure) return say("Это приложение не установлено")
        delay(2500)
        if (name.isEmpty()) return say("Выберите получателя и нажмите отправить")
        val service = ready() ?: return
        val stems = name.map { if (it.length > 3) it.dropLast(1) else it }
        var found: List<AccessibilityNodeInfo> = emptyList()
        // чата может не быть на экране: листаем список
        for (page in 0 until 5) {
            found = nodes(service.rootInActiveWindow).filter { node ->
                val parts = label(node).split(" ")
                !node.isEditable && stems.all { stem -> parts.any { if (stem.length < 3) it == stem else it.startsWith(stem) } }
            }
            if (found.isNotEmpty() || !service.swipe(down = true)) break
            delay(900)
        }
        val exact = found.filter { label(it) == name.joinToString(" ") }.ifEmpty { found }
        if (exact.map { label(it) }.distinct().size != 1 || !press(exact.first()))
            return say("Не нашёл чат. Нажмите на него сами")
        Session.rememberEntity(name.joinToString(" "))
        pending = app
        pendingUntil = System.currentTimeMillis() + 30000
        say("Отправить: ${exact.first().text ?: exact.first().contentDescription}?")
    }

    suspend fun handle(command: String): Boolean {
        if (dialog(command)) return true
        val words = command.split(" ")
        val asked = circle != null && System.currentTimeMillis() < circleUntil
        val waiting = pending != null && System.currentTimeMillis() < pendingUntil
        when {
            asked && command in listOf("да", "начинай", "записывай", "да начинай") -> record()
            asked && command in listOf("нет", "не надо") -> { circle = null; say("Не записываю") }
            isMode(command) -> mode("видео" in command)
            isChat(command) -> openChat(command.split(" ").drop(2))
            command == "отправь запись" -> finish(listOf("отправить", "send"), "Отправил")
            command == "удали запись" -> finish(listOf("удалить", "отмена", "delete", "cancel"), "Удалил")
            isRecording(command) && (command.startsWith("запиши") || command.startsWith("запис") || command.startsWith("отправь кружо") || command.startsWith("сними")) -> {
                if (ready() == null) return true
                if (recordButton() == null) say("Сначала откройте чат в телеграме или ватсапе")
                else {
                    circle = "кружо" in command || "видеосообщ" in command
                    circleUntil = System.currentTimeMillis() + 30000
                    say("Запись пойдёт, пока вы не нажмёте отправить или корзину, и я могу вас не слышать. " +
                        "Если закрепить её не получится, сообщение уйдёт сразу. Начинать?")
                }
            }
            waiting && command in listOf("да", "отправь", "отправляй", "да отправь", "отправить") -> send()
            waiting && command in listOf("нет", "не отправляй") -> { pending = null; say("Не отправляю") }
            "скриншот" in command && words.any { it.startsWith("отправ") || it.startsWith("перешли") || it == "скинь" } -> share(words)
            command in listOf("сделай фото", "сделай фотографию", "сфотографируй", "сними фото", "щелкни") -> photo()
            else -> return false
        }
        return true
    }

    private fun ready(): ControlService? {
        val service = ControlService.instance
        when {
            context.getSystemService(KeyguardManager::class.java).isKeyguardLocked -> say("Сначала разблокируйте телефон")
            service == null -> say("Включите управление экраном в настройках плеера")
            else -> return service
        }
        return null
    }

    private fun nodes(root: AccessibilityNodeInfo?): List<AccessibilityNodeInfo> {
        val out = ArrayList<AccessibilityNodeInfo>()
        fun walk(node: AccessibilityNodeInfo, depth: Int) {
            if (depth > 40 || out.size > 500) return
            if (node.isVisibleToUser) out += node
            for (i in 0 until node.childCount) node.getChild(i)?.let { walk(it, depth + 1) }
        }
        root?.let { walk(it, 0) }
        return out
    }

    private fun label(node: AccessibilityNodeInfo) =
        "${node.text ?: ""} ${node.contentDescription ?: ""}".lowercase().replace('ё', 'е').trim()

    private fun press(node: AccessibilityNodeInfo) = ControlService.instance?.press(node) == true

    private fun messenger() = ControlService.instance?.rootInActiveWindow?.takeIf { root ->
        listOf("telegram", "whatsapp").any { it in root.packageName?.toString().orEmpty() }
    }

    private fun recordButton(): AccessibilityNodeInfo? = nodes(messenger()).lastOrNull { node ->
        val bounds = android.graphics.Rect().also { node.getBoundsInScreen(it) }
        bounds.centerY() > context.resources.displayMetrics.heightPixels / 2 && !node.isEditable &&
            listOf("голосовое", "записать", "voice message", "record", "видеосообщ", "video message").any { it in label(node) }
    }

    /** Долгое нажатие на микрофон и свайп вверх: запись закрепляется и сама не отправляется. */
    private suspend fun record() {
        val video = circle ?: return
        circle = null
        val service = ready() ?: return
        var button = recordButton() ?: return say("Не вижу кнопку записи")
        quiet()
        val isVideo = listOf("видео", "video").any { it in label(button) }
        if (video != isVideo) {
            // короткое нажатие переключает между голосовым и кружком
            press(button)
            delay(900)
            button = recordButton() ?: return say("Не получилось переключить режим записи")
        }
        delay(600)
        val bounds = android.graphics.Rect().also { button.getBoundsInScreen(it) }
        val x = bounds.exactCenterX()
        val y = bounds.exactCenterY()
        val hold = GestureDescription.StrokeDescription(Path().apply { moveTo(x, y); lineTo(x, y - 1) }, 0, 900, true)
        service.dispatchGesture(GestureDescription.Builder().addStroke(hold).build(), object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(description: GestureDescription?) {
                val up = Path().apply { moveTo(x, y - 1); lineTo(x, y - context.resources.displayMetrics.heightPixels * 0.3f) }
                service.dispatchGesture(GestureDescription.Builder().addStroke(hold.continueStroke(up, 0, 500, false)).build(), null, null)
            }
        }, null)
    }

    private fun finish(names: List<String>, done: String) {
        val button = nodes(messenger()).lastOrNull { node -> names.any { label(node) == it } }
        say(if (button != null && press(button)) done else "Не вижу эту кнопку, нажмите сами")
    }

    private suspend fun mode(video: Boolean): Boolean {
        val service = ready() ?: return false
        fun inCamera() = service.rootInActiveWindow?.packageName?.contains("camera", ignoreCase = true) == true
        if (!inCamera()) {
            if (!openCamera()) return false
            delay(2500)
        }
        val names = if (video) listOf("видео", "video") else listOf("фото", "photo")
        // подпись режима может повторяться в тексте и описании
        val tab = nodes(service.rootInActiveWindow).firstOrNull { node ->
            listOf(node.text, node.contentDescription).any { val t = it?.toString()?.trim()?.lowercase().orEmpty(); t.length <= 25 && names.any { n -> t == n || t.startsWith("$n ") || t.startsWith("$n,") } }
        }
        val done = inCamera() && tab != null && press(tab)
        say(if (done) "Режим ${names[0]}" else "Камера не показывает мне переключатель режима, переключите сами")
        return done
    }

    private suspend fun openChat(name: List<String>) {
        val service = ready() ?: return
        if (messenger() == null) return say("Сначала откройте телеграм или ватсап")
        val stems = name.filter { it.length > 0 }.map { if (it.length > 3) it.dropLast(1) else it }
        if (stems.isEmpty()) return say("Какой чат открыть?")
        repeat(4) {
            val row = nodes(service.rootInActiveWindow).firstOrNull { node ->
                val parts = label(node).split(" ")
                !node.isEditable && stems.all { stem -> parts.any { if (stem.length < 3) it == stem else it.startsWith(stem) } }
            }
            if (row != null && press(row)) return say("Открыл ${row.text ?: row.contentDescription}")
            // нет на экране — листаем ниже
            service.swipe(down = true)
            delay(900)
        }
        say("Не нашёл чат ${name.joinToString(" ")}")
    }

    private suspend fun photo() {
        val service = ready() ?: return
        fun inCamera() = service.rootInActiveWindow?.packageName?.contains("camera", ignoreCase = true) == true
        if (!inCamera()) {
            if (!openCamera()) return
            delay(2500)
        }
        if (!inCamera()) return say("Не получилось открыть камеру")
        val shutter = nodes(service.rootInActiveWindow).firstOrNull { node ->
            val text = label(node) + " " + node.viewIdResourceName.orEmpty().lowercase()
            listOf("shutter", "затвор", "спуск", "сделать фото", "сделать снимок", "take photo").any { it in text }
        }
        if (shutter == null || !press(shutter)) {
            // кнопка без подписи: нажимаем там, где затвор у большинства камер
            val screen = context.resources.displayMetrics
            val path = Path().apply { moveTo(screen.widthPixels / 2f, screen.heightPixels * 0.86f) }
            service.dispatchGesture(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, 80)).build(), null, null)
        }
        say("Снимаю")
    }

    private suspend fun screenshot(service: ControlService): Uri? {
        if (Build.VERSION.SDK_INT < 30) return null
        val bitmap = suspendCoroutine<Bitmap?> { next ->
            service.takeScreenshot(Display.DEFAULT_DISPLAY, context.mainExecutor, object : AccessibilityService.TakeScreenshotCallback {
                override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                    val copy = Bitmap.wrapHardwareBuffer(result.hardwareBuffer, result.colorSpace)?.copy(Bitmap.Config.ARGB_8888, false)
                    result.hardwareBuffer.close()
                    next.resume(copy)
                }
                override fun onFailure(errorCode: Int) = next.resume(null)
            })
        } ?: return null
        return runCatching {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "egor_${System.currentTimeMillis()}.png")
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Screenshots")
            }
            val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)!!
            context.contentResolver.openOutputStream(uri)!!.use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            uri
        }.getOrNull()
    }

    private suspend fun share(words: List<String>) {
        val service = ready() ?: return
        val app = when {
            words.any { it.startsWith("телеграм") } -> "org.telegram.messenger"
            words.any { it.startsWith("ватсап") || it.startsWith("вотсап") || it.startsWith("вацап") } -> "com.whatsapp"
            else -> return say("Повторите команду и добавьте: в телеграм или в ватсап")
        }
        val skip = listOf("скриншот", "сделай", "и", "в", "во", "на", "контакту")
        // «себе» и «мне» — это чат «Я»
        val name = words.map { if (it == "себе" || it == "мне") "я" else it }.filter { w ->
            w !in skip && listOf("отправ", "перешли", "скинь", "телеграм", "ватсап", "вотсап", "вацап").none { w.startsWith(it) }
        }
        hideIsland()
        delay(600)
        val uri = screenshot(service) ?: return say("Не получилось сделать скриншот. Выключите и снова включите управление экраном")
        deliver(uri, "image/png", app, name)
    }

    private suspend fun send() {
        val app = pending ?: return
        pending = null
        val service = ready() ?: return
        fun button() = service.rootInActiveWindow?.takeIf { it.packageName == app }
            ?.let { root -> nodes(root).firstOrNull { label(it) in listOf("отправить", "send") } }
        val first = button() ?: return say("Не вижу кнопку отправки, нажмите сами")
        if (!press(first)) return say("Не получилось, нажмите отправить сами")
        // в WhatsApp после выбора чата есть ещё экран предпросмотра
        if (app == "com.whatsapp") {
            delay(1500)
            button()?.let { press(it) }
        }
        say("Отправил")
    }
}
