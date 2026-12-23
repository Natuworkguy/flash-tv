package dev.flashproject.tv

import android.graphics.Bitmap
import android.graphics.Color
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * A picture of the TV's screen for Flash, so the model sees what is on it: taken through Flash TV controls (Android
 * 11 and up), made small (few pixels are enough to tell what is on, and each one costs the model) and sent as a base64
 * JPEG. A protected video comes out black, so a black picture is said (DARK), not sent. WHY says why there is none.
 */
class Snapshot private constructor(val jpeg: String, val dark: Boolean, val why: String) {
    companion object {
        const val MAX_WIDTH = 960
        const val QUALITY = 70
        const val MAX_BYTES = 500_000

        /** The screen as it is now, waiting up to MS: a bitmap, or null and why not (TVControlService.SECURE for an
         *  app that keeps its screen from being captured). HIDE_GLOW keeps Flash's glow out of it: hidden for the
         *  moment it is taken. Off the main thread. */
        fun capture(controls: TVControlService, hideGlow: Boolean = false, ms: Long = 2500): Pair<Bitmap?, String> {
            val showAgain = if (hideGlow) ListenService.hideGlowForPicture() else null
            try {
                var shot = once(controls, ms)
                // Android takes one at most every third of a second or so
                if (shot.first == null && shot.second == TVControlService.TOO_SOON) {
                    Thread.sleep(400)
                    shot = once(controls, ms)
                }
                return shot
            } finally {
                showAgain?.invoke()
            }
        }

        private fun once(controls: TVControlService, ms: Long): Pair<Bitmap?, String> {
            val done = CountDownLatch(1)
            val late = AtomicBoolean(false)
            var got: Pair<Bitmap?, String> = null to "it took too long"
            controls.picture { bitmap, why ->
                // one that comes after it was given up on is let go
                if (late.get()) bitmap?.recycle() else got = bitmap to why
                done.countDown()
            }
            if (!done.await(ms, TimeUnit.MILLISECONDS)) {
                late.set(true)
                return null to "it took too long"
            }
            return got
        }

        /** BITMAP made small to send (and recycled), or what came of it when there is none. */
        fun make(bitmap: Bitmap?, why: String): Snapshot {
            if (bitmap == null) {
                return if (why == TVControlService.SECURE) Snapshot("", true, "") else Snapshot("", false, why)
            }
            try {
                if (black(bitmap)) return Snapshot("", true, "")
                val scale = minOf(1f, MAX_WIDTH.toFloat() / bitmap.width)
                val small = if (scale < 1f) Bitmap.createScaledBitmap(
                    bitmap, (bitmap.width * scale).toInt(), (bitmap.height * scale).toInt(), true) else bitmap
                val bytes = ByteArrayOutputStream().also { small.compress(Bitmap.CompressFormat.JPEG, QUALITY, it) }
                    .toByteArray()
                if (small !== bitmap) small.recycle()
                if (bytes.size > MAX_BYTES) return Snapshot("", false, "it was too big to send")
                return Snapshot(Base64.encodeToString(bytes, Base64.NO_WRAP), false, "")
            } catch (e: Exception) {
                return Snapshot("", false, "it couldn't be made small")
            } finally {
                bitmap.recycle()
            }
        }

        /** Takes a picture of the screen now and makes it small to send (see capture). */
        fun take(controls: TVControlService, hideGlow: Boolean = false, ms: Long = 2500): Snapshot {
            val (bitmap, why) = capture(controls, hideGlow, ms)
            return make(bitmap, why)
        }

        /** Whether it is all black: a protected video comes out that way. */
        private fun black(b: Bitmap): Boolean {
            for (y in 0 until 18) for (x in 0 until 32) {
                val p = b.getPixel(x * (b.width - 1) / 31, y * (b.height - 1) / 17)
                if (Color.red(p) + Color.green(p) + Color.blue(p) > 30) return false
            }
            return true
        }
    }
}
