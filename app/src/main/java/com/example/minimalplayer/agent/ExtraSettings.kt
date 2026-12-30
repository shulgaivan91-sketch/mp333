package com.example.minimalplayer.agent

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.example.minimalplayer.Backup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/** Имя помощника, его голос и копия данных. */
@Composable
fun ExtraSettings() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { context.getSharedPreferences("settings", Context.MODE_PRIVATE) }
    var name by remember { mutableStateOf(prefs.getString("agent_name", "Егор").orEmpty()) }
    var message by remember { mutableStateOf("") }
    // итог восстановления переживает перезапуск экрана
    LaunchedEffect(Unit) {
        val saved = prefs.getString("backup_message", "").orEmpty()
        if (saved.isNotBlank()) {
            message = saved
            prefs.edit().remove("backup_message").apply()
        }
    }

    var engine by remember { mutableStateOf<TextToSpeech?>(null) }
    var voices by remember { mutableStateOf<List<Voice>>(emptyList()) }
    var chosen by remember { mutableStateOf(prefs.getString("agent_voice", "").orEmpty()) }
    DisposableEffect(Unit) {
        var tts: TextToSpeech? = null
        tts = TextToSpeech(context.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                voices = runCatching {
                    tts?.voices.orEmpty()
                        .filter { it.locale.language == "ru" && TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features }
                        .sortedBy { it.name }
                }.getOrDefault(emptyList())
                engine = tts
            }
        }
        onDispose { tts?.shutdown() }
    }

    val saveTo = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) scope.launch {
            Backup.setTarget(context, uri)
            message = "Сохраняю копию…"
            val ok = Backup.save(context, uri)
            message = if (ok) "Копия сохранена и будет обновляться сама" else "Не удалось сохранить копию"
        }
    }
    val restoreFrom = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            message = "Восстанавливаю…"
            val summary = withContext(Dispatchers.IO) { Backup.restoreDetailed(context, uri) }
            if (summary == null) {
                message = "Это не файл копии"
            } else {
                val what = "Восстановлено: источников ${summary.sources}, каналов ${summary.channels}" +
                    if (summary.prefs) ", настройки" else ""
                // сообщение покажем в настройках после перезапуска экрана
                prefs.edit().putString("backup_message", "$what. Открываю приложение заново…").apply()
                Backup.restart(context)
            }
        }
    }
    val inspectFrom = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            message = "Проверяю копию…"
            message = Backup.inspect(context, uri)
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = name,
            onValueChange = { value ->
                name = value.filter { it.isLetter() }
                if (name.length >= 3) {
                    prefs.edit().putString("agent_name", name).apply()
                }
            },
            label = { Text("Имя помощника (по-русски, одно слово)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        if (voices.isNotEmpty()) Text("Голос помощника (нажмите, чтобы послушать)")
        voices.forEachIndexed { index, voice ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = voice.name == chosen, onClick = {
                    chosen = voice.name
                    prefs.edit().putString("agent_voice", voice.name).apply()
                    engine?.voice = voice
                    engine?.speak("Привет, меня зовут $name", TextToSpeech.QUEUE_FLUSH, null, "sample")
                })
                Text("Голос ${index + 1}" + if (voice.isNetworkConnectionRequired) " (нужен интернет)" else "")
            }
        }
        Text("Копия избранного и настроек", style = MaterialTheme.typography.titleMedium)
        Button(onClick = { saveTo.launch("MinimalPlayer_backup.zip") }) { Text("Сохранить копию") }
        OutlinedButton(onClick = { restoreFrom.launch(arrayOf("*/*")) }) { Text("Восстановить из копии") }
        OutlinedButton(onClick = { inspectFrom.launch(arrayOf("*/*")) }) { Text("Проверить копию") }
        Text("Копия хранит избранные каналы, источники, настройки и тексты песен. Модель речи и ключ нейросети в неё не попадают.",
            style = MaterialTheme.typography.bodySmall)
        if (message.isNotBlank()) Text(message)
    }
}

/** Обновляет выбранный файл копии каждый раз, когда приложение сворачивают. */
@Composable
fun AutoBackup() {
    val context = LocalContext.current
    val owner = context as? androidx.lifecycle.LifecycleOwner ?: return
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) Backup.target(context)?.let { uri ->
                val app = context.applicationContext
                // запись одна за другой и в фоне, без собственного потока на каждое сворачивание
                Backup.saveAsync(app, uri)
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
}
