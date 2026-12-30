package com.example.minimalplayer.recording

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

sealed interface RecordingStatus {
    data object Idle : RecordingStatus
    data class Recording(val stationName: String, val filePath: String, val bytesWritten: Long, val elapsedMs: Long) : RecordingStatus
    data class Completed(val stationName: String, val filePath: String, val bytesWritten: Long, val durationMs: Long) : RecordingStatus
    data class Error(val message: String, val partialFilePath: String? = null) : RecordingStatus
}

class RadioStreamRecorder(
    private val context: Context,
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    @Volatile private var call: Call? = null

    private val _status = MutableStateFlow<RecordingStatus>(RecordingStatus.Idle)
    val status: StateFlow<RecordingStatus> = _status.asStateFlow()
    val isRecording: Boolean get() = _status.value is RecordingStatus.Recording

    fun start(streamUrl: String, stationName: String) {
        val url = streamUrl.trim()
        if (url.isEmpty()) { _status.value = RecordingStatus.Error("Пустая ссылка на радиопоток"); return }
        stop()

        val name = stationName.ifBlank { "Радиопоток" }
        val safe = name.replace(Regex("[^\\p{L}\\p{N}_-]+"), "_").take(32)
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())

        job = scope.launch {
            var file: File? = null
            var written = 0L
            val t0 = System.currentTimeMillis()
            try {
                val c = client.newCall(
                    Request.Builder().url(url)
                        .header("User-Agent", "MinimalPlayer/1.0 (Android)")
                        .header("Icy-MetaData", "0")
                        .build()
                )
                call = c
                c.execute().use { resp ->
                    if (!resp.isSuccessful) throw IOException("Ошибка подключения: HTTP ${resp.code}")
                    val f = File(RecordingsScanner.directory(context), "${safe}_$stamp.${extension(resp.header("Content-Type"), url)}")
                    file = f
                    _status.value = RecordingStatus.Recording(name, f.absolutePath, 0L, 0L)
                    val buf = ByteArray(16 * 1024)
                    var lastUi = t0
                    resp.body!!.byteStream().use { input ->
                        FileOutputStream(f).use { out ->
                            while (isActive) {
                                val n = input.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n)
                                written += n
                                val now = System.currentTimeMillis()
                                if (now - lastUi >= 400L) {
                                    lastUi = now
                                    _status.value = RecordingStatus.Recording(name, f.absolutePath, written, now - t0)
                                }
                            }
                            out.flush()
                        }
                    }
                }
                finish(name, file, written, t0)
            } catch (e: Exception) {
                if (!isActive) finish(name, file, written, t0)
                else _status.value = RecordingStatus.Error(e.localizedMessage ?: "Сбой записи потока", file?.absolutePath)
            } finally {
                call = null
            }
        }
    }

    private fun finish(name: String, file: File?, written: Long, t0: Long) {
        _status.value = if (file != null && written > 0L)
            RecordingStatus.Completed(name, file.absolutePath, written, System.currentTimeMillis() - t0)
        else RecordingStatus.Idle
    }

    fun stop() {
        job?.cancel()
        call?.cancel()
        job = null
    }

    fun clearStatus() {
        if (_status.value !is RecordingStatus.Recording) _status.value = RecordingStatus.Idle
    }

    fun release() = stop()

    private fun extension(contentType: String?, url: String): String {
        val ct = contentType?.lowercase().orEmpty()
        val u = url.substringBefore("?").lowercase()
        return when {
            ct.contains("aac") || u.endsWith(".aac") -> "aac"
            ct.contains("ogg") || ct.contains("opus") || u.endsWith(".ogg") || u.endsWith(".opus") -> "ogg"
            ct.contains("mp4") || u.endsWith(".m4a") -> "m4a"
            else -> "mp3"
        }
    }
}

data class RecordedRadioFile(val file: File, val name: String, val sizeBytes: Long, val lastModifiedEpochMs: Long) {
    val uri: Uri get() = Uri.fromFile(file)
}

object RecordingsScanner {
    fun directory(context: Context): File {
        val base = context.getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: context.filesDir
        return File(base, "RadioRecordings").apply { mkdirs() }
    }

    suspend fun load(context: Context): List<RecordedRadioFile> = withContext(Dispatchers.IO) {
        directory(context).listFiles().orEmpty()
            .filter { it.isFile && it.length() > 0L }
            .sortedByDescending { it.lastModified() }
            .map { RecordedRadioFile(it, it.name, it.length(), it.lastModified()) }
    }

    suspend fun delete(rec: RecordedRadioFile): Boolean = withContext(Dispatchers.IO) {
        runCatching { rec.file.delete() }.getOrDefault(false)
    }
}

fun Player.playRecordedRadio(rec: RecordedRadioFile) {
    setMediaItem(
        MediaItem.Builder()
            .setUri(rec.uri)
            .setMediaMetadata(
                MediaMetadata.Builder().setTitle(rec.name.substringBeforeLast(".")).setArtist("Запись радио").build()
            )
            .build()
    )
    prepare()
    play()
}

object MediaStoreAudioExporter {
    suspend fun exportToMusic(context: Context, source: File, subFolder: String = "RadioRecordings"): Result<Uri> =
        withContext(Dispatchers.IO) {
            if (!source.isFile || source.length() <= 0L) {
                return@withContext Result.failure(IOException("Файл записи не найден или пуст"))
            }
            val resolver = context.contentResolver
            val mime = when (source.extension.lowercase()) {
                "aac" -> "audio/aac"
                "m4a" -> "audio/mp4"
                "ogg" -> "audio/ogg"
                "opus" -> "audio/opus"
                "wav" -> "audio/wav"
                else -> "audio/mpeg"
            }
            val values = ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME, source.name.replace(Regex("""[\\/:*?"<>|]+"""), "_"))
                put(MediaStore.Audio.Media.TITLE, source.nameWithoutExtension)
                put(MediaStore.Audio.Media.MIME_TYPE, mime)
                put(MediaStore.Audio.Media.IS_MUSIC, 1)
                put(MediaStore.Audio.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MUSIC}/${subFolder.trim('/')}")
                put(MediaStore.Audio.Media.IS_PENDING, 1)
            }
            var uri: Uri? = null
            try {
                uri = resolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
                    ?: throw IOException("Не удалось создать запись в MediaStore")
                val out = resolver.openOutputStream(uri, "w") ?: throw IOException("Не удалось открыть поток записи")
                var copied = 0L
                out.use { o -> FileInputStream(source).use { copied = it.copyTo(o) } }
                if (copied <= 0L) throw IOException("Скопировано 0 байт")
                resolver.update(uri, ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }, null, null)
                Result.success(uri)
            } catch (e: Exception) {
                uri?.let { runCatching { resolver.delete(it, null, null) } }
                Result.failure(e)
            }
        }
}
