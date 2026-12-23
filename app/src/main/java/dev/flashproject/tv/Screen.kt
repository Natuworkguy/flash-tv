package dev.flashproject.tv

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * What was on the TV as Flash was spoken to, sent to Flash on the computer with what was said (its "screen"): a
 * picture of it (see Snapshot), which is what the model goes by, the app in front, what is playing, and the words on
 * the screen, which the model gets only when it can't see the picture. The picture is taken first, before Flash's
 * glow covers the screen, or with the glow hidden for the moment it is taken. Flash's own screen is never sent.
 */
class Screen private constructor(
    context: Context,
    private val withPicture: Boolean,
    private val hideGlow: Boolean,
) {
    private val app = context.applicationContext
    private val taken = CountDownLatch(1)     // the picture is taken: the glow can come up
    private val finished = CountDownLatch(1)  // and made small enough to send
    @Volatile private var jpeg = ""
    @Volatile private var dark = false
    @Volatile private var front: TVControlService.Front? = null
    @Volatile private var playing: JSONObject? = null
    private val missing = Collections.synchronizedList(ArrayList<String>())

    private fun start() {
        playing = try { NowPlaying.read(app) } catch (_: Exception) { null }
        if (playing == null && !NowPlaying.allowed(app)) missing.add("what is playing (Flash needs notification access)")
        val controls = TVControlService.current
        if (controls == null) {
            missing.add("the screen (Flash TV controls are off)")
            done()
            return
        }
        val seen = try { controls.front() } catch (_: Exception) { null }
        if (seen == null || seen.pkg == app.packageName) {
            // Flash's own screen in front, or no window: nothing of it to send
            done()
            return
        }
        front = seen
        if (!withPicture) {
            done()
            return
        }
        thread(name = "flash-screen-picture") {
            val (bitmap, why) = try { Snapshot.capture(controls, hideGlow) } catch (_: Exception) { null to "" }
            taken.countDown()
            try {
                val shot = Snapshot.make(bitmap, why)
                jpeg = shot.jpeg
                dark = shot.dark
                if (shot.why.isNotEmpty()) missing.add("a picture (${shot.why})")
            } catch (_: Exception) {
            } finally {
                finished.countDown()
            }
        }
    }

    private fun done() {
        taken.countDown()
        finished.countDown()
    }

    /** Waits up to MS for the picture to be taken, so the glow comes up after it, not in it. */
    fun awaitTaken(ms: Long) {
        taken.await(ms, TimeUnit.MILLISECONDS)
    }

    /** What Flash is sent, waiting up to MS more for the picture. */
    fun json(ms: Long = 1500): JSONObject {
        finished.await(ms, TimeUnit.MILLISECONDS)
        val out = JSONObject()
        front?.let { f ->
            if (f.label.isNotBlank()) out.put("app", f.label)
            if (f.words.isNotBlank()) out.put("text", f.words)
        }
        playing?.let { out.put("playing", it) }
        if (jpeg.isNotEmpty()) out.put("picture", jpeg) else if (dark) out.put("dark", true)
        val gone = synchronized(missing) { missing.take(3) }
        if (gone.isNotEmpty()) out.put("missing", JSONArray(gone))
        return out
    }

    /** In a few words, for the TV page's status: "Netflix, Knives Out, picture". */
    fun summary(): String {
        val parts = ArrayList<String>()
        front?.label?.takeIf { it.isNotBlank() }?.let { parts.add(it) }
        playing?.optString("title")?.takeIf { it.isNotBlank() }?.let { parts.add(it) }
        parts.add(when {
            jpeg.isNotEmpty() -> "picture"
            dark -> "picture came back black"
            else -> "no picture"
        })
        return parts.joinToString(", ")
    }

    companion object {
        /** Starts looking at the screen now: what is in front and playing, and (with PICTURE) the picture; HIDE_GLOW
         *  hides Flash's glow for the moment the picture is taken, when the glow is already up. */
        fun look(context: Context, picture: Boolean = true, hideGlow: Boolean = false): Screen =
            Screen(context, picture, hideGlow).also { it.start() }
    }
}
