package dev.flashproject.tv

import android.graphics.*
import android.graphics.drawable.Drawable

/** Preserves each scene's proportions with crisp, whole-pixel scaling and a local reading shade. */
internal class TVWallpaper(private val scene: Bitmap) : Drawable() {
    private val paint = Paint().apply { isFilterBitmap = false; isAntiAlias = false }
    override fun draw(canvas: Canvas) {
        val scale = kotlin.math.ceil(maxOf(bounds.width().toDouble() / scene.width, bounds.height().toDouble() / scene.height)).toFloat().coerceAtLeast(1f)
        val w = scene.width * scale
        val h = scene.height * scale
        val left = kotlin.math.floor(bounds.exactCenterX() - w / 2)
        val top = kotlin.math.floor(bounds.exactCenterY() - h / 2)
        paint.shader = null
        canvas.drawBitmap(scene, null, RectF(left, top, left + w, top + h), paint)
        run {
            paint.shader = RadialGradient(bounds.exactCenterX(), bounds.exactCenterY(),
                bounds.width() * .6f, intArrayOf(0x900f0e12.toInt(), 0x100f0e12), null, Shader.TileMode.CLAMP)
            canvas.drawRect(bounds, paint)
            paint.shader = null
        }
    }
    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(filter: ColorFilter?) {}
    @Deprecated("Android Drawable API")
    override fun getOpacity() = PixelFormat.OPAQUE
}
