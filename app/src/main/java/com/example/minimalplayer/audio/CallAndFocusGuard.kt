package com.example.minimalplayer.audio

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.telephony.PhoneStateListener
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import androidx.media3.common.Player

class CallAndFocusGuard(
    private val context: Context,
    private val playerProvider: () -> Player?,
    private val autoResumeAfterCall: Boolean = false,
    private val onCallStateChanged: (Boolean) -> Unit = {}
) {
    private val tm: TelephonyManager? = ContextCompat.getSystemService(context, TelephonyManager::class.java)
    private var pausedByCall = false
    private var inCall = false
    private var callback: Any? = null
    private var legacy: Any? = null

    val playerListener = object : Player.Listener {
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS) pausedByCall = true
            else if (playWhenReady) pausedByCall = false
        }
    }

    /** Идемпотентно: можно вызывать повторно, например после выдачи READ_PHONE_STATE. */
    fun start() {
        val manager = tm ?: return
        if (callback != null || legacy != null) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) ==
                PackageManager.PERMISSION_GRANTED
            if (!granted) return
            val cb = object : TelephonyCallback(), TelephonyCallback.CallStateListener {
                override fun onCallStateChanged(state: Int) = handle(state)
            }
            callback = cb
            runCatching { manager.registerTelephonyCallback(ContextCompat.getMainExecutor(context), cb) }
                .onFailure { callback = null }
        } else {
            @Suppress("DEPRECATION")
            val l = object : PhoneStateListener() {
                @Deprecated("Deprecated in Java")
                override fun onCallStateChanged(state: Int, phoneNumber: String?) = handle(state)
            }
            legacy = l
            @Suppress("DEPRECATION")
            runCatching { manager.listen(l, PhoneStateListener.LISTEN_CALL_STATE) }.onFailure { legacy = null }
        }
    }

    fun stop() {
        val manager = tm ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (callback as? TelephonyCallback)?.let { runCatching { manager.unregisterTelephonyCallback(it) } }
        } else {
            @Suppress("DEPRECATION")
            (legacy as? PhoneStateListener)?.let { runCatching { manager.listen(it, PhoneStateListener.LISTEN_NONE) } }
        }
        callback = null
        legacy = null
    }

    private fun handle(state: Int) {
        val now = state != TelephonyManager.CALL_STATE_IDLE
        val ended = inCall && !now
        inCall = now
        onCallStateChanged(now)
        val player = playerProvider()
        if (now) {
            if (player != null && player.playWhenReady) { pausedByCall = true; player.pause() }
        } else if (ended) {
            if (autoResumeAfterCall && pausedByCall) player?.play()
            pausedByCall = false
        }
    }
}
