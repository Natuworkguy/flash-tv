package dev.flashproject.tv

import android.util.Log
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/**
 * Debugging from the computer, while it is allowed on the TV. Flash's event stream brings the TV extension's
 * signals (show the glow, wake up, say this); each one meant for this TV is handed to [onSignal]. This TV's own
 * id among Flash's devices is learned from the first status it sends that comes back on the stream.
 */
class DebugStream(private val link: FlashLink, private val onSignal: (String, JSONObject) -> Unit) {
    @Volatile private var running = false
    @Volatile var myId = ""
    val tag = java.util.UUID.randomUUID().toString().take(8)
    private var conn: HttpURLConnection? = null

    fun start() {
        if (running) return
        running = true
        thread(name = "flash-debug-stream") { loop() }
    }

    fun stop() {
        running = false
        try { conn?.disconnect() } catch (_: Exception) {}
    }

    private fun loop() {
        var backoff = 1000L
        while (running) {
            try {
                val c = URL(link.base + "/api/events").openConnection() as HttpURLConnection
                conn = c
                c.connectTimeout = 5000
                c.readTimeout = 70000          // Flash pings an idle stream well inside this
                c.setRequestProperty("User-Agent", FlashLink.AGENT)
                c.setRequestProperty("X-Flash-Device", link.key)
                c.setRequestProperty("Accept", "text/event-stream")
                if (c.responseCode !in 200..299) throw FlashLink.Refused("events: ${c.responseCode}")
                backoff = 1000L
                c.inputStream.bufferedReader().useLines { lines ->
                    for (line in lines) {
                        if (!running) break
                        if (line.startsWith("data: ")) handle(line.substring(6))
                    }
                }
            } catch (e: Exception) {
                if (!running) break
                Log.w(ListenService.TAG, "debug stream: $e")
                Thread.sleep(backoff)
                backoff = minOf(backoff * 2, 30000L)
            } finally {
                try { conn?.disconnect() } catch (_: Exception) {}
            }
        }
    }

    private fun handle(text: String) {
        val e = try { JSONObject(text) } catch (_: Exception) { return }
        if (e.optString("type") != "extension-signal" || e.optString("name") != EXTENSION) return
        val signal = e.optString("signal")
        val data = e.optJSONObject("data") ?: JSONObject()
        val from = e.optString("from")
        // our own status, come back: now we know which device we are
        if (signal == "status" || signal == "control-status") {
            if (data.optString("tag") == tag && from.isNotEmpty()) myId = from
            return
        }
        if (signal == "log") return
        if (from.isNotEmpty() && from == myId) return
        val to = e.optString("to")
        if (to.isNotEmpty() && to != myId) return
        onSignal(signal, data)
    }

    companion object {
        const val EXTENSION = "tv"
    }
}
