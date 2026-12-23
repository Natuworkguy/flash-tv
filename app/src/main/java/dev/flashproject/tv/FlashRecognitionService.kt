package dev.flashproject.tv

import android.content.Intent
import android.speech.RecognitionService
import android.speech.SpeechRecognizer

/** Required assistant metadata. Flash's own speech is handled by its paired computer. */
class FlashRecognitionService : RecognitionService() {
    override fun onStartListening(intent: Intent?, listener: Callback) {
        listener.error(SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED)
    }
    override fun onStopListening(listener: Callback) {}
    override fun onCancel(listener: Callback) {}
}
