package com.example.minimalplayer.ui

import android.Manifest
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.example.minimalplayer.agent.VoiceAgentService

/**
 * Первый запуск в три коротких шага. Микрофон не включается сам по себе:
 * голосовой помощник — отдельный выбор человека, а не побочный эффект установки.
 */
@Composable
fun Onboarding(onDone: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE) }
    var page by remember { mutableIntStateOf(0) }
    val askMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        val ok = granted[Manifest.permission.RECORD_AUDIO] == true
        prefs.edit().putBoolean("agent_on", ok).putBoolean("onboarding_done", true).apply()
        if (ok) {
            runCatching { ContextCompat.startForegroundService(context, Intent(context, VoiceAgentService::class.java)) }
        }
        onDone()
    }
    fun finish() {
        prefs.edit().putBoolean("onboarding_done", true).apply()
        onDone()
    }

    Box(Modifier.fillMaxSize().background(Color(0xFF0E0D12))) {
        Column(Modifier.fillMaxSize().padding(24.dp)) {
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                when (page) {
                    0 -> {
                        Text("Egor Player", style = MaterialTheme.typography.headlineMedium, color = Color.White)
                        Text(
                            "Плеер песен, радио, ТВ и видео с текстами песен. " +
                                "Плюс голосовой помощник «Егор»: его можно включить или не включать — приложение работает и без него.",
                            style = MaterialTheme.typography.bodyLarge, color = Color.White
                        )
                        Text(
                            "Внутри: плейлисты IPTV и радио, телепрограмма, эквалайзер, субтитры, таймер сна, " +
                                "перевод субтитров и текстов на телефоне.",
                            style = MaterialTheme.typography.bodyMedium, color = Color.White.copy(alpha = 0.8f)
                        )
                    }
                    1 -> {
                        Text("Разрешения", style = MaterialTheme.typography.headlineSmall, color = Color.White)
                        Text(
                            "Плееру нужны доступ к музыке и видео на телефоне, уведомления и звонки. " +
                                "Остальные разрешения (контакты, календарь, экран, уведомления) спрашиваются " +
                                "по одной кнопке в разделе «Егор» — только если что-то из этого вам нужно.",
                            style = MaterialTheme.typography.bodyLarge, color = Color.White
                        )
                        Text(
                            "Микрофон приложение на первом запуске не просит: он нужен только помощнику.",
                            style = MaterialTheme.typography.bodyMedium, color = Color.White.copy(alpha = 0.8f)
                        )
                    }
                    else -> {
                        Text("Голосовой помощник «Егор»", style = MaterialTheme.typography.headlineSmall, color = Color.White)
                        Text(
                            "Если включить Егора, приложение будет постоянно слушать микрофон, чтобы услышать имя. " +
                                "Команды распознаются на телефоне, а сложные вопросы и действия уходят в нейросеть " +
                                "только если вы загрузите свой ключ. В настройках Егора есть пауза на час и полное выключение.",
                            style = MaterialTheme.typography.bodyLarge, color = Color.White
                        )
                        Spacer(Modifier.padding(4.dp))
                        Button(
                            onClick = {
                                askMic.launch(
                                    if (android.os.Build.VERSION.SDK_INT >= 33)
                                        arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
                                    else arrayOf(Manifest.permission.RECORD_AUDIO)
                                )
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("Включить Егора") }
                        OutlinedButton(onClick = { finish() }, modifier = Modifier.fillMaxWidth()) { Text("Не сейчас — включу позже в настройках") }
                    }
                }
            }
            Row(Modifier.fillMaxWidth()) {
                if (page > 0) TextButton(onClick = { page-- }) { Text("Назад") }
                Spacer(Modifier.weight(1f))
                if (page < 2) Button(onClick = { page++ }) { Text("Далее") } else TextButton(onClick = { finish() }) { Text("Закрыть") }
            }
        }
    }
}
