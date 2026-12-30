package com.example.minimalplayer.ui

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.example.minimalplayer.epg.EpgSyncPreferences
import com.example.minimalplayer.epg.EpgSyncWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

/** Проверяет, отвечает ли поток канала. Только для видимых строк, по четыре за раз. */
object StreamCheck {
    val results = mutableStateMapOf<String, Boolean>()
    private val limit = Semaphore(4)

    suspend fun check(url: String) {
        if (url in results || !url.startsWith("http")) return
        limit.withPermit {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    val c = URL(url).openConnection() as HttpURLConnection
                    c.connectTimeout = 6000
                    c.readTimeout = 6000
                    try {
                        c.responseCode in 200..299 && (".m3u8" !in url ||
                            c.inputStream.bufferedReader().readLine().orEmpty().contains("#EXTM3U"))
                    } finally {
                        c.disconnect()
                    }
                }.getOrDefault(false)
            }
            // кэш не растёт бесконечно при долгом листании каналов
            if (results.size > 1500) results.clear()
            results[url] = ok
        }
    }
}

internal val GREEN = Color(0xFF2E7D32)
internal val RED = Color(0xFFC62828)

/** Кнопка готового источника: идёт загрузка / загружено / ошибка. */
@Composable
internal fun SourceButton(label: String, loading: Boolean, done: Boolean, failed: Boolean, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val fill = when { loading -> Color(0xFF6A4FB3); failed -> RED; done -> GREEN; else -> Color.Transparent }
    OutlinedButton(
        onClick = onClick, enabled = enabled, modifier = modifier,
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = fill, disabledContainerColor = fill,
            contentColor = Color.White, disabledContentColor = Color.White.copy(alpha = if (loading) 1f else 0.6f)
        ),
        contentPadding = PaddingValues(horizontal = 8.dp)
    ) {
        if (loading) {
            CircularProgressIndicator(Modifier.size(14.dp), color = Color.White, strokeWidth = 2.dp)
            Spacer(Modifier.width(6.dp))
        }
        val text = when { loading -> "Загружаю…"; failed -> "Ошибка · повторить"; done -> "✓ $label"; else -> label }
        Text(text, maxLines = 1, style = MaterialTheme.typography.bodySmall)
    }
}

/** Кнопка телепрограммы показывает, что происходит с загрузкой. */
@Composable
internal fun EpgButton(context: Context, url: String, onClick: () -> Unit) {
    var state by remember { mutableStateOf<WorkInfo?>(null) }
    var pressed by remember { mutableStateOf(0) }
    // опрашиваем только пока задача реально идёт и не дольше пяти минут:
    // раньше цикл крутился каждую секунду всё время, пока открыта вкладка
    LaunchedEffect(pressed, url) {
        var polls = 0
        while (true) {
            val info = withContext(Dispatchers.IO) {
                runCatching {
                    WorkManager.getInstance(context).getWorkInfosForUniqueWork(EpgSyncWorker.ONESHOT_NAME).get().firstOrNull()
                }.getOrNull()
            }
            state = info
            val active = info?.state == WorkInfo.State.RUNNING ||
                (info?.state == WorkInfo.State.ENQUEUED && info.runAttemptCount == 0)
            if (!active) break
            polls++
            if (polls >= 300) {
                state = null
                break
            }
            delay(1000)
        }
    }
    val prefs = EpgSyncPreferences(context)
    val info = state
    val running = info?.state == WorkInfo.State.RUNNING || (info?.state == WorkInfo.State.ENQUEUED && info.runAttemptCount == 0)
    val failed = info?.state == WorkInfo.State.FAILED || (info?.state == WorkInfo.State.ENQUEUED && info.runAttemptCount > 0)
    val saved = url.trim() == prefs.epgUrl && prefs.lastSyncEpochMs > 0
    Button(
        onClick = { onClick(); pressed++ },
        enabled = url.isNotBlank() && !running,
        colors = ButtonDefaults.buttonColors(
            containerColor = when { failed -> RED; saved -> GREEN; else -> MaterialTheme.colorScheme.primary },
            contentColor = if (failed || saved) Color.White else MaterialTheme.colorScheme.onPrimary
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(
            when {
                running -> "Загружаю телепрограмму…"
                failed -> "Не загрузилось · повторить"
                saved -> "✓ Сохранено, обновлено в ${formatClock(prefs.lastSyncEpochMs)}"
                else -> "Сохранить и обновить EPG"
            }
        )
    }
}
