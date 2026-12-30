package com.example.minimalplayer.agent

import android.accessibilityservice.GestureDescription
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Обучение действиям «покажи один раз» и выбор из нескольких галерей. */
class Macros(private val context: Context, private val say: (String) -> Unit) {
    private val store = MacroDb(context)
    private var choicesUntil = 0L
    private var name: String? = null
    private var steps = JSONArray()
    private var choices: List<Pair<String, String>> = emptyList()

    suspend fun handle(command: String): Boolean {
        if (Session.pending("LEARN_ACTION")) {
            val title = Session.target
            Session.clear()
            if (command.startsWith("да")) { start(title); return true }
            if (command.startsWith("нет")) { say("Хорошо"); return true }
        }
        if (Session.pending("RUN_MACRO")) {
            val title = Session.target
            Session.clear()
            if (command.startsWith("да")) { replay(title); return true }
            if (command.startsWith("нет")) { say("Хорошо"); return true }
        }
        if (System.currentTimeMillis() > choicesUntil) choices = emptyList()
        when {
            command.startsWith("запомни действие ") -> start(command.removePrefix("запомни действие "))
            name != null && command in listOf("стоп запись", "сохрани действие", "готово") -> save()
            command.startsWith("выполни ") && saved(command.removePrefix("выполни ")) != null ->
                // записанное действие повторяем только с подтверждения
                askRun(command.removePrefix("выполни "))
            saved(command) != null -> askRun(command)
            command in listOf("открой галерею", "открой галерея") -> gallery()
            choices.isNotEmpty() && ordinal(command) in choices.indices -> open(choices[ordinal(command)])
            else -> return false
        }
        return true
    }

    /** База сценариев читается в фоне: главный поток не должен ждать SQLite. */
    private suspend fun saved(title: String): String? = withContext(Dispatchers.IO) { store.get(title) }

    private fun askRun(title: String) {
        Session.await("RUN_MACRO", title)
        say("Выполнить действие «$title»?")
    }

    private fun ordinal(command: String) = listOf("перв", "втор", "трет").indexOfFirst { it in command }

    private fun start(title: String) {
        val service = ControlService.instance ?: return say("Не могу выполнить: нет разрешения Android на управление экраном")
        name = title.trim()
        steps = JSONArray()
        service.onClick = ::record
        say("Записываю. Нажимайте по порядку, в конце скажите: сохрани действие")
    }

