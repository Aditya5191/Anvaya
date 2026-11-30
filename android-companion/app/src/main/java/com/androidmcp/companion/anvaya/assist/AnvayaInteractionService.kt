package com.androidmcp.companion.anvaya.assist

import android.content.Intent
import android.os.Bundle
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import android.speech.RecognitionService
import android.speech.SpeechRecognizer
import com.androidmcp.companion.anvaya.AnvayaActivity
import com.androidmcp.companion.anvaya.service.AnvayaVoiceService

/** Lets Anvaya be chosen as the phone's digital assistant (hold power / corner swipe). */
class AnvayaInteractionService : VoiceInteractionService()

class AnvayaSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession = AnvayaSession(this)
}

class AnvayaSession(private val service: VoiceInteractionSessionService) : VoiceInteractionSession(service) {
    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        val trigger = Intent(service, AnvayaVoiceService::class.java).setAction(AnvayaVoiceService.ACTION_TRIGGER)
        try {
            service.startForegroundService(trigger)
        } catch (_: Exception) {
            // Service can't start from here; open the app instead, which the assistant role is allowed to do.
            startAssistantActivity(
                Intent(service, AnvayaActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    .putExtra("activated", true),
            )
        }
        hide()
    }
}

/** Required for the assistant role; Anvaya uses the keyboard (Wispr Flow) for speech instead. */
class AnvayaRecognitionService : RecognitionService() {
    override fun onStartListening(recognizerIntent: Intent?, listener: Callback?) {
        listener?.error(SpeechRecognizer.ERROR_CLIENT)
    }
    override fun onCancel(listener: Callback?) {}
    override fun onStopListening(listener: Callback?) {}
}
