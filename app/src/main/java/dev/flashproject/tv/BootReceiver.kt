package dev.flashproject.tv

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.util.Log

/**
 * The TV turned on: listening again. A microphone service may only be started while the app is in front, so this
 * opens the pairing screen for a moment (allowed, since the app may draw over others), which starts the service
 * and closes itself.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED &&
            intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val link = FlashLink(context)
        if (!link.paired || link.talkMode != FlashLink.TALK_MODE_BOTH) return
        if (!Settings.canDrawOverlays(context)) {
            Log.w(ListenService.TAG, "Open Flash to listen: display over other apps is not allowed")
            return
        }
        try {
            context.startActivity(Intent(context, MainActivity::class.java)
                .putExtra(MainActivity.EXTRA_AUTO, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION))
        } catch (e: Exception) {
            Log.w(ListenService.TAG, "could not open at boot: $e")
            // Android may reject a background microphone service or silence its mic. Open Flash manually instead.
        }
    }
}