    private fun record(event: AccessibilityEvent) {
        val node = event.source ?: return
        if (node.isPassword) return
        val kind = when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_SCROLLED -> "scroll"
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> "type"
            else -> "click"
        }
        val last = steps.optJSONObject(steps.length() - 1)
        // прокрутка и набор присылают много событий подряд — это один шаг
        if (kind != "click" && last?.optString("kind") == kind) {
            if (kind == "type") last.put("value", event.text.joinToString(""))
            return
        }
        val back = android.os.Build.VERSION.SDK_INT >= 28 && event.scrollDeltaY < 0
        val bounds = Rect().also { node.getBoundsInScreen(it) }
        val screen = context.resources.displayMetrics
        steps.put(
            JSONObject().put("app", event.packageName?.toString())
                .put("kind", kind).put("back", back).put("value", if (kind == "type") event.text.joinToString("") else "")
                .put("id", node.viewIdResourceName.orEmpty())
                .put("text", (node.text ?: node.contentDescription)?.toString().orEmpty())
                .put("x", bounds.exactCenterX() / screen.widthPixels.toDouble())
                .put("y", bounds.exactCenterY() / screen.heightPixels.toDouble())
        )
    }

    private suspend fun save() {
        ControlService.instance?.onClick = null
        val title = name ?: return
        name = null
        if (steps.length() == 0) return say("Не увидел ни одного нажатия")
        withContext(Dispatchers.IO) { store.put(title, steps.toString()) }
        say("Сохранил. Чтобы повторить, скажите: выполни $title")
    }

    private suspend fun replay(title: String) {
        val service = ControlService.instance ?: return say("Не могу выполнить: нет разрешения Android на управление экраном")
        val list = JSONArray(saved(title) ?: "[]")
        val app = list.optJSONObject(0)?.optString("app").orEmpty()
        if (Session.blockedPackage(app)) return say("В банковских приложениях, системных окнах и магазинах я не повторяю действия")
        context.packageManager.getLaunchIntentForPackage(app)
            ?.let { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        for (i in 0 until list.length()) {
            delay(1500)
            val step = list.getJSONObject(i)
            val text = step.optString("text")
            // необратимые шаги сам не повторяю
            if (step.optString("kind") == "click" && Session.risky(text + " " + step.optString("id")))
                return say("Дальше кнопка «$text». Нажмите её сами")
            val root = service.rootInActiveWindow ?: return say("Не вижу экран")
            if (root.packageName?.toString() != step.optString("app")) return say("Открылось другое приложение, остановился")
            val byId = step.optString("id").takeIf { it.isNotEmpty() }?.let { root.findAccessibilityNodeInfosByViewId(it) }.orEmpty()
            val found = byId.firstOrNull { text.isEmpty() || it.text?.toString() == text || it.contentDescription?.toString() == text }
                ?: text.takeIf { it.isNotEmpty() }?.let { root.findAccessibilityNodeInfosByText(it).firstOrNull() }
            val kind = step.optString("kind", "click")
            if (kind == "scroll") {
                if (!service.swipe(down = !step.optBoolean("back"))) return say("Не смог пролистнуть на шаге ${i + 1}")
                continue
            }
            if (kind == "type") {
                val field = byId.firstOrNull() ?: root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                val args = android.os.Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, step.optString("value"))
                }
                if (field?.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args) != true) return say("Не смог ввести текст на шаге ${i + 1}")
                continue
            }
            var node: AccessibilityNodeInfo? = found
            while (node != null && !node.isClickable) node = node.parent
            if (node?.performAction(AccessibilityNodeInfo.ACTION_CLICK) != true) {
                // элемент не нашёлся: нажимаем в то же место в долях экрана
                val screen = context.resources.displayMetrics
                val path = Path().apply {
                    moveTo((step.getDouble("x") * screen.widthPixels).toFloat(), (step.getDouble("y") * screen.heightPixels).toFloat())
                }
                val sent = service.dispatchGesture(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, 80)).build(), null, null)
                if (!sent) return say("Не получилось на шаге ${i + 1}, остановился")
            }
        }
        say("Готово")
    }

    private fun gallery() {
        val manager = context.packageManager
        choices = manager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { it.loadLabel(manager).toString() to it.activityInfo.packageName }
            .filter { (label, pkg) -> "gallery" in pkg || "photos" in pkg || label.lowercase().let { "галере" in it || it == "фото" } }
            .distinctBy { it.second }.take(3)
        when (choices.size) {
            0 -> say("Не нашёл галерею")
            1 -> open(choices[0])
            else -> { choicesUntil = System.currentTimeMillis() + 60_000; say("Нашёл несколько: " + choices.mapIndexed { i, c -> "${i + 1}, ${c.first}" }.joinToString("; ") + ". Какую открыть?") }
        }
    }

    private fun open(choice: Pair<String, String>) {
        choices = emptyList()
        val intent = context.packageManager.getLaunchIntentForPackage(choice.second) ?: return say("Не получается открыть")
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        say("Открываю ${choice.first}")
    }
}

/** Локальная база сценариев. */
private class MacroDb(context: Context) : android.database.sqlite.SQLiteOpenHelper(context, "egor_macros.db", null, 1) {
    override fun onCreate(db: android.database.sqlite.SQLiteDatabase) =
        db.execSQL("CREATE TABLE macros(name TEXT PRIMARY KEY, steps TEXT NOT NULL)")
    override fun onUpgrade(db: android.database.sqlite.SQLiteDatabase, from: Int, to: Int) {}
    fun get(name: String): String? = readableDatabase.rawQuery("SELECT steps FROM macros WHERE name=?", arrayOf(name))
        .use { if (it.moveToFirst()) it.getString(0) else null }
    fun put(name: String, steps: String) {
        writableDatabase.execSQL("INSERT OR REPLACE INTO macros VALUES(?,?)", arrayOf(name, steps))
    }
}
