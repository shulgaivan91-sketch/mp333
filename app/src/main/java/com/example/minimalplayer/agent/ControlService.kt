package com.example.minimalplayer.agent

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/** Специальные возможности: кнопки «домой», «назад», прокрутка и нажатия по голосовой команде. */
class ControlService : AccessibilityService() {
    var onClick: ((AccessibilityEvent) -> Unit)? = null

    override fun onServiceConnected() { instance = this }
    /** Сейчас на экране камера. */
    @Volatile var cameraOpen = false
        private set
    private var mark: View? = null

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val app = event?.packageName?.toString() ?: return
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            if (event.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED) lastClick = System.currentTimeMillis()
            if (app != packageName) onClick?.invoke(event)
            return
        }
        // свои окна, шторка и клавиатура не означают, что камеру закрыли
        if (app == packageName || app == "com.android.systemui" || "inputmethod" in app) return
        cameraOpen = app.contains("camera", ignoreCase = true)
        showMark(cameraOpen)
    }

    /** Невидимая точка поверх камеры: так Android считает службу активной и может оставить ей микрофон. */
    private fun showMark(show: Boolean) {
        val windows = getSystemService(WindowManager::class.java)
        if (show && mark == null) {
            val view = View(this)
            val params = WindowManager.LayoutParams(
                1, 1, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                PixelFormat.TRANSLUCENT
            )
            if (runCatching { windows.addView(view, params) }.isSuccess) mark = view
        } else if (!show) {
            mark?.let { runCatching { windows.removeView(it) } }
            mark = null
        }
    }
    override fun onInterrupt() {}
    override fun onUnbind(intent: Intent?): Boolean {
        showMark(false)
        instance = null
        return super.onUnbind(intent)
    }

    /** down = true: палец идёт снизу вверх, список листается вниз. false — жест не принят системой. */
    fun swipe(down: Boolean): Boolean =
        if (down) stroke(0.5f, 0.72f, 0.5f, 0.28f, 300) else stroke(0.5f, 0.28f, 0.5f, 0.72f, 300)

    /** left = true: палец идёт справа налево. */
    fun swipeSide(left: Boolean): Boolean =
        if (left) stroke(0.85f, 0.5f, 0.15f, 0.5f, 250) else stroke(0.15f, 0.5f, 0.85f, 0.5f, 250)

    /** Координаты в долях настоящего экрана. */
    private fun stroke(x1: Float, y1: Float, x2: Float, y2: Float, ms: Long): Boolean {
        val screen = resources.displayMetrics
        val path = Path().apply {
            moveTo(screen.widthPixels * x1, screen.heightPixels * y1)
            lineTo(screen.widthPixels * x2, screen.heightPixels * y2)
        }
        return dispatchGesture(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, ms)).build(), null, null)
    }

    /** Нажимает элемент; если приложение не принимает программный клик, касается его центра. */
    fun press(node: AccessibilityNodeInfo): Boolean {
        var target: AccessibilityNodeInfo? = node
        while (target != null && !target.isClickable) target = target.parent
        if (target?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) return true
        val bounds = Rect().also { node.getBoundsInScreen(it) }
        if (!node.isVisibleToUser || bounds.isEmpty) return false
        val path = Path().apply { moveTo(bounds.exactCenterX(), bounds.exactCenterY()) }
        return dispatchGesture(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, 80)).build(), null, null)
    }

    /** Нажимает кнопку или строку с такой надписью в открытом приложении. */
    fun click(text: String): Boolean {
        val root = rootInActiveWindow ?: return false
        return root.findAccessibilityNodeInfosByText(text).any { press(it) }
    }

    companion object {
        var instance: ControlService? = null
        @Volatile var lastClick = 0L
    }
}

/** Разбирает «свайпни влево», «листай вниз». Возвращает, куда движется палец: up, down, left, right. */
fun swipeDirection(command: String): String? {
    val words = command.split(" ")
    // «свайп» называет движение пальца, «листай» — куда смотреть: это противоположные стороны
    val finger = listOf("свайп", "смахни").any { words[0].startsWith(it) }
    val scroll = listOf("листай", "листни", "пролист", "перелист", "прокрути").any { words[0].startsWith(it) }
    if (!finger && !scroll) return null
    val said = when {
        "вверх" in words -> "up"
        "влево" in words || "налево" in words -> "left"
        "вправо" in words || "направо" in words -> "right"
        else -> "down"
    }
    if (finger) return if ("вверх" !in words && said == "down" && "вниз" !in words) "up" else said
    return when (said) { "up" -> "down"; "down" -> "up"; "left" -> "right"; else -> "left" }
}
