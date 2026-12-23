package dev.flashproject.tv

import android.content.Context
import android.util.Base64
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Flash on the computer, and this TV's key to it: the same web API the watch and the page use. */
class FlashLink(context: Context) {
    private val prefs = context.getSharedPreferences("flash", Context.MODE_PRIVATE)

    var base: String
        get() = prefs.getString("base", "") ?: ""
        set(v) = prefs.edit().putString("base", v.trim().trimEnd('/')).apply()
    var key: String
        get() = prefs.getString("key", "") ?: ""
        set(v) = prefs.edit().putString("key", v).apply()
    var chat: String
        get() = prefs.getString("chat", "") ?: ""
        set(v) = prefs.edit().putString("chat", v).apply()

    /** BUTTON keeps the mic off until Talk is pressed; BOTH also listens for Hey Flash in the background. */
    var talkMode: String
        get() = prefs.getString("talkMode", TALK_MODE_BUTTON) ?: TALK_MODE_BUTTON
        set(v) = prefs.edit().putString("talkMode", v).apply()

    /** After Flash answers what was asked with a press of the button (the remote's voice button, or Talk): false
     *  stops listening, so a press asks one thing; true listens again, so the talk goes on until nothing more is
     *  said. Each such talk is a new chat, and what is said in it after the first ask stays in that chat. */
    var keepListening: Boolean
        get() = prefs.getBoolean("keepListening", false)
        set(value) = prefs.edit().putBoolean("keepListening", value).apply()

    val paired: Boolean get() = base.isNotEmpty() && key.isNotEmpty()

    /** Whether Flash on the computer may drive the glow and see how this TV is doing (off until allowed here). */
    var debug: Boolean
        get() = prefs.getBoolean("debug", false)
        set(v) = prefs.edit().putBoolean("debug", v).apply()

    /** How much Flash may do on this TV: OFF (nothing), BASIC (the remote's simple presses: volume, play/pause,
     *  Home, Back, sleep) or ADVANCED (also use the TV: move around, open apps, select things, type). A TV from
     *  before there were levels had TV control on or off: on is BASIC. ADVANCED needs See the screen, since Flash
     *  finds its way by seeing the screen after each step: with it off, the level is BASIC. */
    var controlLevel: String
        get() {
            val set = prefs.getString("tvControlLevel", null)?.takeIf { it in LEVELS }
                ?: if (prefs.getBoolean("tvControl", false)) LEVEL_BASIC else LEVEL_OFF
            return if (set == LEVEL_ADVANCED && !seeScreen) LEVEL_BASIC else set
        }
        set(value) {
            var level = value.takeIf { it in LEVELS } ?: LEVEL_OFF
            if (level == LEVEL_ADVANCED && !seeScreen) level = LEVEL_BASIC
            prefs.edit().putString("tvControlLevel", level).remove("tvControl").apply()
        }
    val tvControl: Boolean get() = controlLevel != LEVEL_OFF
    val advanced: Boolean get() = controlLevel == LEVEL_ADVANCED
    /** Whether what is on the screen as Flash is spoken to (a small picture of it, the app, what is playing) goes to
     *  Flash with what was said, so "what is this?" means this; and at Advanced, a picture after each step. Turned
     *  off, TV control at Advanced comes down to Basic, since Advanced needs it. */
    var seeScreen: Boolean
        get() = prefs.getBoolean("seeScreen", true)
        set(value) {
            val edit = prefs.edit().putBoolean("seeScreen", value)
            if (!value && prefs.getString("tvControlLevel", null) == LEVEL_ADVANCED) {
                edit.putString("tvControlLevel", LEVEL_BASIC)
            }
            edit.apply()
        }

    class Refused(why: String) : IOException(why)

    /** Signs this TV in with the six digits shown on the computer. */
    fun pair(address: String, code: String, name: String) {
        var a = address.trim().trimEnd('/')
        if (!a.startsWith("http://") && !a.startsWith("https://")) a = "http://$a"
        if (!Regex(":\\d+$").containsMatchIn(a.substringAfter("://"))) a = "$a:$DEFAULT_PORT"
        base = a
        val said = post("/api/pair", JSONObject().put("code", code.trim()).put("name", name), signed = false)
        key = said.optString("key")
        if (key.isEmpty()) throw Refused("Flash did not give a key.")
    }

    fun post(path: String, body: JSONObject, signed: Boolean = true, timeout: Int = 20000): JSONObject {
        val c = URL(base + path).openConnection() as HttpURLConnection
        c.connectTimeout = 5000
        c.readTimeout = timeout
        c.requestMethod = "POST"
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json")
        c.setRequestProperty("User-Agent", AGENT)
        if (signed) c.setRequestProperty("X-Flash-Device", key)
        try {
            c.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = c.responseCode
            val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.readText() ?: "{}"
            val json = try { JSONObject(text) } catch (e: Exception) { JSONObject() }
            if (code == 401 || code == 403) throw Refused("This TV was signed out of Flash. Pair it again.")
            if (code !in 200..299) throw Refused(json.optString("error", "Flash said $code."))
            return json
        } finally {
            c.disconnect()
        }
    }

