package dev.flashproject.tv

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/**
 * The ping when Flash starts listening: two soft bell partials, a rising fifth, gone in a quarter second. Made here
 * rather than shipped as a file, and played on the assistant's own sound stream so it follows the TV's volume.
 */
object Chime {
    private const val RATE = 44100
    private val ping: ShortArray by lazy {
        val n = (RATE * 0.26).toInt()
        ShortArray(n) { i ->
            val t = i.toDouble() / RATE
            val attack = minOf(1.0, t / 0.004)
            // E6, then B6 a beat later: a little lift that says "go on"
            val a = sin(2 * PI * 1318.5 * t) * exp(-t * 18) + 0.35 * sin(2 * PI * 2637.0 * t) * exp(-t * 30)
            val t2 = t - 0.07
            val b = if (t2 < 0) 0.0 else (sin(2 * PI * 1975.5 * t2) * exp(-t2 * 16) + 0.3 * sin(2 * PI * 3951.0 * t2) * exp(-t2 * 28)) * minOf(1.0, t2 / 0.004)
            ((a * 0.5 + b * 0.45) * attack * 0.42 * Short.MAX_VALUE).toInt().coerceIn(-32767, 32767).toShort()
        }
    }

    /** Plays the ping and returns when it has finished, so the microphone doesn't hear it. */
    fun listening() {
        try {
            val track = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(RATE)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(ping.size * 2)
                .build()
            track.write(ping, 0, ping.size)
            track.play()
            Thread.sleep(280)
            track.release()
        } catch (_: Exception) {
        }
    }
}
