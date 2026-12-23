package dev.flashproject.tv

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.graphics.Bitmap
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import org.json.JSONObject
import java.util.concurrent.Executors

/**
 * Optional TV controls. Android asks the user to enable this service explicitly. What Flash may do with it is TV
 * control in Settings: Off, Basic (the remote's simple presses) or Advanced (also use the TV: move around, open
 * apps, select things; see Navigate). It also lets Flash see the screen as it is spoken to (a picture of it, the app
 * in front, its words), when See the screen is on, and at Advanced, a picture of it after each step.
 */
class TVControlService : AccessibilityService() {
    private lateinit var link: FlashLink
    private val worker = Executors.newSingleThreadExecutor()
    private val steps = Executors.newSingleThreadExecutor()   // Flash's presses, one at a time, in order
    private val navigate by lazy { Navigate(this) }

    /** The app in front: its package, its name, and the words on its screen. */
    class Front(val pkg: String, val label: String, val words: String)
    private var stream: DebugStream? = null
    private val main = Handler(Looper.getMainLooper())
    private val pulse = object : Runnable {
        override fun run() {
            val enabled = link.tvControl && link.paired
            if (enabled && stream == null) {
                stream = DebugStream(link) { signal, data ->
                    if (signal == "control" && link.tvControl) steps.execute { carry(data) }
                    // Flash's tool asking which TVs it can work, so it needn't wait for the next status
                    if (signal == "control-ping" && link.tvControl) kotlin.concurrent.thread(name = "tv-control-ping") {
                        sendStatus()
                    }
                }.also { it.start() }
            }
            if (!enabled) { stream?.stop(); stream = null }
            if (enabled && stream != null) kotlin.concurrent.thread(name = "tv-control-status") { sendStatus() }
            main.postDelayed(this, 3000)
        }
    }

    /** That this TV can be worked, and how far (its TV control level), to Flash's tool and the TV page. */
    private fun sendStatus() {
        val active = stream ?: return
        runCatching {
            link.signal("control-status", JSONObject().put("tag", active.tag).put("enabled", true)
                .put("name", Build.MODEL).put("level", link.controlLevel))
        }
    }

    override fun onServiceConnected() {
        link = FlashLink(this)
        current = this
        main.post(pulse)
    }

    override fun onUnbind(intent: Intent?): Boolean {
        if (current === this) current = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (current === this) current = null
        main.removeCallbacksAndMessages(null)
        stream?.stop()
        worker.shutdown()
        steps.shutdownNow()
        super.onDestroy()
    }

    /** The app on the screen, to read and work: the window in front, or with Flash's glow over it (Flash's own
     *  window, taking the remote's keys while it is up), the app's window under it. */
    fun appRoot(): AccessibilityNodeInfo? {
        val active = rootInActiveWindow
        if (active != null && active.packageName?.toString() != packageName) return active
        val under = try {
            windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
                .sortedByDescending { it.layer }
                .mapNotNull { it.root }
                .firstOrNull { it.packageName?.toString() != packageName }
        } catch (_: Exception) { null }
        return under ?: active
    }

    /** What is in front now, with the words on its screen; null when Android shows no window. */
    fun front(): Front? {
        val root = appRoot() ?: return null
        val pkg = root.packageName?.toString().orEmpty()
        val words = StringBuilder()
        collect(root, words, 0)
        return Front(pkg, NowPlaying.label(this, pkg), words.toString().trim())
    }

    private fun collect(node: AccessibilityNodeInfo, out: StringBuilder, depth: Int) {
        if (out.length >= MAX_WORDS || depth > 40 || !node.isVisibleToUser) return
        val said = node.text?.toString()?.trim().orEmpty().ifEmpty { node.contentDescription?.toString()?.trim().orEmpty() }
        if (said.isNotEmpty() && !node.isPassword && !node.isEditable) {
            out.append(said.take(MAX_WORDS - out.length)).append('\n')
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            collect(child, out, depth + 1)
        }
    }

