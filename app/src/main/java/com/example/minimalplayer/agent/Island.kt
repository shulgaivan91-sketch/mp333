package com.example.minimalplayer.agent

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.TextPaint
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.WindowManager

/** Облачко в цветах заката с отражением на воде у выреза камеры, поверх любых приложений. */
class Island(private val context: Context) {
    private val manager = context.getSystemService(WindowManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private var view: Pill? = null
    private val remove = Runnable { hide() }

    fun show(text: String, ms: Long) {
        if (!Settings.canDrawOverlays(context)) return
        handler.removeCallbacks(remove)
        val pill = view ?: Pill(context).also {
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, dp(200f).toInt(),
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            )
            params.gravity = Gravity.TOP
            // иначе Android не пропускает касания сквозь окно
            params.alpha = 0.8f
            params.layoutInDisplayCutoutMode =
                if (Build.VERSION.SDK_INT >= 30) WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                else WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            if (runCatching { manager.addView(it, params) }.isFailure) return
            view = it
        }
        pill.text = text
        pill.invalidate()
        handler.postDelayed(remove, ms)
    }

    private var touch: View? = null

    /** Пока Егор говорит, касание верха экрана его останавливает. */
    fun stopTap(action: (() -> Unit)?) {
        touch?.let { runCatching { manager.removeView(it) } }
        touch = null
        if (action == null || !Settings.canDrawOverlays(context)) return
        val area = View(context)
        area.setOnClickListener { action() }
        val params = WindowManager.LayoutParams(
            dp(220f).toInt(), dp(90f).toInt(), WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )
        params.gravity = Gravity.TOP
        if (runCatching { manager.addView(area, params) }.isSuccess) touch = area
    }

    private var call: View? = null

    /** Красная трубка, пока идёт разговор. */
    fun callButton(action: (() -> Unit)?) {
        call?.let { runCatching { manager.removeView(it) } }
        call = null
        if (action == null || !Settings.canDrawOverlays(context)) return
        val button = android.widget.TextView(context).apply {
            text = "📞 Отбой"
            setTextColor(Color.WHITE)
            textSize = 15f
            gravity = Gravity.CENTER
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0xFFE5484D.toInt()); cornerRadius = dp(28f)
            }
            setOnClickListener { action() }
        }
        val params = WindowManager.LayoutParams(
            dp(120f).toInt(), dp(52f).toInt(), WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT
        )
        params.gravity = Gravity.BOTTOM or Gravity.END
        params.x = dp(16f).toInt()
        params.y = dp(120f).toInt()
        if (runCatching { manager.addView(button, params) }.isSuccess) call = button
    }

    fun hide() {
        stopTap(null)
        handler.removeCallbacks(remove)
        view?.let { old -> old.animate().alpha(0f).setDuration(350).withEndAction { runCatching { manager.removeView(old) } } }
        view = null
    }

    private fun dp(v: Float) = v * context.resources.displayMetrics.density

    /** Светящееся кольцо вокруг камеры с «волной голоса» внизу. */
    private inner class Pill(c: Context) : View(c) {
        var text = ""
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF0B0B14.toInt() }
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
        private val letters = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE; textSize = dp(13f); textAlign = Paint.Align.CENTER
            setShadowLayer(dp(4f), 0f, 0f, Color.BLACK)
        }
        private val colors = intArrayOf(0xFF35E0FF.toInt(), 0xFF7B8CFF.toInt(), 0xFFE45CFF.toInt(), 0xFFFFB35C.toInt())
        private val path = Path()

        override fun onDraw(canvas: Canvas) {
            val t = (SystemClock.uptimeMillis() % 600000) / 1000f
            val camera = rootWindowInsets?.displayCutout?.boundingRects?.firstOrNull { it.top < height / 2 }
            val half = dp(76f)
            val cx = (camera?.exactCenterX() ?: (width / 2f)).coerceIn(half + dp(16f), width - half - dp(16f))
            val top = dp(4f)
            val low = maxOf(camera?.bottom?.toFloat() ?: dp(30f), dp(30f)) + dp(18f)
            val r = (low - top) / 2
            val swell = dp(12f) + dp(4f) * kotlin.math.sin(t * 4f)
            path.rewind()
            path.moveTo(cx - half + r, top)
            path.lineTo(cx + half - r, top)
            path.cubicTo(cx + half + r * 0.3f, top, cx + half + r * 0.3f, low, cx + half - r, low)
            path.cubicTo(cx + dp(30f), low, cx + dp(22f), low + swell, cx, low + swell)
            path.cubicTo(cx - dp(22f), low + swell, cx - dp(30f), low, cx - half + r, low)
            path.cubicTo(cx - half - r * 0.3f, low, cx - half - r * 0.3f, top, cx - half + r, top)
            path.close()
            canvas.drawPath(path, fill)
            val turn = Matrix().apply { setRotate(kotlin.math.sin(t) * 25f, cx, low) }
            line.shader = android.graphics.LinearGradient(cx - half, top, cx + half, low, colors, null, android.graphics.Shader.TileMode.MIRROR)
                .apply { setLocalMatrix(turn) }
            for ((w, a) in listOf(16f to 30, 9f to 70, 3f to 255)) {
                line.strokeWidth = dp(w)
                line.alpha = a
                canvas.drawPath(path, line)
            }
            line.shader = null
            line.color = Color.WHITE
            line.strokeWidth = dp(1.5f)
            for (i in -14..14) {
                val h = dp(1f) + dp(9f) * (1f - kotlin.math.abs(i) / 15f) * kotlin.math.abs(kotlin.math.sin(t * 7f + i * 0.9f))
                canvas.drawLine(cx + i * dp(3.2f), low - h, cx + i * dp(3.2f), low + h, line)
            }
            val shown = TextUtils.ellipsize(text, letters, width - dp(48f), TextUtils.TruncateAt.END)
            canvas.drawText(shown.toString(), width / 2f, low + swell + dp(24f), letters)
            postInvalidateOnAnimation()
        }
    }
}
