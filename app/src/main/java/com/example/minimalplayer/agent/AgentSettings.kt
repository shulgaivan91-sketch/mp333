package com.example.minimalplayer.agent

import androidx.compose.foundation.clickable
import android.Manifest
import android.app.role.RoleManager
import android.os.Build
import android.app.NotificationManager
import android.os.PowerManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Раздел «Егор» в настройках. */
@Composable
fun AgentSettings() {
    val context = LocalContext.current
    var message by remember { mutableStateOf("") }
    var hasKey by remember { mutableStateOf(AgentKey.load(context) != null) }
    var hasModel by remember { mutableStateOf(VoiceAgentService.modelReady(context)) }
    val settings = remember { context.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE) }
    val scope = rememberCoroutineScope()
    // после возврата из системных настроек перечитываем разрешения
    var refresh by remember { mutableStateOf(0) }
    val owner = context as? LifecycleOwner
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) refresh++ }
        owner?.lifecycle?.addObserver(observer)
        onDispose { owner?.lifecycle?.removeObserver(observer) }
    }
    val phonePermissions = arrayOf(Manifest.permission.READ_CONTACTS, Manifest.permission.CALL_PHONE)
    val hasPhone = refresh >= 0 && phonePermissions.all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }
    val hasOverlay = refresh >= 0 && Settings.canDrawOverlays(context)
    val askPhone = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { refresh++ }
    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val text = runCatching { context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } }.getOrNull()
            val error = if (text == null) "Не получилось прочитать файл" else AgentKey.importJson(context, text)
            hasKey = error == null
            message = error.orEmpty()
        }
    }
    val pickModel = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            message = "Распаковываю модель…"
            val result = withContext(Dispatchers.IO) {
                runCatching { VoiceAgentService.installModel(context, context.contentResolver.openInputStream(uri)!!) }
            }
            hasModel = VoiceAgentService.modelReady(context)
            message = if (result.isSuccess) "" else "Не тот файл: ${result.exceptionOrNull()?.message}"
        }
    }
    fun start() {
        VoiceAgentService.info = ""
        // ручное включение снимает «паузу на час»
        settings.edit().putLong("agent_paused_until", 0L).apply()
        ContextCompat.startForegroundService(context, Intent(context, VoiceAgentService::class.java))
    }
    val askMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        if (granted[Manifest.permission.RECORD_AUDIO] == true) start() else message = "Нет разрешения на микрофон"
    }
    val active = VoiceAgentService.active
    var autoplay by remember { mutableStateOf(settings.getBoolean("video_autoplay", false)) }
    val pausedUntil = refresh >= 0 && settings.getLong("agent_paused_until", 0L) > System.currentTimeMillis()
    var checkingKey by remember { mutableStateOf(false) }
    var keyCheck by remember { mutableStateOf("") }
    var showLog by remember { mutableStateOf(false) }
    var logText by remember { mutableStateOf("") }
    val version = remember {
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull().orEmpty()
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(if (version.isBlank()) "Egor Player" else "Версия $version", color = Color(0xFF66BB6A))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Автовоспроизведение видео", modifier = Modifier.weight(1f))
            Switch(checked = autoplay, onCheckedChange = {
                autoplay = it
                settings.edit().putBoolean("video_autoplay", it).apply()
            })
        }
        val name = settings.getString("agent_name", "Егор") ?: "Егор"
        fun openSettings(action: String, own: Boolean) {
            val target = Intent(action)
            if (own) target.data = Uri.parse("package:${context.packageName}")
            context.startActivity(target)
        }
        val key = if (hasKey) AgentKey.load(context)?.model ?: "загружен" else "не загружен"
        var mode by remember { mutableStateOf(settings.getString("mode", "google")) }

        Text("1. $name: ${if (active) "работает" else "выключен"}", style = MaterialTheme.typography.titleMedium,
            color = if (active) Color(0xFF66BB6A) else Color(0xFFEF5350))
        Text("Нейросеть: $key. ${VoiceAgentService.info}", style = MaterialTheme.typography.bodySmall)
        if (pausedUntil) {
            val until = SimpleDateFormat("HH:mm", Locale("ru")).format(Date(settings.getLong("agent_paused_until", 0L)))
            Text("Пауза до $until. Нажмите «Включить $name», чтобы вернуть сейчас.",
                style = MaterialTheme.typography.bodySmall, color = Color(0xFFFFB74D))
        }
        StatusButton(active, "$name активен", "Включить $name") {
            settings.edit().putBoolean("agent_on", !active).apply()
            if (active) context.stopService(Intent(context, VoiceAgentService::class.java))
            else askMic.launch(if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
                else arrayOf(Manifest.permission.RECORD_AUDIO))
        }
        if (active) OutlinedButton(
            onClick = {
                context.startService(Intent(context, VoiceAgentService::class.java).setAction("restart"))
                message = "Перезапускаю распознавание"
            },
            modifier = Modifier.fillMaxWidth()
        ) { Text("Перезапустить распознавание") }

        Text("2. Как распознавать речь", style = MaterialTheme.typography.titleMedium)
        listOf(
            Triple("standard", "Стандартный (на телефоне)", "Без интернета. По тестам разработчика модели верно примерно 68–88 слов из 100, в шуме хуже."),
            Triple("google", "Google", "Имя ловит телефон, команды слушает Google. Обычно точнее, но опубликованного процента нет. Речь уходит в Google."),
            Triple("big", "Большой словарь (1,8 ГБ): недоступен", "На тестах точнее, примерно 64–96 слов из 100, но это серверная модель: ей нужно до 16 ГБ памяти, на телефоне приложение, скорее всего, упадёт.")
        ).forEach { (id, title, about) ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = mode == id, enabled = id != "big", onClick = {
                    mode = id
                    settings.edit().putString("mode", id).apply()
                })
                Column { Text(title); Text(about, style = MaterialTheme.typography.bodySmall) }
            }
        }

        var localOnly by remember { mutableStateOf(settings.getBoolean("local_only", false)) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Не отправлять в нейросеть")
                Text("Работают только команды телефона. Вопросы и действия на экране отключаются. Распознавание Google настраивается выше.",
                    style = MaterialTheme.typography.bodySmall)
            }
            Switch(checked = localOnly, onCheckedChange = { localOnly = it; settings.edit().putBoolean("local_only", it).apply() })
        }

        Text("3. Разрешения и функции", style = MaterialTheme.typography.titleMedium)
        val ok = refresh >= 0
        Item("Микрофон и модель речи", hasModel, "Чтобы слышать и понимать слова.", "Загрузить модель речи") { pickModel.launch(arrayOf("*/*")) }
        Item("Ключ нейросети", hasKey, "Разговоры, вопросы и действия на экране.", "Загрузить ключ из файла") { pickFile.launch(arrayOf("*/*")) }
        if (hasKey) Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(enabled = !checkingKey, onClick = {
                checkingKey = true
                keyCheck = ""
                scope.launch {
                    keyCheck = VoiceAgentService.checkKey(context)
                    checkingKey = false
                }
            }) { Text(if (checkingKey) "Проверяю…" else "Проверить ключ") }
            if (keyCheck.isNotBlank()) Text("  $keyCheck", style = MaterialTheme.typography.bodySmall)
        }
        Item("Звонки и контакты", hasPhone, "«Позвони маме», «напиши Саше».", "Разрешить") { askPhone.launch(phonePermissions) }
        Item("Облачко и запуск приложений", hasOverlay, "Свечение у камеры, «открой телеграм», карты, поиск, будильник.", "Разрешить") {
            openSettings(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, true)
        }
        Item("Управление экраном", ok && ControlService.instance != null,
            "«Домой», «назад», фото, «запомни действие …», «открой галерею», действия в приложениях, «запиши голосовое» и «запиши кружок» в открытом чате. Служба видит экран. Если не даёт включить: Настройки → Приложения → Egor Player → ⋮ → «Разрешить ограниченные настройки».",
            "Включить") { openSettings(Settings.ACTION_ACCESSIBILITY_SETTINGS, false) }
        Item("Яркость", ok && Settings.System.canWrite(context), "«Ярче», «темнее».", "Разрешить") { openSettings(Settings.ACTION_MANAGE_WRITE_SETTINGS, true) }
        Item("Режимы звука", ok && context.getSystemService(NotificationManager::class.java).isNotificationPolicyAccessGranted,
            "«Без звука», «вибро».", "Разрешить") { openSettings(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS, false) }
        Item("Календарь", ok && ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED,
            "«Что у меня сегодня».", "Разрешить") { askPhone.launch(arrayOf(Manifest.permission.READ_CALENDAR)) }
        Item("Фото и видео", ok && ContextCompat.checkSelfPermission(context,
            if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED,
            "Отправить записанное видео, удалить последние файлы.", "Разрешить") {
            askPhone.launch(if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
                else arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE))
        }
        Item("Уведомления", ok && NoticeService.instance != null, "«Прочитай уведомления».", "Разрешить") {
            openSettings(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS, false)
        }
        Item("Работа в фоне", ok && context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName),
            "Чтобы телефон не усыплял $name. На OnePlus ещё включите автозапуск.", "Разрешить") {
            openSettings(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, true)
        }
        if (Build.VERSION.SDK_INT >= 29) Item("Помощник телефона", ok && context.getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_ASSISTANT),
            "Работа без открытого плеера, вызов кнопкой вместо Google.", "Выбрать") { openSettings(Settings.ACTION_VOICE_INPUT_SETTINGS, false) }
        TextButton(onClick = { openSettings(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, true) }) { Text("Настройки приложения и автозапуска") }
        // журнал: что слышал и что ответил Егор — чтобы понять, почему нажалась не та кнопка
        TextButton(onClick = {
            showLog = !showLog
            if (showLog) logText = AgentLog.text()
        }) { Text(if (showLog) "Скрыть журнал Егора" else "Журнал команд и ответов") }
        if (showLog) Text(if (logText.isBlank()) "Пока пусто" else logText, style = MaterialTheme.typography.bodySmall)
        if (message.isNotBlank()) Text(message)
    }
}

/** Зелёная кнопка — всё готово, обычная — нужно нажать. */
@Composable
private fun StatusButton(done: Boolean, ready: String, todo: String, onClick: () -> Unit) {
    if (done) Button(
        onClick = onClick,
        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2E7D32), contentColor = Color.White),
        modifier = Modifier.fillMaxWidth()
    ) { Text(ready) }
    else OutlinedButton(onClick = onClick, modifier = Modifier.fillMaxWidth()) { Text(todo) }
}

/** Пункт разрешения: точка показывает статус, по нажатию — что даёт и кнопка. */
@Composable
private fun Item(title: String, done: Boolean, about: String, action: String, onClick: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().clickable { open = !open }.padding(vertical = 8.dp)) {
        Text((if (done) "🟢 " else "🔴 ") + title)
        if (open) {
            Text(about, style = MaterialTheme.typography.bodySmall)
            StatusButton(done, "Готово", action, onClick)
        }
    }
}