    /** A picture of the screen as it is now (Android 11 and up). DONE gets it, or null and why not: SECURE for an
     *  app that keeps its screen from being captured. */
    fun picture(done: (Bitmap?, String) -> Unit) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            done(null, "this TV's Android is too old to take one")
            return
        }
        try {
            takeScreenshot(Display.DEFAULT_DISPLAY, worker, object : AccessibilityService.TakeScreenshotCallback {
                override fun onSuccess(shot: AccessibilityService.ScreenshotResult) {
                    val buffer = shot.hardwareBuffer
                    val bitmap = try {
                        val hardware = Bitmap.wrapHardwareBuffer(buffer, shot.colorSpace)
                        val copy = hardware?.copy(Bitmap.Config.ARGB_8888, false)
                        hardware?.recycle()
                        copy
                    } catch (_: Exception) {
                        null
                    } finally {
                        buffer.close()
                    }
                    done(bitmap, if (bitmap == null) "it couldn't be read" else "")
                }

                override fun onFailure(code: Int) {
                    done(null, when (code) {
                        // a window that keeps itself from being captured (a protected video)
                        ERROR_TAKE_SCREENSHOT_SECURE_WINDOW -> SECURE
                        // one was taken a moment ago: Android takes one at most every third of a second or so
                        ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT -> TOO_SOON
                        else -> "Android said no"
                    })
                }
            })
        } catch (_: Exception) {
            done(null, "Android said no")
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode !in listOf(KeyEvent.KEYCODE_VOICE_ASSIST, KeyEvent.KEYCODE_ASSIST, KeyEvent.KEYCODE_SEARCH)) return false
        // Some remotes deliver these keys to the explicitly enabled TV controls service.
        // Never intercept them when another app holds Android's default assistant role.
        if (!::link.isInitialized || !link.paired ||
            AssistantSwitch.selection(this) != AssistantSwitch.Selection.FLASH) return false
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            ListenService.wake(this)
        }
        return true
    }

    /** One press or step Flash asked for, as far as TV control allows. When Flash asked with an id it is told what
     *  came of it ("control-done"), at Advanced with the screen after it, so it can find its way: a picture of it,
     *  which the model goes by, and its words (the app in front, what is selected, what can be selected), which the
     *  model gets only when it can't see the picture. */
    private fun carry(data: JSONObject) {
        val action = data.optString("action")
        val id = data.optString("id")
        val done = try {
            when {
                !link.tvControl -> Navigate.Done(false, OFF)
                action in BASIC -> Navigate.Done(control(action), "")
                !link.advanced -> Navigate.Done(false, ONLY_BASIC)
                else -> navigate.run(action, data)
            }
        } catch (e: Exception) {
            Navigate.Done(false, "It went wrong on the TV: ${e.message ?: e}")
        }
        if (id.isEmpty()) return
        val reply = JSONObject().put("id", id).put("ok", done.ok).put("said", done.said)
            .put("level", link.controlLevel)
        var picture = ""
        if (link.advanced && action !in QUIET) {
            ListenService.letThrough()
            Thread.sleep(if (done.ok) settle(action) else 150)
            val screen = try { navigate.look() } catch (_: Exception) { JSONObject() }
            picture = picture(screen)
            reply.put("screen", screen)
            fit(reply)
        }
        runCatching { link.signal("control-done", reply, picture) }
            .onFailure { if (picture.isNotEmpty()) runCatching { link.signal("control-done", reply) } }
    }

    /** A picture of the screen after a step, for Flash to go by: a base64 JPEG, or "" with why not put in SCREEN
     *  ("dark": it came back black, as a protected video does; "no_picture": why there is none). Flash's own screen
     *  is never sent, and its glow is kept out of it. */
    private fun picture(screen: JSONObject): String {
        val pkg = try { appRoot()?.packageName?.toString().orEmpty() } catch (_: Exception) { "" }
        if (pkg.isEmpty() || pkg == packageName) return ""
        val shot = try { Snapshot.take(this, hideGlow = true) } catch (_: Exception) { return "" }
        if (shot.dark) screen.put("dark", true)
        else if (shot.jpeg.isEmpty() && shot.why.isNotEmpty()) screen.put("no_picture", shot.why)
        return shot.jpeg
    }

    /** REPLY made to fit in a signal (Flash takes a few thousand characters): the screen's other words go first,
     *  then what can be selected, from the end. */
    private fun fit(reply: JSONObject) {
        val screen = reply.optJSONObject("screen") ?: return
        if (said(reply) <= MAX_SIGNAL) return
        screen.remove("text")
        val items = screen.optJSONArray("items") ?: return
        while (said(reply) > MAX_SIGNAL && items.length() > 0) items.remove(items.length() - 1)
    }

    /** About how long Flash counts REPLY: it writes each letter outside plain ASCII as six. */
    private fun said(reply: JSONObject): Int = reply.toString().fold(0) { n, c -> n + if (c.code < 128) 1 else 6 }

    /** How long the screen takes to show what ACTION did, before it is read. */
    private fun settle(action: String): Long = when (action) {
        "open", "search" -> 900
        "select", "home" -> 1000
        "back" -> 700
        "type" -> 500
        "look" -> 0
        else -> 350
    }

    /** One of the remote's simple presses (Basic); whether Android took it. */
    private fun control(action: String): Boolean {
        if (!link.tvControl) return false
        val audio = getSystemService(AudioManager::class.java)
        fun media(code: Int) {
            audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
            audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        }
        return when (action) {
            "home" -> performGlobalAction(GLOBAL_ACTION_HOME)
            "back" -> {
                // the glow takes Back while it is up (it stops Flash), so the press is let through to the app
                ListenService.letThrough()
                performGlobalAction(GLOBAL_ACTION_BACK)
            }
            "notifications" -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
            "sleep" -> {
                // asleep, nothing plays on once Flash is done
                ListenService.mediaHeld()?.keepPaused()
                performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
            }
            "volume-up" -> { audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI); true }
            "volume-down" -> { audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI); true }
            "mute" -> { audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, AudioManager.FLAG_SHOW_UI); true }
            "play-pause" -> {
                // while Flash is talking what was playing is paused: play or pause is what it does once Flash is done
                val held = ListenService.mediaHeld()
                if (held != null) held.toggle() else media(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
                true
            }
            else -> false
        }
    }

    companion object {
        const val SECURE = "secure"
        const val TOO_SOON = "too soon after the last one"
        const val MAX_WORDS = 800
        /** How long a signal's data may be, kept under Flash's limit (4000) with room for how it counts. */
        private const val MAX_SIGNAL = 3400

        /** The remote's simple presses: all TV control Basic allows. */
        val BASIC = setOf("home", "back", "notifications", "sleep", "volume-up", "volume-down", "mute", "play-pause")
        /** Presses that change nothing on the screen worth reading again. */
        private val QUIET = setOf("volume-up", "volume-down", "mute", "sleep", "play-pause", "notifications")
        private const val OFF = "TV control is Off on this TV, so Flash can't press anything on it. To allow it, on " +
            "the TV open Flash, Settings, TV, and set TV control to Basic or Advanced."
        private const val ONLY_BASIC = "TV control on this TV is Basic: volume, play/pause, Home, Back, " +
            "notifications and sleep. Moving around, opening apps and selecting things need Advanced: on the TV, " +
            "open Flash, Settings, TV, and set TV control to Advanced."

        /** The running service, while Android has it on. */
        @Volatile var current: TVControlService? = null
    }
}