    fun command(name: String, arg: String = "", chat: String = ""): JSONObject =
        post("/api/command", JSONObject().put("name", name).put("arg", arg).put("chat", chat))

    /** A word to the TV extension's page on the computer: how this TV is doing, its log. PICTURE: a base64 JPEG of
     *  the screen to go with it, which Flash keeps as a file and names in the signal (too big to be said itself). */
    fun signal(signal: String, data: JSONObject, picture: String = "") {
        val body = JSONObject().put("name", "extension-signal").put("arg", DebugStream.EXTENSION)
            .put("signal", signal).put("data", data)
        if (picture.isNotEmpty()) body.put("picture", picture)
        post("/api/command", body, timeout = if (picture.isEmpty()) 5000 else 12000)
    }

    private fun b64(pcm: ByteArray, n: Int = pcm.size) = Base64.encodeToString(pcm, 0, n, Base64.NO_WRAP)

    /** Whether "Hey Flash" was just said, with this audio added to STREAM's. */
    fun wake(stream: String, pcm: ByteArray, n: Int): Boolean =
        post("/api/voice/wake", JSONObject().put("id", stream).put("data", b64(pcm, n)), timeout = 8000)
            .optBoolean("woke")

    /** The words so far, while the user is still talking. */
    fun live(stream: String, pcm: ByteArray, n: Int, end: Boolean = false): String =
        post("/api/voice/live", JSONObject().put("id", stream).put("data", b64(pcm, n)).put("end", end), timeout = 8000)
            .optString("text")

    /** What was said, from the whole recording. */
    fun hear(pcm: ByteArray, n: Int): String =
        post("/api/voice/hear", JSONObject().put("data", b64(pcm, n)).put("first", true), timeout = 30000)
            .optString("text")

    /** Sends TEXT as spoken in the TV's own chat, with what was on the TV's SCREEN then (Screen); Flash keeps its
     *  answer short and plain for the ear. FRESH: in a new chat, which is the TV's chat from then on. */
    fun send(text: String, screen: JSONObject? = null, fresh: Boolean = false): String {
        fun body() = JSONObject().put("chat", chat).put("text", text).put("voice", true)
            .also { if (screen != null && screen.length() > 0) it.put("screen", screen) }
        if (fresh || chat.isEmpty()) chat = command("new").optString("chat")
        try {
            post("/api/send", body())
        } catch (e: Refused) {
            // the chat was deleted on the computer: a new one
            chat = command("new").optString("chat")
            post("/api/send", body())
        }
        return chat
    }

    /** The chat as a small screen sees it: (busy, partial words, every answer since the last thing said to it, in
     *  order). A turn can answer more than once: a line before it does something ("Turning off the TV"), then
     *  what came of it. */
    fun view(chat: String): Triple<Boolean, String, List<String>> {
        val c = command("chat-view", chat = chat).optJSONObject("chat") ?: JSONObject()
        val log = c.optJSONArray("log")
        val answers = ArrayList<String>()
        if (log != null) {
            for (i in log.length() - 1 downTo 0) {
                val e = log.optJSONObject(i) ?: continue
                val type = e.optString("type")
                if (type == "user") break
                if (type == "assistant") {
                    val text = e.optString("text")
                    if (text.isNotBlank()) answers.add(0, text)
                }
            }
        }
        return Triple(c.optBoolean("busy") || c.optBoolean("queued"), c.optString("partial"), answers)
    }

    /** The chat as bubbles show it: what was said and answered, in order, and whether an answer is still coming
     *  (with its words so far). */
    class History(val said: List<Pair<Boolean, String>>, val busy: Boolean, val partial: String)

    /** CHAT for the chat page: each thing said (true: by the user) and answered, the last MAX of them. */
    fun history(chat: String, max: Int = 60): History {
        val c = command("chat-view", chat = chat).optJSONObject("chat") ?: JSONObject()
        val log = c.optJSONArray("log")
        val said = ArrayList<Pair<Boolean, String>>()
        if (log != null) for (i in 0 until log.length()) {
            val e = log.optJSONObject(i) ?: continue
            val type = e.optString("type")
            val text = e.optString("text")
            if ((type == "user" || type == "assistant") && text.isNotBlank()) said.add((type == "user") to text)
        }
        val busy = c.optBoolean("busy") || c.optBoolean("queued")
        return History(said.takeLast(max), busy, if (busy) c.optString("partial") else "")
    }

    /** TEXT in Flash's own voice: a WAV. */
    fun say(text: String): ByteArray? {
        val a = post("/api/voice/say", JSONObject().put("text", text), timeout = 30000).optString("audio")
        return if (a.isEmpty()) null else Base64.decode(a, Base64.DEFAULT)
    }

    companion object {
        const val TALK_MODE_BUTTON = "button"
        const val TALK_MODE_BOTH = "both"
        const val LEVEL_OFF = "off"
        const val LEVEL_BASIC = "basic"
        const val LEVEL_ADVANCED = "advanced"
        val LEVELS = listOf(LEVEL_OFF, LEVEL_BASIC, LEVEL_ADVANCED)
        const val AGENT = "FlashDevice/1.0 GoogleTV"
        const val DEFAULT_PORT = 7433
    }
}
