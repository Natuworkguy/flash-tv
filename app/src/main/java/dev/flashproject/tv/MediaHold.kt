package dev.flashproject.tv

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.view.KeyEvent

/**
 * What is playing on the TV, held while Flash listens and answers: Flash asks Android for the sound to itself for a
 * moment, as speech does, so the app playing pauses, and lets it go after, so the app plays on. An app that keeps
 * playing anyway is paused with the remote's pause, and played again after.
 *
 * Play or pause asked of Flash while it holds the sound is kept for after: "pause" leaves it paused when Flash is done,
 * "play" plays it then.
 */
class MediaHold(context: Context) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private var request: AudioFocusRequest? = null
    private var wasPlaying = false
    private var pausedByKey = false
    @Volatile private var lost = false
    @Volatile private var playAfter = false

    val held: Boolean get() = request != null

    /** Holds what is playing, until let go. Waits a moment to see that it paused. */
    @Synchronized
    fun take() {
        if (request != null) return
        wasPlaying = audio.isMusicActive
        playAfter = wasPlaying
        pausedByKey = false
        lost = false
        val asked = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
            .setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setWillPauseWhenDucked(true)
            .setOnAudioFocusChangeListener { change ->
                // something else began to play (say Flash opened a show): it is not paused or played after
                if (change == AudioManager.AUDIOFOCUS_LOSS) lost = true
            }
            .build()
        audio.requestAudioFocus(asked)
        request = asked
        if (!wasPlaying) return
        Thread.sleep(WAIT_MS)
        if (audio.isMusicActive) {
            press(KeyEvent.KEYCODE_MEDIA_PAUSE)
            pausedByKey = true
        }
    }

    /** Play or pause, asked while held: what it does after. */
    fun toggle() {
        playAfter = !playAfter
    }

    /** Nothing plays on after (the TV is going to sleep). */
    fun keepPaused() {
        playAfter = false
    }

    /** Lets what was playing play on, or stay paused if pause was asked. */
    @Synchronized
    fun release() {
        val asked = request ?: return
        request = null
        if (lost) {
            audio.abandonAudioFocusRequest(asked)
            return
        }
        // paused before the sound is let go, so the app doesn't play on by itself
        if (wasPlaying && !playAfter && !pausedByKey) press(KeyEvent.KEYCODE_MEDIA_PAUSE)
        audio.abandonAudioFocusRequest(asked)
        if (playAfter && (pausedByKey || !wasPlaying)) press(KeyEvent.KEYCODE_MEDIA_PLAY)
    }

    private fun press(code: Int) {
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
    }

    companion object {
        /** How long an app takes to pause once the sound is Flash's. */
        private const val WAIT_MS = 400L
    }
}
