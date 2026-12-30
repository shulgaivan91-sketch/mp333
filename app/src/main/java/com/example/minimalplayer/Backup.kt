package com.example.minimalplayer

import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import com.example.minimalplayer.db.ChannelEntity
import com.example.minimalplayer.db.PlayerDatabase
import com.example.minimalplayer.db.PlaylistEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Копия избранного, плейлистов, настроек и текстов в одном файле вне приложения.
 *
 * Источники и каналы пишутся в понятном JSON и восстанавливаются через обычные запросы Room,
 * а не подменой файла базы на работающем приложении. Запись идёт через временный файл и строго
 * по очереди, поэтому автокопия не перетирает кнопку «Сохранить копию».
 */
object Backup {
    private const val FORMAT = 2
    private val PREFS = listOf("library_prefs", "app_state", "ui_state", "settings", "subs")
    private const val LEGACY_DB = "media_player.db"
    private const val SOURCES = "sources.json"
    private const val PREFS_ENTRY = "prefs.json"
    private const val MAX_ENTRY_BYTES = 8 * 1024 * 1024
    private const val MAX_TOTAL_BYTES = 64 * 1024 * 1024

    /** Итог восстановления для экрана настроек. */
    data class Summary(val sources: Int, val channels: Int, val prefs: Boolean)

    private val lock = Mutex()
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Сохраняет копию в фоне (вызывается при сворачивании приложения). */
    fun saveAsync(c: Context, uri: Uri, onResult: (Boolean) -> Unit = {}) {
        io.launch { onResult(save(c, uri)) }
    }

    suspend fun save(c: Context, uri: Uri): Boolean = lock.withLock {
        runCatching {
            withContext(Dispatchers.IO) {
                val app = c.applicationContext
                // сначала собираем копию во внутренний временный файл
                val tmp = File(app.cacheDir, "backup.tmp")
                buildZip(app, tmp)
                // и только потом перезаписываем выбранный пользователем файл
                app.contentResolver.openOutputStream(uri, "wt")!!.use { out ->
                    tmp.inputStream().use { it.copyTo(out) }
                }
                tmp.delete()
            }
        }.isSuccess
    }

    private suspend fun buildZip(c: Context, out: File) {
        val dao = PlayerDatabase.getInstance(c).dao()
        val playlists = dao.allPlaylists()
        val channels = dao.allChannels()

        val prefs = JSONObject()
        PREFS.forEach { name ->
            val values = JSONObject()
            c.getSharedPreferences(name, Context.MODE_PRIVATE).all.forEach { (key, v) ->
                val (type, value) = when (v) {
                    is Boolean -> "b" to v
                    is Int -> "i" to v
                    is Long -> "l" to v
                    is Float -> "f" to v.toDouble()
                    is Set<*> -> "set" to JSONArray(v.toList())
                    else -> "s" to v.toString()
                }
                values.put(key, JSONObject().put("t", type).put("v", value))
            }
            prefs.put(name, values)
        }

        val sources = JSONArray()
        for (p in playlists) {
            val list = JSONArray()
            channels.filter { it.playlistId == p.id }.forEach { ch ->
                list.put(
                    JSONObject()
                        .put("name", ch.name)
                        .put("streamUrl", ch.streamUrl)
                        .put("logoUrl", ch.logoUrl)
                        .put("groupName", ch.groupName)
                        .put("tvgId", ch.tvgId)
                        .put("isRadio", ch.isRadio)
                        .put("isFavorite", ch.isFavorite)
                )
            }
            sources.put(
                JSONObject()
                    .put("url", p.url)
                    .put("title", p.title)
                    .put("updatedAt", p.updatedAtEpochMs)
                    .put("channels", list)
            )
        }

        val lyricsDir = File(c.filesDir, "lyrics")
        ZipOutputStream(out.outputStream().buffered()).use { zip ->
            fun add(entry: String, bytes: ByteArray) {
                zip.putNextEntry(ZipEntry(entry))
                zip.write(bytes)
                zip.closeEntry()
            }
            add(
                PREFS_ENTRY,
                JSONObject()
                    .put("format", FORMAT)
                    .put("createdAt", System.currentTimeMillis())
                    .put("prefs", prefs)
                    .toString().toByteArray()
            )
            add(SOURCES, JSONObject().put("sources", sources).toString().toByteArray())
            // тексты песен небольшие; огромные файлы в копию не тащим
            lyricsDir.listFiles()?.filter { it.isFile && it.length() <= 512 * 1024 }?.forEach {
                add("lyrics/${it.name}", it.readBytes())
            }
        }
    }

    suspend fun restore(c: Context, uri: Uri): Boolean = restoreDetailed(c, uri) != null

