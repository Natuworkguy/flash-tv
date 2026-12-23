package dev.flashproject.tv

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.drawable.Drawable

/** Layered dusk silhouettes, drawn once per layout at the TV's native resolution. */
internal class EmberBackground : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ridge = Path()

    override fun draw(canvas: Canvas) {
        val checkpoint = canvas.save()
        canvas.scale(bounds.width() / 1000f, bounds.height() / 560f)
        paint.shader = dusk
        canvas.drawRect(0f, 0f, 1000f, 560f, paint)
        paint.shader = null
        ridge.reset()
        ridge.moveTo(0f, 455f)
        ridge.cubicTo(230f, 365f, 365f, 520f, 640f, 442f)
        ridge.cubicTo(800f, 395f, 880f, 390f, 1000f, 324f)
        ridge.lineTo(1000f, 560f)
        ridge.lineTo(0f, 560f)
        ridge.close()
        paint.color = 0xff3b302f.toInt()
        canvas.drawPath(ridge, paint)
        ridge.reset()
        ridge.moveTo(0f, 408f)
        ridge.cubicTo(280f, 433f, 400f, 565f, 720f, 474f)
        ridge.cubicTo(850f, 438f, 930f, 451f, 1000f, 423f)
        ridge.lineTo(1000f, 560f)
        ridge.lineTo(0f, 560f)
        ridge.close()
        paint.color = 0xff282526.toInt()
        canvas.drawPath(ridge, paint)
        canvas.restoreToCount(checkpoint)
    }

    private val dusk = RadialGradient(810f, 505f, 720f,
        intArrayOf(0xffae7054.toInt(), 0xff66483f.toInt(), 0xff383132.toInt(), 0xff222224.toInt()),
        floatArrayOf(0f, .3f, .68f, 1f), Shader.TileMode.CLAMP)
    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(filter: ColorFilter?) {}
    @Deprecated("Android Drawable API")
    override fun getOpacity() = PixelFormat.OPAQUE
}
