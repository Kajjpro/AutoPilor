package com.autopilot.app.platform

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.autopilot.core.model.Bounds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Small floating control strip shown over other apps: Stop and Pause during a run, Capture while picking an element.
 * An accessibility overlay needs no "draw over other apps" permission.
 */
@SuppressLint("ClickableViewAccessibility")
class ControlOverlay(private val service: AccessibilityService) {
    class Button(val label: String, val color: Int, val onClick: () -> Unit)

    private val wm = service.getSystemService(WindowManager::class.java)
    private var view: LinearLayout? = null
    private var status: TextView? = null
    private val buttons = mutableListOf<TextView>()
    private var params = WindowManager.LayoutParams()

    @Volatile private var area: Bounds? = null

    /** Where the strip is, in display pixels; null while hidden. Safe to call from any thread. */
    fun bounds(): Bounds? = area

    /** Main thread only, like every method that touches views. */
    fun show(text: String, actions: List<Button>) {
        if (view != null) { update(text, actions); return }
        val strip = LinearLayout(service).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(4), dp(6), dp(4))
            background = GradientDrawable().apply {
                cornerRadius = dp(26).toFloat()
                setColor(0xF2141A1F.toInt())
                setStroke(dp(1), 0xFF35404A.toInt())
            }
        }
        status = label(text, 0xFFE8EDF0.toInt()).apply {
            maxWidth = dp(112)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, 0, dp(6), 0)
        }
        strip.addView(status)
        buttons.clear()
        actions.forEach { addButton(strip, it) }
        strip.setOnTouchListener(Dragger())
        strip.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> remember() }

        val size = displaySize(service)
        params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(8)
            y = (size.y * 0.72f).toInt()
            if (Build.VERSION.SDK_INT >= 30) {
                fitInsetsTypes = 0
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
        }
        wm.addView(strip, params)
        view = strip
    }

    private fun update(text: String, actions: List<Button>) {
        status?.text = text
        val strip = view ?: return
        if (actions.map { it.label } != buttons.map { it.text.toString() }) {
            buttons.forEach(strip::removeView)
            buttons.clear()
            actions.forEach { addButton(strip, it) }
        }
    }

    fun hide() {
        view?.let { runCatching { wm.removeViewImmediate(it) } }
        view = null
        status = null
        buttons.clear()
        area = null
    }

    /** Moves out of the way when an automated tap would otherwise land on the strip itself. */
    suspend fun stepAside(x: Int, y: Int) {
        val b = area ?: return
        val margin = dp(8)
        if (x < b.left - margin || x > b.right + margin || y < b.top - margin || y > b.bottom + margin) return
        move(up = y > displaySize(service).y / 2)
    }

    /** Swaps between its two resting places, so that nothing stays hidden behind it. */
    suspend fun uncover() {
        if (area != null) move(up = params.y > displaySize(service).y / 2)
    }

    private suspend fun move(up: Boolean) {
        withContext(Dispatchers.Main.immediate) {
            val v = view ?: return@withContext
            params.y = if (up) dp(96) else (displaySize(service).y * 0.72f).toInt()
            wm.updateViewLayout(v, params)
            remember()
        }
        delay(150) // Let the window manager apply the move before anything else happens.
    }

    /** The window ignores system bar insets, so its layout position is also its position on the display. */
    private fun remember() {
        val v = view ?: return
        if (v.width > 0) area = Bounds(params.x, params.y, params.x + v.width, params.y + v.height)
    }

    private fun addButton(strip: LinearLayout, b: Button) {
        val v = label(b.label, b.color).apply {
            typeface = Typeface.DEFAULT_BOLD
            minHeight = dp(48)
            minWidth = dp(48)
            gravity = Gravity.CENTER
            setPadding(dp(12), 0, dp(12), 0)
            contentDescription = b.label
            setOnClickListener { b.onClick() }
        }
        buttons += v
        strip.addView(v)
    }

    private fun label(text: String, color: Int) = TextView(service).apply {
        this.text = text
        setTextColor(color)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
    }

    private inner class Dragger : View.OnTouchListener {
        private var startX = 0; private var startY = 0
        private var downX = 0f; private var downY = 0f
        override fun onTouch(v: View, e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { startX = params.x; startY = params.y; downX = e.rawX; downY = e.rawY }
                MotionEvent.ACTION_MOVE -> {
                    val size = displaySize(service)
                    params.x = (startX + (e.rawX - downX).toInt()).coerceIn(0, (size.x - v.width).coerceAtLeast(0))
                    params.y = (startY + (e.rawY - downY).toInt()).coerceIn(0, (size.y - v.height).coerceAtLeast(0))
                    wm.updateViewLayout(v, params)
                }
                MotionEvent.ACTION_UP -> remember()
            }
            return true
        }
    }

    private fun dp(v: Int) = (v * service.resources.displayMetrics.density).toInt()
}
