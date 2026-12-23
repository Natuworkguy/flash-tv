package dev.flashproject.tv

import android.content.Context
import android.media.AudioAttributes
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The TV's own voice (its text to speech), for when Flash on the computer gives none: its voice isn't set up
 * there, it failed, or what it sent wouldn't play. Started the first time it is needed, and tried again later if it
 * wouldn't start. Used off the main thread only: it waits for the system, which answers on the main thread.
 */
class TvVoice(context: Context) {
    private val context = context.applicationContext
    @Volatile private var tts: TextToSpeech? = null
    @Volatile private var ready = CountDownLatch(1)
    @Volatile private var works = false
    private val saying = ConcurrentHashMap<String, CountDownLatch>()

    private fun start(): TextToSpeech {
        val started = CountDownLatch(1)
        ready = started
        works = false
        val made = TextToSpeech(context) { status ->
            works = status == TextToSpeech.SUCCESS
            started.countDown()
        }
        made.setAudioAttributes(AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANT)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
        made.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            private fun over(id: String?) { id?.let { saying.remove(it)?.countDown() } }
            override fun onStart(id: String?) = Unit
            override fun onDone(id: String?) = over(id)
            @Deprecated("Deprecated")
            override fun onError(id: String?) = over(id)
            override fun onError(id: String?, code: Int) = over(id)
            override fun onStop(id: String?, interrupted: Boolean) = over(id)
        })
        return made
    }

    @Synchronized
    private fun engine(): TextToSpeech? {
        val made = tts ?: start().also { tts = it }
        if (!ready.await(START_SECONDS, TimeUnit.SECONDS)) return null
        if (works) return made
        // it didn't start (no voice on the TV, or not yet): tried again next time
        made.shutdown()
        tts = null
        return null
    }

    /** Says TEXT and returns once it has been said, or STOP says to stop. False when the TV has no voice to say it
     *  with. */
    fun say(text: String, stop: () -> Boolean): Boolean {
        if (text.isBlank()) return true
        val voice = engine() ?: return false
        val id = UUID.randomUUID().toString()
        val done = CountDownLatch(1)
        saying[id] = done
        val asked = voice.speak(text.take(TextToSpeech.getMaxSpeechInputLength() - 1), TextToSpeech.QUEUE_FLUSH,
            Bundle(), id)
        if (asked != TextToSpeech.SUCCESS) {
            saying.remove(id)
            return false
        }
        // an eighth of a second a letter is more than any voice takes; never left waiting on one that went quiet
        val until = System.currentTimeMillis() + 8000 + text.length * 125L
        while (done.count > 0 && !stop() && System.currentTimeMillis() < until) Thread.sleep(100)
        if (done.count > 0) voice.stop()
        saying.remove(id)
        return true
    }

    /** On the main thread too: it never waits. */
    fun shutdown() {
        tts?.shutdown()
        tts = null
    }

    companion object {
        /** How long the TV's voice gets to start. */
        private const val START_SECONDS = 4L
    }
}
