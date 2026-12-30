package com.example.minimalplayer.agent

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import android.speech.RecognitionService
import android.speech.SpeechRecognizer
import androidx.core.content.ContextCompat

private fun startEgor(context: Context, action: String? = null) {
    if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return
    runCatching {
        ContextCompat.startForegroundService(context, Intent(context, VoiceAgentService::class.java).setAction(action))
    }
}

/** Пока Егор выбран цифровым помощником, Android держит эту службу сам, даже после перезагрузки. */
class EgorInteractionService : VoiceInteractionService() {
    override fun onReady() {
        super.onReady()
        if (getSharedPreferences("settings", MODE_PRIVATE).getBoolean("agent_on", true)) startEgor(this)
    }
}

/** Долгое нажатие кнопки помощника: сразу слушаем команду. */
class EgorSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession = object : VoiceInteractionSession(this) {
        override fun onShow(args: Bundle?, showFlags: Int) {
            super.onShow(args, showFlags)
            startEgor(context, "listen")
            hide()
        }
    }
}

/** Android требует эту службу у помощника; распознаёт речь сам Егор. */
class EgorRecognitionService : RecognitionService() {
    override fun onStartListening(recognizerIntent: Intent?, listener: Callback?) {
        runCatching { listener?.error(SpeechRecognizer.ERROR_CLIENT) }
    }
    override fun onCancel(listener: Callback?) {}
    override fun onStopListening(listener: Callback?) {}
}
