package dev.flashproject.tv

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.WindowManager
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import kotlin.concurrent.thread
import kotlin.math.sqrt

/**
 * Listens all the time for "Hey Flash". The microphone's sound goes to Flash on the computer in short pieces; Flash
 * hears the wake word in them. Then the glow comes up, what is said is heard to its end, sent, and Flash's answer is
 * shown and spoken; then it listens again.
 */
class ListenService : Service() {
    private lateinit var link: FlashLink
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var running = false
    @Volatile private var oneShot = false
    @Volatile private var stopAsked = false
    private var glow: GlowView? = null
    private var glowParams: WindowManager.LayoutParams? = null
    private var wake: PowerManager.WakeLock? = null
    private var player: MediaPlayer? = null
    /** What is playing on the TV, paused while Flash listens and answers. */
    private val media by lazy { MediaHold(this) }
    /** The TV's own voice, for an answer Flash on the computer gives no voice for. */
    private val tvVoice by lazy { TvVoice(this) }

    // ---- what debugging from the computer sees and does (only while allowed on the TV)
    private var debug: DebugStream? = null
    @Volatile private var debugOn = false
    @Volatile private var state = "starting"
    @Volatile private var micPeak = 0f
    @Volatile private var micSource = ""
    @Volatile private var wakes = 0
    @Volatile private var lastHeard = ""
    @Volatile private var lastAnswer = ""
    @Volatile private var lastSaw = ""
    @Volatile private var lastError = ""
    @Volatile private var talking = false
    @Volatile private var manualPending = false
    @Volatile private var wantWake = false
    @Volatile private var wantAsk: String? = null
    @Volatile private var sendNow = false
    @Volatile private var wantRestart = false
    private val logLines = ArrayDeque<String>()
    private var logSent = 0L
    private var logCount = 0L
    private val started = System.currentTimeMillis()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        link = FlashLink(this)
        live = this
        startAsForeground()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP_TALK -> {
                stopAsked = true
                if (oneShot) running = false
            }
            ACTION_WAKE -> {
                if (talking || oneShot || manualPending) return START_STICKY
                if (running) wantWake = true
                else if (link.paired) {
                    running = true
                    if (link.talkMode == FlashLink.TALK_MODE_BOTH) {
                        wantWake = true
                        thread(name = "flash-listen") { loop() }
                    } else {
                        oneShot = true
                        thread(name = "flash-remote-talk") { talkOnce(manual = false) }
                    }
                }
            }
            ACTION_ASK -> {
                val text = intent.getStringExtra(EXTRA_TEXT).orEmpty().trim()
                if (text.isEmpty() || talking || oneShot) return START_STICKY
                if (running) wantAsk = text
                else if (link.paired) {
                    running = true
                    oneShot = true
                    thread(name = "flash-ask") { askOnce(text) }
                }
            }
            ACTION_TALK -> {
                if (talking || oneShot || manualPending) return START_STICKY
                if (running) {
                    manualPending = true
                } else if (link.paired) {
                    running = true
                    if (link.talkMode == FlashLink.TALK_MODE_BOTH) {
                        manualPending = true
                        thread(name = "flash-listen") { loop() }
                    } else {
                        oneShot = true
                        thread(name = "flash-talk-once") { talkOnce() }
                    }
                }
            }
            else -> if (!running && link.paired && link.talkMode == FlashLink.TALK_MODE_BOTH) {
                running = true
                thread(name = "flash-listen") { loop() }
            }
        }
        applyDebug()
        sendBroadcast(Intent(ACTION_READY).setPackage(packageName))
        return START_STICKY
    }

    /** Typed on the TV: the same conversation as a spoken one, with no microphone. */
    private fun askOnce(text: String) {
        try {
            converse(null, text)
        } catch (e: Exception) {
            fail("ask: ${e.message ?: e}")
            publishUi(e.message ?: "Flash didn't answer.")
        } finally {
            oneShot = false
            running = false
            stopAsked = false
            publishUi("Ready when you are.", false)
            if (link.talkMode != FlashLink.TALK_MODE_BOTH && !link.debug) stopSelf()
        }
    }

    private fun talkOnce(manual: Boolean = true) {
        var mic: AudioRecord? = null
        publishUi("Listening…")
        try {
            mic = openMic()
            mic.startRecording()
            converse(mic, manual = manual, pressed = true)
        } catch (e: Exception) {
            fail("talk: ${e.message ?: e}")
            publishUi(e.message ?: "Flash couldn't start listening.")
        } finally {
            try { mic?.stop() } catch (_: Exception) {}
            mic?.release()
            oneShot = false
            running = false
            stopAsked = false
            publishUi("Ready when you are.", false)
            stopSelf()
        }
    }

    private fun publishUi(message: String, active: Boolean = true) {
        sendBroadcast(Intent(ACTION_UI).setPackage(packageName)
            .putExtra(EXTRA_UI_MESSAGE, message).putExtra(EXTRA_UI_ACTIVE, active))
    }

    override fun onDestroy() {
        running = false
        debugOn = false
        debug?.stop()
        main.post { removeGlow() }
        tvVoice.shutdown()
        if (live === this) live = null
        super.onDestroy()
    }

    private fun startAsForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("listen", "Listening for Hey Flash", NotificationManager.IMPORTANCE_MIN))
        val handsFree = link.talkMode == FlashLink.TALK_MODE_BOTH
        val n = Notification.Builder(this, "listen")
            .setContentTitle(if (handsFree) "Flash is listening" else "Flash is ready")
            .setContentText(if (handsFree) "Say \"Hey Flash\"" else "Open Flash on your TV to talk")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(1, n)
        }
    }

    // ---------------------------------------------------------------- the microphone

    private fun openMic(): AudioRecord {
        val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        // the far-field array the TV's own assistant uses, where there is one; else the plain microphone
        for (source in intArrayOf(MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC)) {
            try {
                val r = AudioRecord(source, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, RATE * 4))
                if (r.state == AudioRecord.STATE_INITIALIZED) {
                    micSource = if (source == MediaRecorder.AudioSource.VOICE_RECOGNITION) "far-field (voice recognition)" else "plain microphone"
                    note("microphone open: $micSource")
                    return r
                }
                r.release()
            } catch (e: SecurityException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "source $source: $e")
            }
        }
        throw IllegalStateException("No microphone on this TV answered. Plug in a USB or Bluetooth microphone.")
    }

    private fun loudness(buf: ByteArray, n: Int): Float {
        var sum = 0.0
        var i = 0
        while (i + 1 < n) {
            val s = ((buf[i + 1].toInt() shl 8) or (buf[i].toInt() and 0xff)).toShort().toDouble()
            sum += s * s
            i += 2
        }
        val rms = sqrt(sum / maxOf(1, n / 2)) / 32768.0
        return minOf(1f, (rms * 9).toFloat())
    }

    private fun loop() {
        var backoff = 1000L
        while (running && link.talkMode == FlashLink.TALK_MODE_BOTH) {
            var mic: AudioRecord? = null
            try {
                mic = openMic()
                mic.startRecording()
                backoff = 1000L
                listenForWake(mic)
            } catch (e: SecurityException) {
                Log.e(TAG, "no microphone permission", e)
                fail("no microphone permission")
                running = false
            } catch (e: Exception) {
                Log.w(TAG, "listening stopped: $e")
                fail("listening stopped: ${e.message ?: e}")
                Thread.sleep(backoff)
                backoff = minOf(backoff * 2, 30000L)
            } finally {
                try { mic?.stop() } catch (_: Exception) {}
                mic?.release()
            }
        }
        stopSelf()
    }

    /** Pieces of half a second to Flash, which says when the wake word is in them. */
    private fun listenForWake(mic: AudioRecord) {
        val piece = ByteArray(RATE * 2 / 2)
        var stream = UUID.randomUUID().toString().take(12)
        state = "listening for Hey Flash"
        while (running && link.talkMode == FlashLink.TALK_MODE_BOTH) {
            if (wantRestart) { wantRestart = false; note("listening restarted from the computer"); return }
            wantAsk?.let { text ->
                wantAsk = null
                converse(mic, text)
                stream = UUID.randomUUID().toString().take(12)
                state = "listening for Hey Flash"
            }
            if (manualPending) {
                manualPending = false
                converse(mic, manual = true, pressed = true)
                state = "listening for Hey Flash"
                continue
            }
            if (wantWake) {
                wantWake = false
                note("woken from the computer")
                // the remote's voice button, or Wake on the TV page: a press
                converse(mic, pressed = true)
                stream = UUID.randomUUID().toString().take(12)
                state = "listening for Hey Flash"
                continue
            }
            val n = readFully(mic, piece)
            if (n <= 0) continue
            micPeak = maxOf(micPeak, loudness(piece, n))
            val woke = try { link.wake(stream, piece, n) } catch (e: FlashLink.Refused) { throw e } catch (e: Exception) {
                fail("Flash didn't answer: ${e.message ?: e}")
                Thread.sleep(2000); false
            }
            if (woke) {
                wakes++
                note("heard Hey Flash")
                try { link.post("/api/voice/wake", org.json.JSONObject().put("id", stream).put("data", "").put("end", true)) } catch (_: Exception) {}
                converse(mic)
                stream = UUID.randomUUID().toString().take(12)
            }
        }
    }

    private fun readFully(mic: AudioRecord, buf: ByteArray, onChunk: ((ByteArray, Int) -> Unit)? = null): Int {
        var got = 0
        val chunk = ByteArray(RATE * 2 / 20)   // 50 ms
        while (got < buf.size && running) {
            val n = mic.read(chunk, 0, minOf(chunk.size, buf.size - got))
            if (n <= 0) return got
            System.arraycopy(chunk, 0, buf, got, n)
            onChunk?.invoke(chunk, n)
            got += n
        }
        return got
    }

    // ---------------------------------------------------------------- a conversation

    /** A conversation: what is said after the wake word (or GIVEN, typed on the computer), its answer shown and spoken.
     *  PRESSED: started with a press of a button (the remote's voice button, or Talk); with Keep listening on, Flash
     *  then listens again after each answer, until nothing more is said. */
    private fun converse(mic: AudioRecord?, given: String? = null, manual: Boolean = false, pressed: Boolean = false) {
        stopAsked = false
        talking = true
        publishUi("Listening…")
        keepAwake(true)
        // what is on the TV as Flash is spoken to, its picture taken before the glow covers it
        var screen = if (link.seeScreen) { try { Screen.look(this) } catch (_: Exception) { null } } else null
        // what is playing pauses while Flash listens and answers, and plays on after
        runCatching { media.take() }
        screen?.awaitTaken(450)
        main.post { if (!manual) showGlow(); setModeNow(GlowView.Mode.LISTENING) }
        try {
            var rounds = 0
            var followUp = false
            // Keep listening: each talk the button starts is a new chat, and its follow-ups stay in it
            var newChat = pressed && given == null && mic != null && link.keepListening
            while (true) {
                // a ping when Flash starts listening, from the remote's button or the wake word (not for typed questions)
                if (given == null) Chime.listening()
                state = if (followUp) "listening for more" else "hearing what is said"
                publishUi("Listening… speak now")
                sendNow = false
                val said = given ?: hearUntilQuiet(mic ?: return, manual && !followUp, followUp)
                if (stopAsked) return
                if (said.isBlank()) {
                    note(if (followUp) "nothing more said" else "heard nothing after the wake word")
                    setWords("")
                    if (!followUp) Thread.sleep(400)
                    return
                }
                lastHeard = said
                note("heard: $said")
                setWords(said)
                setMode(GlowView.Mode.THINKING)
                state = "thinking"
                publishUi("Thinking…")
                val shown = screen?.json()
                lastSaw = screen?.summary() ?: ""
                if (screen != null) note("saw: $lastSaw")
                val chat = link.send(said, shown, fresh = newChat)
                newChat = false
                val until = System.currentTimeMillis() + 120000
                Thread.sleep(500)
                // every answer is spoken as soon as it is there: a line before Flash does something ("Turning off the
                // TV") is heard then, not only shown, and what came of it after
                var spoken = 0
                var all = emptyList<String>()
                while (System.currentTimeMillis() < until && !stopAsked) {
                    val (busy, partial, answers) = link.view(chat)
                    all = answers
                    while (spoken < answers.size && !stopAsked) {
                        val line = answers[spoken++]
                        note("answer: ${Shown.text(line)}")
                        setWords(line)
                        setMode(GlowView.Mode.SPEAKING)
                        state = "speaking"
                        publishUi("Flash is speaking…")
                        speak(line)
                        if (busy) { setMode(GlowView.Mode.THINKING); state = "thinking"; publishUi("Thinking…") }
                    }
                    if (!busy) break
                    if (partial.isNotBlank()) setWords(partial)
                    Thread.sleep(500)
                }
                if (stopAsked) return
                if (spoken == 0) { note("no answer within two minutes"); return }
                lastAnswer = all.joinToString(" ")
                // Keep listening: what is said next is heard without another press, in the same chat
                if (given != null || mic == null || !pressed || !link.keepListening || ++rounds > MAX_FOLLOW_UPS) return
                // with a show playing (one Flash started; what played before is paused), its sound would be heard as
                // more said
                Thread.sleep(300)
                if (getSystemService(android.media.AudioManager::class.java).isMusicActive) {
                    note("something is playing, so not listening for more")
                    return
                }
                // what the microphone heard while Flash spoke is dropped, so its own voice isn't heard as more said
                try { mic.stop(); mic.startRecording() } catch (_: Exception) { return }
                followUp = true
                setWords("")
                // listening again, the glow takes Back again, so it stops Flash and doesn't reach an app Flash opened;
                // a talk started on Flash's own screen gets the glow once another app is in front
                main.post {
                    if (glow != null) takeBackNow() else if (!MainActivity.visible) showGlow()
                    setModeNow(GlowView.Mode.LISTENING)
                }
                // the glow is over the screen now, so it is hidden for the moment the picture is taken
                screen = if (link.seeScreen) { try { Screen.look(this, hideGlow = true) } catch (_: Exception) { null } }
                    else null
            }
        } catch (e: Exception) {
            Log.w(TAG, "conversation: $e")
            fail("conversation: ${e.message ?: e}")
            setWords(e.message ?: "Flash didn't answer.")
            Thread.sleep(2500)
        } finally {
            talking = false
            runCatching { media.release() }
            keepAwake(false)
            main.post { hideGlow() }
            publishUi("Ready when you are.", false)
        }
    }

    /** What is said after the wake word, to a second of quiet once speaking started (or 12 s at most). FOLLOW_UP:
     *  listening again after an answer, where nothing said in time means the conversation is over. */
    private fun hearUntilQuiet(mic: AudioRecord, manual: Boolean, followUp: Boolean = false): String {
        val all = ByteArrayOutputStream()
        val piece = ByteArray(RATE * 2 / if (manual) 20 else 4)
        val stream = UUID.randomUUID().toString().take(12)
        var spoke = false
        var quiet = 0
        val started = System.currentTimeMillis()
        while (running && !stopAsked && !sendNow && (!manual || held)) {
            var peak = 0f
            val n = readFully(mic, piece) { c, k ->
                val l = loudness(c, k); peak = maxOf(peak, l); micPeak = maxOf(micPeak, l); main.post { glow?.feed(l) }
            }
            if (n <= 0) break
            all.write(piece, 0, n)
            if (peak > .08f) { spoke = true; quiet = 0 } else quiet++
            if (manual) {
                if (all.size() >= RATE * 2 * 120) break
                continue
            }
            try {
                val words = link.live(stream, piece, n)
                if (words.isNotBlank()) setWords(words)
            } catch (_: Exception) {}
            val long = System.currentTimeMillis() - started
            if (spoke && quiet >= 4) break
            if (!spoke && long > 6000) break
            if (long > 12000) break
        }
        if (!manual) try { link.live(stream, ByteArray(0), 0, end = true) } catch (_: Exception) {}
        val pcm = all.toByteArray()
        // listening for more and nothing was said: over, with nothing to send
        if (followUp && !spoke) return ""
        return if (pcm.isEmpty() || stopAsked) "" else link.hear(pcm, pcm.size)
    }

    /** TEXT said aloud: in Flash's own voice, made on the computer; when that gives none or it won't play, in the
     *  TV's own voice. Returns once it has been said, or Back stopped it. */
    private fun speak(text: String) {
        val wav = try { link.say(text) } catch (e: Exception) { fail("no voice from Flash: ${e.message ?: e}"); null }
        val seconds = wav?.let { wavSeconds(it) } ?: 0.0
        if (wav != null && seconds < MIN_VOICE_SECONDS) fail("Flash's voice came back with no sound")
        if (wav != null && seconds >= MIN_VOICE_SECONDS && play(wav, seconds)) return
        if (stopAsked) return
        if (tvVoice.say(Shown.spoken(text)) { stopAsked }) {
            note("said in the TV's own voice")
            return
        }
        fail("the TV has no voice to speak with either")
        // nothing to say it with: the words stay up long enough to read
        Thread.sleep((1500 + text.length * 55L).coerceAtMost(15000))
    }

    /** Plays WAV (SECONDS long), as speech; whether it played. */
    private fun play(wav: ByteArray, seconds: Double): Boolean {
        val f = File(cacheDir, "say.wav")
        f.writeBytes(wav)
        val done = java.util.concurrent.CountDownLatch(1)
        val played = java.util.concurrent.atomic.AtomicBoolean(false)
        main.post {
            try {
                player?.release()
                player = MediaPlayer().apply {
                    // said as the assistant speaks, the sound Flash holds while it answers
                    setAudioAttributes(android.media.AudioAttributes.Builder()
                        .setUsage(android.media.AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    setDataSource(f.path)
                    setOnCompletionListener { done.countDown() }
                    setOnErrorListener { _, what, extra ->
                        fail("Flash's voice wouldn't play (error $what, $extra)")
                        played.set(false)
                        done.countDown()
                        true
                    }
                    prepare()
                    start()
                    played.set(true)
                }
            } catch (e: Exception) {
                fail("Flash's voice wouldn't play: ${e.message ?: e}")
                done.countDown()
            }
        }
        // never left waiting on a player that went quiet
        val until = System.currentTimeMillis() + (seconds * 1000).toLong() + 4000
        while (done.count > 0 && !stopAsked && System.currentTimeMillis() < until) Thread.sleep(100)
        main.post { player?.stop(); player?.release(); player = null }
        return played.get()
    }

    /** How long the speech in WAV lasts, from its header; 0 when it holds none. */
    private fun wavSeconds(wav: ByteArray): Double {
        if (wav.size < 44) return 0.0
        fun le(at: Int, n: Int) = (0 until n).fold(0L) { sum, i -> sum or ((wav[at + i].toLong() and 0xff) shl (8 * i)) }
        val bytesPerSecond = le(28, 4)
        if (bytesPerSecond <= 0) return 0.0
        return (wav.size - 44).coerceAtLeast(0) / bytesPerSecond.toDouble()
    }

    // ---------------------------------------------------------------- the glow over the screen

    private fun setWords(s: String) = Shown.text(s).let { shown -> main.post { glow?.words = shown } }
    private fun setMode(m: GlowView.Mode) = main.post { setModeNow(m) }
    private fun setModeNow(m: GlowView.Mode) { glow?.mode = m; glow?.invalidate() }

    private fun showGlow() {
        if (glow != null) return
        if (Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(this)) return
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val v = GlowView(this, { stopAsked = true }, { sendNow = true; note("sent with OK") })
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            // it takes the remote's Back key while it is up, and lets everything else through
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT)
        lp.gravity = Gravity.BOTTOM
        wm.addView(v, lp)
        glowParams = lp
        v.requestFocus()
        v.mode = GlowView.Mode.LISTENING
        v.show()
        glow = v
    }

    private fun hideGlow() {
        val v = glow ?: return
        v.hide { removeGlow() }
    }

    private fun removeGlow() {
        val v = glow ?: return
        glow = null
        glowParams = null
        try { (getSystemService(Context.WINDOW_SERVICE) as WindowManager).removeView(v) } catch (_: Exception) {}
    }

    // ---------------------------------------------------------------- debugging from the computer

    private fun note(line: String) {
        Log.i(TAG, line)
        val t = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date())
        synchronized(logLines) {
            logLines.addLast("$t  $line")
            logCount++
            while (logLines.size > 80) logLines.removeFirst()
        }
    }

    private fun fail(why: String) {
        lastError = why
        note("! $why")
    }

    /** Starts or stops it as the switch on the TV says. */
    private fun applyDebug() {
        val want = link.debug && link.paired
        if (want == debugOn) return
        debugOn = want
        if (want) {
            note("debugging from the computer allowed")
            val d = DebugStream(link) { signal, data -> onDebug(signal, data) }
            debug = d
            d.start()
            thread(name = "flash-debug-status") {
                while (debugOn) {
                    try { link.signal("status", status(d)) } catch (_: Exception) {}
                    Thread.sleep(1000)
                }
            }
        } else {
            debug?.stop()
            debug = null
            note("debugging from the computer turned off")
        }
    }

    private fun status(d: DebugStream): org.json.JSONObject {
        val newLines = org.json.JSONArray()
        synchronized(logLines) {
            val fresh = (logCount - logSent).toInt().coerceAtMost(logLines.size)
            logLines.toList().takeLast(fresh).forEach { newLines.put(it) }
            logSent = logCount
        }
        val peak = micPeak
        micPeak = 0f
        return org.json.JSONObject()
            .put("tag", d.tag)
            .put("name", Build.MODEL ?: "TV")
            .put("android", Build.VERSION.RELEASE)
            .put("state", state)
            .put("mic", peak.toDouble())
            .put("source", micSource)
            .put("overlay", Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(this))
            .put("glow", glow != null)
            .put("words", glow?.words ?: "")
            .put("talking", talking)
            .put("wakes", wakes)
            .put("heard", lastHeard)
            .put("answer", Shown.text(lastAnswer))
            .put("saw", lastSaw)
            .put("error", lastError)
            .put("up", (System.currentTimeMillis() - started) / 1000)
            .put("log", newLines)
    }

    /** What the TV extension's page asks for. */
    private fun onDebug(signal: String, data: org.json.JSONObject) {
        note("from the computer: $signal")
        when (signal) {
            "glow" -> {
                val mode = data.optString("mode", "listening")
                val words = data.optString("words", "")
                val seconds = data.optDouble("seconds", 8.0).coerceIn(1.0, 120.0)
                if (talking) return
                main.post {
                    if (mode == "hide") { hideGlow(); return@post }
                    showGlow()
                    glow?.words = words
                    setModeNow(when (mode) { "thinking" -> GlowView.Mode.THINKING; "speaking" -> GlowView.Mode.SPEAKING
                        else -> GlowView.Mode.LISTENING })
                    val shown = glow
                    main.postDelayed({ if (!talking && glow === shown) hideGlow() }, (seconds * 1000).toLong())
                }
            }
            "level" -> main.post { glow?.feed(data.optDouble("value", 0.0).toFloat()) }
            "wake" -> wantWake = true
            "ask" -> data.optString("text").takeIf { it.isNotBlank() }?.let { wantAsk = it }
            "say" -> {
                val text = data.optString("text")
                if (text.isBlank() || talking) return
                thread(name = "flash-debug-say") {
                    talking = true
                    stopAsked = false
                    main.post { showGlow(); glow?.words = text; setModeNow(GlowView.Mode.SPEAKING) }
                    state = "speaking (from the computer)"
                    try { speak(text) } finally {
                        talking = false
                        state = "listening for Hey Flash"
                        main.post { hideGlow() }
                    }
                }
            }
            "stop" -> stopAsked = true
            "restart" -> wantRestart = true
        }
    }

    private fun keepAwake(on: Boolean) {
        if (on) {
            val pm = getSystemService(PowerManager::class.java)
            wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "flash:talk").apply { acquire(180000) }
        } else {
            wake?.let { if (it.isHeld) it.release() }
            wake = null
        }
    }

    /** Flash is using the TV: the glow stays up but stops taking the remote's keys, so they reach the app under
     *  it, until Flash listens again (takeBackNow) or the glow goes. Whether it changed. */
    private fun letThroughNow(): Boolean {
        val v = glow ?: return false
        val lp = glowParams ?: return false
        if (lp.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE != 0) return false
        lp.flags = lp.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        return try {
            (getSystemService(Context.WINDOW_SERVICE) as WindowManager).updateViewLayout(v, lp)
            note("letting the remote's presses through to the TV")
            true
        } catch (_: Exception) { false }
    }

    /** Flash is listening again: the glow takes the remote's Back (and OK) again, from whatever app is under it. */
    private fun takeBackNow() {
        val v = glow ?: return
        val lp = glowParams ?: return
        if (lp.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE == 0) return
        lp.flags = lp.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
        try {
            (getSystemService(Context.WINDOW_SERVICE) as WindowManager).updateViewLayout(v, lp)
            v.requestFocus()
            note("the glow takes Back again")
        } catch (_: Exception) {}
    }

    companion object {
        const val RATE = 16000
        @Volatile private var live: ListenService? = null
        /** Keep listening: how many times at most Flash listens again after answering, in one conversation. */
        const val MAX_FOLLOW_UPS = 10
        /** Less sound than this from Flash's voice is none: the TV's own voice says it instead. */
        private const val MIN_VOICE_SECONDS = 0.15

        /** What was playing when Flash was spoken to, while Flash holds it paused; null when it holds nothing. */
        fun mediaHeld(): MediaHold? = live?.media?.takeIf { it.held }

        /** Lets the presses Flash makes reach the app under the glow (the glow takes them while it is up); waits a
         *  moment for it. */
        fun letThrough() {
            val s = live ?: return
            if (s.glow == null) return
            val done = java.util.concurrent.CountDownLatch(1)
            var changed = false
            s.main.post { changed = s.letThroughNow(); done.countDown() }
            done.await(600, java.util.concurrent.TimeUnit.MILLISECONDS)
            // the app under it takes the remote's keys a moment after the glow lets go of them
            if (changed) Thread.sleep(150)
        }
        /** Hides the glow while a picture of the screen is taken, so the picture is of what is under it: the glow
         *  stays, drawn as nothing, for a moment. Waits for the screen to be drawn without it; what it gives back
         *  shows the glow again. Nothing to do with no glow up. Off the main thread. */
        fun hideGlowForPicture(): () -> Unit {
            val s = live ?: return {}
            val v = s.glow ?: return {}
            val done = java.util.concurrent.CountDownLatch(1)
            s.main.post {
                v.visibility = android.view.View.INVISIBLE
                done.countDown()
            }
            done.await(600, java.util.concurrent.TimeUnit.MILLISECONDS)
            // a frame or two for the screen to be drawn without it
            Thread.sleep(GLOW_GONE_MS)
            return { s.main.post { if (s.glow === v) v.visibility = android.view.View.VISIBLE } }
        }
        private const val GLOW_GONE_MS = 120L
        const val TAG = "FlashTV"
        @Volatile private var held = false
        fun release() { held = false }
        const val ACTION_WAKE = "dev.flashproject.tv.WAKE"
        fun wake(context: Context) {
            val intent = Intent(context, ListenService::class.java).setAction(ACTION_WAKE)
            context.startForegroundService(intent)
        }
        const val ACTION_ASK = "dev.flashproject.tv.ASK"
        const val EXTRA_TEXT = "text"
        /** Something typed, sent to Flash as if it had been said. */
        fun ask(context: Context, text: String) {
            val i = Intent(context, ListenService::class.java).setAction(ACTION_ASK).putExtra(EXTRA_TEXT, text)
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(i) else context.startService(i)
        }
        const val ACTION_TALK = "dev.flashproject.tv.TALK"
        const val ACTION_STOP_TALK = "dev.flashproject.tv.STOP_TALK"
        const val ACTION_READY = "dev.flashproject.tv.READY"
        const val ACTION_UI = "dev.flashproject.tv.UI"
        const val EXTRA_UI_MESSAGE = "message"
        const val EXTRA_UI_ACTIVE = "active"

        fun start(context: Context) {
            val i = Intent(context, ListenService::class.java)
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(i) else context.startService(i)
        }

        fun talk(context: Context) {
            held = true
            val i = Intent(context, ListenService::class.java).setAction(ACTION_TALK)
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(i) else context.startService(i)
        }

        fun stopTalk(context: Context) {
            context.startService(Intent(context, ListenService::class.java).setAction(ACTION_STOP_TALK))
        }
    }
}
