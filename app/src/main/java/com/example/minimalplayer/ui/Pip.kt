package com.example.minimalplayer.ui

import android.app.PictureInPictureParams
import android.os.Build
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.PictureInPictureModeChangedInfo
import androidx.core.util.Consumer
import androidx.lifecycle.Lifecycle
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.compose.PlayerSurface

/** Свёрнуто ли приложение в окошко «картинка в картинке». */
internal object PipState {
    var active by mutableStateOf(false)
}

/**
 * Окошко с видео или ТВ поверх рабочего стола и других приложений.
 * Появляется, когда во время просмотра уходишь на главный экран.
 */
@OptIn(UnstableApi::class)
@Composable
fun PictureInPicture(player: Player?, ui: PlayerUi) {
    val activity = LocalContext.current as? ComponentActivity ?: return
    val canPip = ui.hasMedia && ui.hasVideo && ui.isPlaying
    val aspect = if (ui.videoAspect > 0f) ui.videoAspect.coerceIn(0.45f, 2.35f) else 16f / 9f

    fun params(): PictureInPictureParams {
        val builder = PictureInPictureParams.Builder().setAspectRatio(Rational((aspect * 1000).toInt(), 1000))
        if (Build.VERSION.SDK_INT >= 31) builder.setAutoEnterEnabled(canPip)
        return builder.build()
    }

    LaunchedEffect(canPip, aspect) {
        runCatching { activity.setPictureInPictureParams(params()) }
    }

    // Android 10–11: входим в окошко сами при уходе на главный экран
    val latest by rememberUpdatedState(if (canPip) ({ params() }) else null)
    val currentPlayer by rememberUpdatedState(player)
    DisposableEffect(activity) {
        val leave = Runnable {
            if (Build.VERSION.SDK_INT < 31) latest?.let { runCatching { activity.enterPictureInPictureMode(it()) } }
        }
        val changed = Consumer<PictureInPictureModeChangedInfo> { info ->
            PipState.active = info.isInPictureInPictureMode
            // окошко закрыли крестиком — останавливаем воспроизведение
            if (!info.isInPictureInPictureMode && activity.lifecycle.currentState == Lifecycle.State.CREATED) {
                currentPlayer?.pause()
            }
        }
        activity.addOnUserLeaveHintListener(leave)
        activity.addOnPictureInPictureModeChangedListener(changed)
        onDispose {
            activity.removeOnUserLeaveHintListener(leave)
            activity.removeOnPictureInPictureModeChangedListener(changed)
        }
    }

    if (PipState.active && player != null) {
        Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
            PlayerSurface(player = player, modifier = Modifier.aspectRatio(aspect))
        }
    }
}
