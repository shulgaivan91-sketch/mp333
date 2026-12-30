package com.example.minimalplayer

import android.app.Application
import com.example.minimalplayer.agent.CloudSpeech

class PlayerApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // если прошлый запуск не успел разглушить уведомления, возвращаем звук при старте
        CloudSpeech.restoreMuted(this)
    }
}
