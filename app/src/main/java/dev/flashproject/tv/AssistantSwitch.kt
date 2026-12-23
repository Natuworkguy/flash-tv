package dev.flashproject.tv

import android.app.Activity
import android.app.role.RoleManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.service.voice.VoiceInteractionService

/** Let Android own the assistant selection. Writing secure settings alone does not change its
 * persistent assistant role, and Android can restore the previous role holder at startup. */
object AssistantSwitch {
    private const val A11Y = "enabled_accessibility_services"
    private const val REQUEST_ASSISTANT = 730

    enum class Selection(val title: String, val explanation: String) {
        FLASH("Hey Flash", "Flash is your default assistant. Select this to change it in Android settings."),
        TEMPORARY("Finish Flash setup", "Flash is active but isn't registered as the default assistant. Confirm Flash with Android so your choice can survive a restart."),
        PENDING("Flash selected", "Android has selected Flash, but its assistant service isn't active yet. Check the default assistant settings."),
        OTHER("Choose assistant", "Choose Flash as your default assistant in Android to use the remote's voice button.")
    }

    // null means this Android version/device doesn't expose the assistant role API.
    private fun roleHeld(c: Context): Boolean? {
        if (Build.VERSION.SDK_INT < 29) return null
        val roles = c.getSystemService(RoleManager::class.java) ?: return null
        return if (roles.isRoleAvailable(RoleManager.ROLE_ASSISTANT))
            roles.isRoleHeld(RoleManager.ROLE_ASSISTANT) else null
    }

    internal fun selection(active: Boolean, held: Boolean?): Selection = when {
        active && held == false -> Selection.TEMPORARY
        active -> Selection.FLASH
        held == true -> Selection.PENDING
        else -> Selection.OTHER
    }

    fun selection(c: Context): Selection = selection(
        VoiceInteractionService.isActiveService(c, ComponentName(c, FlashAssistantService::class.java)),
        roleHeld(c))

    fun controlsOn(c: Context): Boolean =
        Settings.Secure.getString(c.contentResolver, A11Y).orEmpty().split(':')
            .any { ComponentName.unflattenFromString(it) == ComponentName(c, TVControlService::class.java) }

    /** Called only from the user's button, never from boot or a background service. */
    fun choose(activity: Activity) {
        if (Build.VERSION.SDK_INT >= 29 && roleHeld(activity) == false) {
            val roles = activity.getSystemService(RoleManager::class.java)
            try {
                activity.startActivityForResult(roles.createRequestRoleIntent(RoleManager.ROLE_ASSISTANT),
                    REQUEST_ASSISTANT)
                return
            } catch (_: ActivityNotFoundException) {
                // Some TV builds have no role prompt. Try their system settings instead.
            } catch (_: IllegalArgumentException) {
                // The role became unavailable; don't change secure settings behind the user's back.
            }
        }
        // Android 9 and role-less TVs, or when the user wants to switch away from Flash.
        for (action in listOf(Settings.ACTION_VOICE_INPUT_SETTINGS, Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)) {
            try {
                activity.startActivity(Intent(action))
                return
            } catch (_: ActivityNotFoundException) {
            }
        }
        error("This TV does not expose a default-assistant chooser. You can still use Talk in Flash.")
    }
}
