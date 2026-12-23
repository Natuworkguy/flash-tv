package dev.flashproject.tv

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.KeyEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * What shows over whatever is on the TV while Flash listens and answers: a warm glow rising from the bottom of the
 * screen, and on it a pill with Flash's spark, the voice as a moving line of bars, and how to stop; the words above it.
 */
class GlowView(context: Context, private val onBack: () -> Unit, private val onSend: () -> Unit = {}) : View(context) {
    enum class Mode { LISTENING, THINKING, SPEAKING }

    var mode = Mode.LISTENING
    var words = ""
        set(v) { field = v; invalidate() }
    private var shown = 0f              // 0 hidden .. 1 fully up
    private var level = 0f              // the voice's loudness, eased
    private val levels = FloatArray(72)
    private var t0 = System.nanoTime()

    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pillEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f }
    private val bar = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val spark = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND; color = Color.rgb(40, 22, 14) }
    private val keycap = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(150, 70, 30, 18) }
    private val small = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(48, 24, 16); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val keyText = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(255, 236, 226); typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }
    private val said = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        setShadowLayer(14f, 0f, 2f, Color.argb(160, 60, 20, 10))
    }

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        setLayerType(LAYER_TYPE_HARDWARE, null)
    }

    fun show() { animateTo(1f) }
    fun hide(then: () -> Unit) { animateTo(0f, then) }

    private var anim: ValueAnimator? = null
    private fun animateTo(target: Float, then: (() -> Unit)? = null) {
        anim?.cancel()
        anim = ValueAnimator.ofFloat(shown, target).apply {
            duration = if (target > shown) 520 else 380
            interpolator = DecelerateInterpolator(1.6f)
            addUpdateListener { shown = it.animatedValue as Float; invalidate() }
            if (then != null) addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: android.animation.Animator) { then() }
            })
            start()
        }
    }

    /** The microphone's loudness now, 0..1. */
    fun feed(loud: Float) {
        level += (loud - level) * .35f
        System.arraycopy(levels, 1, levels, 0, levels.size - 1)
        levels[levels.size - 1] = level
        postInvalidateOnAnimation()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_BACK || event.keyCode == KeyEvent.KEYCODE_ESCAPE) {
            if (event.action == KeyEvent.ACTION_UP) onBack()
            return true
        }
        // OK sends what has been said so far, without waiting for a quiet moment
        if (mode == Mode.LISTENING && event.keyCode in intArrayOf(KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
                KeyEvent.KEYCODE_NUMPAD_ENTER)) {
            if (event.action == KeyEvent.ACTION_UP) onSend()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val t = (System.nanoTime() - t0) / 1e9f
        val a = shown
        if (a <= 0.001f) return
        // ---- the glow: warm, deepest at the foot of the screen, breathing with the voice ----
        val breathe = .92f + .08f * sin(t * 1.7f) + level * .25f
        val gh = h * .62f * breathe
        glow.shader = LinearGradient(0f, h, 0f, h - gh,
            intArrayOf(Color.argb((235 * a).toInt(), 232, 108, 62), Color.argb((150 * a).toInt(), 214, 92, 58),
                Color.argb((55 * a).toInt(), 160, 70, 60), Color.argb(0, 120, 50, 50)),
            floatArrayOf(0f, .3f, .7f, 1f), Shader.TileMode.CLAMP)
        c.drawRect(0f, h - gh, w, h, glow)
        // a brighter bloom behind the pill, drifting a little
        val cx = w / 2 + sin(t * .6f) * w * .05f
        glow.shader = RadialGradient(cx, h * .98f, w * .42f,
            intArrayOf(Color.argb((170 * a).toInt(), 255, 150, 100), Color.argb(0, 255, 140, 90)),
            null, Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w, h, glow)
        // ---- the pill ----
        val ph = h * .085f
        val pw = min(w * .52f, ph * 11f)
        val lift = (1 - a) * ph * 1.4f
        val top = h - h * .13f - ph + lift
        val r = RectF(w / 2 - pw / 2, top, w / 2 + pw / 2, top + ph)
        pill.shader = LinearGradient(r.left, r.top, r.right, r.bottom,
            intArrayOf(Color.argb((235 * a).toInt(), 250, 190, 168), Color.argb((235 * a).toInt(), 244, 168, 140)),
            null, Shader.TileMode.CLAMP)
        c.drawRoundRect(r, ph * .28f, ph * .28f, pill)
        pillEdge.color = Color.argb((90 * a).toInt(), 255, 230, 220)
        c.drawRoundRect(r, ph * .28f, ph * .28f, pillEdge)
        // Flash's spark, turning slowly while it thinks
        val sx = r.left + ph * .62f
        val sy = r.centerY()
        val sr = ph * .26f
        spark.strokeWidth = ph * .055f
        val turn = if (mode == Mode.THINKING) t * 2.4f else 0f
        for (k in 0 until 8) {
            val ang = turn + k * (PI / 4).toFloat()
            val inner = sr * .18f
            c.drawLine(sx + cos(ang) * inner, sy + sin(ang) * inner, sx + cos(ang) * sr, sy + sin(ang) * sr, spark)
        }
        // the voice: a line of thin bars, the newest on the right
        val bx0 = r.left + ph * 1.35f
        val bx1 = r.right - ph * (if (mode == Mode.LISTENING) 4.4f else 2.9f)
        val n = levels.size
        val step = (bx1 - bx0) / n
        bar.strokeWidth = max(2f, step * .45f)
        for (i in 0 until n) {
            val v = when (mode) {
                Mode.LISTENING -> levels[i]
                Mode.THINKING -> .12f + .1f * sin(t * 6f - i * .25f)
                Mode.SPEAKING -> .2f + .25f * (sin(t * 9f - i * .5f) * .5f + .5f) * (sin(t * 2.3f + i * .13f) * .5f + .5f)
            }
            val hh = max(ph * .05f, min(ph * .62f, ph * (.06f + v * 1.3f)))
            bar.color = Color.argb((210 * a).toInt(), 64, 30, 20)
            val x = bx0 + i * step
            c.drawLine(x, sy - hh / 2, x, sy + hh / 2, bar)
        }
        // how to stop it: the remote's Back key, as a keycap
        small.textSize = ph * .3f
        keyText.textSize = ph * .22f
        val label = if (mode == Mode.LISTENING) "to stop · OK sends" else "to stop"
        val lw = small.measureText(label)
        val kw = keyText.measureText("BACK") + ph * .3f
        val kx = r.right - ph * .45f - lw - ph * .2f - kw
        val kr = RectF(kx, sy - ph * .2f, kx + kw, sy + ph * .2f)
        keycap.alpha = (150 * a).toInt()
        c.drawRoundRect(kr, ph * .07f, ph * .07f, keycap)
        c.drawText("BACK", kr.left + ph * .15f, sy + keyText.textSize * .36f, keyText)
        c.drawText(label, kr.right + ph * .2f, sy + small.textSize * .35f, small)
        // the words: what was heard, then the answer, above the pill
        if (words.isNotEmpty()) {
            said.textSize = h * .036f
            said.alpha = (255 * a).toInt()
            val maxW = (w * .62f).toInt()
            val layout = StaticLayout.Builder.obtain(words, 0, words.length, said, maxW)
                .setAlignment(Layout.Alignment.ALIGN_CENTER).setMaxLines(4)
                .setEllipsize(android.text.TextUtils.TruncateAt.END).build()
            c.save()
            c.translate(w / 2 - maxW / 2, top - h * .03f - layout.height)
            layout.draw(c)
            c.restore()
        }
        if (mode != Mode.LISTENING || a < 1f) postInvalidateOnAnimation()
    }
}