    /** Восстанавливает копию; null — файл не похож на копию или повреждён. */
    suspend fun restoreDetailed(c: Context, uri: Uri): Summary? = lock.withLock {
        runCatching {
            withContext(Dispatchers.IO) { doRestore(c.applicationContext, uri) }
        }.getOrNull()
    }

    private suspend fun doRestore(c: Context, uri: Uri): Summary? {
        var found = false
        var prefsFound = false
        var sourcesCount = 0
        var channelsCount = 0
        var total = 0L
        openZip(c, uri).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.isDirectory) continue
                val bytes = readLimited(zip, MAX_ENTRY_BYTES)
                total += bytes.size
                require(total <= MAX_TOTAL_BYTES) { "Копия слишком большая" }
                when {
                    entry.name == PREFS_ENTRY -> {
                        applyPrefs(c, JSONObject(String(bytes)))
                        prefsFound = true
                        found = true
                    }
                    entry.name == SOURCES -> {
                        val n = restoreSources(c, JSONObject(String(bytes)))
                        sourcesCount += n.first
                        channelsCount += n.second
                        found = true
                    }
                    // старые копии хранили файл базы: читаем его из временного файла и переносим в Room
                    entry.name == LEGACY_DB -> {
                        val n = restoreLegacyDb(c, bytes)
                        sourcesCount += n.first
                        channelsCount += n.second
                        found = true
                    }
                    entry.name.startsWith("lyrics/") -> {
                        val name = File(entry.name).name
                        if (name.isNotBlank()) {
                            val dir = File(c.filesDir, "lyrics").apply { mkdirs() }
                            File(dir, name).writeBytes(bytes)
                        }
                    }
                }
            }
        }
        require(found) { "Это не файл копии" }
        return Summary(sourcesCount, channelsCount, prefsFound)
    }

    /**
     * Проверяет копию, ничего не меняя: формат, дату, число источников и каналов.
     * Возвращает готовую фразу для экрана настроек.
     */
    suspend fun inspect(c: Context, uri: Uri): String = withContext(Dispatchers.IO) {
        runCatching {
            val app = c.applicationContext
            var createdAt = 0L
            var prefs = false
            var sources = -1
            var channels = 0
            var lyrics = 0
            var legacy = false
            var total = 0L
            openZip(app, uri).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (entry.isDirectory) continue
                    val bytes = readLimited(zip, MAX_ENTRY_BYTES)
                    total += bytes.size
                    require(total <= MAX_TOTAL_BYTES) { "Копия слишком большая" }
                    when {
                        entry.name == PREFS_ENTRY -> {
                            val root = JSONObject(String(bytes))
                            prefs = true
                            createdAt = root.optLong("createdAt", 0L)
                        }
                        entry.name == SOURCES -> {
                            val arr = JSONObject(String(bytes)).optJSONArray("sources") ?: JSONArray()
                            sources = arr.length()
                            for (i in 0 until arr.length()) {
                                channels += arr.getJSONObject(i).optJSONArray("channels")?.length() ?: 0
                            }
                        }
                        entry.name == LEGACY_DB -> legacy = true
                        entry.name.startsWith("lyrics/") -> lyrics++
                    }
                }
            }
            val date = if (createdAt > 0L)
                SimpleDateFormat("d MMMM yyyy, HH:mm", Locale("ru")).format(Date(createdAt)) else ""
            val size = String.format(Locale.US, "%.1f МБ", total / 1024.0 / 1024.0)
            buildString {
                append(if (prefs) "Копия с настройками" else "Копия без настроек")
                if (date.isNotEmpty()) append(", создана ").append(date)
                append(", ").append(size)
                if (sources >= 0) append(". Источников: ").append(sources).append(", каналов: ").append(channels)
                if (legacy) append(". Старый формат: источники внутри базы")
                if (lyrics > 0) append(". Текстов песен: ").append(lyrics)
            }
        }.getOrElse { "Не получилось прочитать файл: ${it.message ?: it.javaClass.simpleName}" }
    }

    private fun openZip(c: Context, uri: Uri): ZipInputStream {
        val stream = c.contentResolver.openInputStream(uri) ?: error("Не удалось открыть файл")
        return ZipInputStream(stream.buffered())
    }

    /** Читает запись целиком, но не больше лимита: защита от «zip-бомбы». */
    private fun readLimited(zip: ZipInputStream, limit: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val chunk = ByteArray(16 * 1024)
        while (true) {
            val n = zip.read(chunk)
            if (n < 0) break
            out.write(chunk, 0, n)
            require(out.size() <= limit) { "Слишком большая запись в копии" }
        }
        return out.toByteArray()
    }

    private fun applyPrefs(c: Context, root: JSONObject) {
        // новый формат: {"format":2,"prefs":{...}}, старый — сразу набор имён
        val all = root.optJSONObject("prefs") ?: root
        PREFS.filter { all.has(it) }.forEach { name ->
            val values = all.getJSONObject(name)
            val edit = c.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear()
            values.keys().forEach { key ->
                val item = values.getJSONObject(key)
                when (item.getString("t")) {
                    "b" -> edit.putBoolean(key, item.getBoolean("v"))
                    "i" -> edit.putInt(key, item.getInt("v"))
                    "l" -> edit.putLong(key, item.getLong("v"))
                    "f" -> edit.putFloat(key, item.getDouble("v").toFloat())
                    "set" -> item.getJSONArray("v").let { a -> edit.putStringSet(key, (0 until a.length()).map { a.getString(it) }.toSet()) }
                    else -> edit.putString(key, item.getString("v"))
                }
            }
            edit.commit()
        }
    }

    private suspend fun restoreSources(c: Context, json: JSONObject): Pair<Int, Int> {
        val arr = json.optJSONArray("sources") ?: JSONArray()
        val sources = ArrayList<PlaylistEntity>()
        val channels = ArrayList<ChannelEntity>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val url = o.optString("url")
            if (url.isBlank()) continue
            val playlistId = sources.size + 1L // временный id, внутри restoreSources заменяется настоящим
            sources += PlaylistEntity(
                id = playlistId,
                url = url,
                title = o.optString("title").ifBlank { url },
                updatedAtEpochMs = o.optLong("updatedAt", System.currentTimeMillis())
            )
            val list = o.optJSONArray("channels") ?: JSONArray()
            for (j in 0 until list.length()) {
                val ch = list.getJSONObject(j)
                val stream = ch.optString("streamUrl")
                if (stream.isBlank()) continue
                channels += ChannelEntity(
                    playlistId = playlistId,
                    name = ch.optString("name").ifBlank { stream },
                    streamUrl = stream,
                    logoUrl = ch.optString("logoUrl").takeIf { it.isNotBlank() && !ch.isNull("logoUrl") },
                    groupName = ch.optString("groupName").takeIf { it.isNotBlank() && !ch.isNull("groupName") },
                    tvgId = ch.optString("tvgId").takeIf { it.isNotBlank() && !ch.isNull("tvgId") },
                    isRadio = ch.optBoolean("isRadio", false),
                    isFavorite = ch.optBoolean("isFavorite", false)
                )
            }
        }
        PlayerDatabase.getInstance(c).dao().restoreSources(sources, channels)
        return sources.size to channels.size
    }

    /** Старые копии (до формата 2) хранили media_player.db: вытаскиваем источники и не трогаем живую базу. */
    private suspend fun restoreLegacyDb(c: Context, bytes: ByteArray): Pair<Int, Int> {
        val tmp = File(c.cacheDir, "legacy_backup.db")
        tmp.writeBytes(bytes)
        try {
            SQLiteDatabase.openDatabase(tmp.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                val playlists = ArrayList<PlaylistEntity>()
                db.rawQuery("SELECT id, url, title, updatedAtEpochMs FROM playlists", null).use { cur ->
                    while (cur.moveToNext()) {
                        playlists += PlaylistEntity(cur.getLong(0), cur.getString(1), cur.getString(2), cur.getLong(3))
                    }
                }
                val channels = ArrayList<ChannelEntity>()
                db.rawQuery(
                    "SELECT id, playlistId, name, streamUrl, logoUrl, groupName, tvgId, isRadio, isFavorite FROM channels", null
                ).use { cur ->
                    while (cur.moveToNext()) {
                        channels += ChannelEntity(
                            id = cur.getLong(0),
                            playlistId = cur.getLong(1),
                            name = cur.getString(2),
                            streamUrl = cur.getString(3),
                            logoUrl = if (cur.isNull(4)) null else cur.getString(4),
                            groupName = if (cur.isNull(5)) null else cur.getString(5),
                            tvgId = if (cur.isNull(6)) null else cur.getString(6),
                            isRadio = cur.getInt(7) != 0,
                            isFavorite = cur.getInt(8) != 0
                        )
                    }
                }
                PlayerDatabase.getInstance(c).dao().restoreSources(playlists, channels)
                return playlists.size to channels.size
            }
        } finally {
            tmp.delete()
        }
    }

    /** Открывает приложение заново, чтобы оно перечитало настройки. Процесс не убиваем. */
    fun restart(c: Context) {
        val intent = c.packageManager.getLaunchIntentForPackage(c.packageName)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK) ?: return
        runCatching { c.startActivity(intent) }
    }

    /** Файл, выбранный пользователем: туда копия пишется при каждом сворачивании. */
    fun target(c: Context): Uri? =
        c.getSharedPreferences("backup", Context.MODE_PRIVATE).getString("uri", null)?.let { Uri.parse(it) }

    fun setTarget(c: Context, uri: Uri) {
        runCatching { c.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
        c.getSharedPreferences("backup", Context.MODE_PRIVATE).edit().putString("uri", uri.toString()).apply()
    }
}
