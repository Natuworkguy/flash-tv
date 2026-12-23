package dev.flashproject.tv

import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import org.json.JSONObject

/** Here only so Android can let Flash see what is playing (notification access). It reads no notifications. */
class NowPlayingListener : NotificationListenerService()

/** What is playing on the TV, from the apps' media sessions. Android shows them only to an app with notification
 *  access, so this needs it turned on for Flash. */
object NowPlaying {
    fun component(c: Context) = ComponentName(c, NowPlayingListener::class.java)

    fun allowed(c: Context): Boolean = try {
        c.getSystemService(NotificationManager::class.java).isNotificationListenerAccessGranted(component(c))
    } catch (_: Exception) { false }

    /** The session playing (else the most recent one), as Flash's "playing"; null for none or no access. */
    fun read(c: Context): JSONObject? {
        if (!allowed(c)) return null
        val sessions = try {
            c.getSystemService(MediaSessionManager::class.java).getActiveSessions(component(c))
        } catch (_: SecurityException) { return null }
        if (sessions.isEmpty()) return null
        val chosen = sessions.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING } ?: sessions.first()
        return about(c, chosen)
    }

    private fun about(c: Context, session: MediaController): JSONObject? {
        val meta = session.metadata ?: return null
        val title = meta.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
            ?: meta.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty()
        val subtitle = meta.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE)
            ?: meta.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty()
        val description = meta.getString(MediaMetadata.METADATA_KEY_DISPLAY_DESCRIPTION).orEmpty()
        if (title.isBlank() && subtitle.isBlank() && description.isBlank()) return null
        val out = JSONObject().put("title", title).put("subtitle", subtitle).put("description", description)
            .put("app", label(c, session.packageName))
        val duration = meta.getLong(MediaMetadata.METADATA_KEY_DURATION)
        if (duration > 0) out.put("duration", duration / 1000)
        val state = session.playbackState ?: return out
        out.put("state", when (state.state) {
            PlaybackState.STATE_PLAYING -> "playing"
            PlaybackState.STATE_PAUSED -> "paused"
            PlaybackState.STATE_BUFFERING -> "buffering"
            PlaybackState.STATE_STOPPED -> "stopped"
            else -> ""
        })
        var position = state.position
        // the position is as of its last update: while playing, it has moved on since
        if (state.state == PlaybackState.STATE_PLAYING && state.lastPositionUpdateTime > 0) {
            position += ((SystemClock.elapsedRealtime() - state.lastPositionUpdateTime) * state.playbackSpeed).toLong()
        }
        if (duration > 0) position = position.coerceAtMost(duration)
        if (position > 0) out.put("position", position / 1000)
        return out
    }

    /** An app's name as the TV shows it ("Netflix"), else its package. */
    fun label(c: Context, pkg: String): String = try {
        val pm = c.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    } catch (_: Exception) { pkg }
}
