package dev.flashproject.tv

import android.content.Intent
import android.os.Bundle
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService

/** The assistant button starts a single overlay conversation over the current app. */
class FlashAssistantService : VoiceInteractionService()

class FlashAssistantSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession =
        object : VoiceInteractionSession(this) {
            override fun onShow(args: Bundle?, showFlags: Int) {
                super.onShow(args, showFlags)
                val context = this@FlashAssistantSessionService
                val paired = FlashLink(context).paired
                val microphone = context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) ==
                    android.content.pm.PackageManager.PERMISSION_GRANTED
                if (paired && microphone && android.provider.Settings.canDrawOverlays(context)) {
                    ListenService.wake(context)
                } else {
                    startAssistantActivity(Intent(context, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
                }
                hide()
            }
        }
}
