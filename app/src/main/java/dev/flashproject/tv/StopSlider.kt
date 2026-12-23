package dev.flashproject.tv

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * A slider with a few named stops (TV control: Off, Basic, Advanced). The remote's left and right move it, OK moves
 * to the next stop, and a tap on a stop picks it. ON_CHANGE gets the new stop each time it moves. LOCKED stops are
 * drawn dim and can't be picked: moving to one leaves the slider where it is and tells ON_LOCKED, so it can say why.
 */
class StopSlider(
    context: Context,
    private val stops: List<String>,
    start: Int,
    private val locked: Set<Int> = emptySet(),
    private val onLocked: (Int) -> Unit = {},
    private val onChange: (Int) -> Unit,
) : View(context) {
    var value = start.coerceIn(0, stops.size - 1)
        private set

    private val density = resources.displayMetrics.density
    private fun px(dp: Float) = dp * density

    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = px(4f); strokeCap = Paint.Cap.ROUND }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = px(2f) }
    private val words = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; textSize = px(17f) }
    private val box = Paint(Paint.ANTI_ALIAS_FLAG)
    private val area = RectF()

    init {
        isFocusable = true
        isClickable = true
        minimumHeight = px(92f).toInt()
        describe()
    }

    /** Moves to stop TO, if it is one and another than now. */
    fun set(to: Int) {
        if (to !in stops.indices || to == value) return
        if (to in locked) {
            onLocked(to)
            return
        }
        value = to
        describe()
        invalidate()
        sendAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_SELECTED)
        onChange(to)
    }

    private fun describe() {
        val shut = locked.filter { it in stops.indices }.joinToString(", ") { stops[it] }
        contentDescription = "${stops[value]}, ${value + 1} of ${stops.size}" +
            if (shut.isEmpty()) "" else ". $shut can't be chosen now"
        if (Build.VERSION.SDK_INT >= 30) stateDescription = stops[value]
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(getDefaultSize(suggestedMinimumWidth, widthMeasureSpec),
            resolveSize(px(92f).toInt(), heightMeasureSpec))
    }

    private fun stopX(i: Int): Float {
        val edge = px(60f)
        val span = width - 2 * edge
        return if (stops.size < 2) width / 2f else edge + span * i / (stops.size - 1)
    }

    override fun onDraw(canvas: Canvas) {
        area.set(0f, 0f, width.toFloat(), height.toFloat())
        box.color = if (isFocused) Color.argb(60, 255, 255, 255) else Color.argb(26, 255, 255, 255)
        canvas.drawRoundRect(area, px(22f), px(22f), box)
        if (isFocused) {
            ring.color = Color.argb(180, 255, 220, 200)
            area.inset(px(1f), px(1f))
            canvas.drawRoundRect(area, px(22f), px(22f), ring)
        }
        val y = px(32f)
        line.color = Color.argb(70, 255, 255, 255)
        canvas.drawLine(stopX(0), y, stopX(stops.size - 1), y, line)
        line.color = PEACH
        canvas.drawLine(stopX(0), y, stopX(value), y, line)
        for (i in stops.indices) {
            val shut = i in locked
            dot.color = when {
                i <= value -> PEACH
                shut -> Color.argb(50, 255, 255, 255)
                else -> Color.argb(120, 255, 255, 255)
            }
            canvas.drawCircle(stopX(i), y, px(6f), dot)
            val chosen = i == value
            words.color = when {
                chosen -> Color.WHITE
                shut -> Color.argb(80, 255, 255, 255)
                else -> Color.argb(170, 255, 255, 255)
            }
            words.typeface = Typeface.create("sans-serif-medium", if (chosen) Typeface.BOLD else Typeface.NORMAL)
            canvas.drawText(stops[i], stopX(i), px(72f), words)
        }
        dot.color = PEACH
        canvas.drawCircle(stopX(value), y, px(13f), dot)
        ring.color = if (isFocused) Color.WHITE else Color.argb(200, 40, 20, 14)
        canvas.drawCircle(stopX(value), y, px(13f), ring)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean = when (keyCode) {
        // left and right always stay on the slider, so moving it never jumps focus elsewhere
        KeyEvent.KEYCODE_DPAD_LEFT -> { set(value - 1); true }
        KeyEvent.KEYCODE_DPAD_RIGHT -> { set(value + 1); true }
        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
            set((value + 1) % stops.size)
            true
        }
        else -> super.onKeyDown(keyCode, event)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.action == MotionEvent.ACTION_UP) {
            val nearest = stops.indices.minByOrNull { kotlin.math.abs(stopX(it) - event.x) } ?: value
            set(nearest)
            performClick()
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: android.graphics.Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        invalidate()
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = "android.widget.SeekBar"
        info.rangeInfo = AccessibilityNodeInfo.RangeInfo.obtain(
            AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_INT, 0f, (stops.size - 1).toFloat(), value.toFloat())
    }

    companion object {
        private val PEACH = Color.rgb(246, 170, 140)
    }
}
