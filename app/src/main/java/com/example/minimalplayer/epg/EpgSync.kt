package com.example.minimalplayer.epg

import android.content.Context
import androidx.core.content.edit
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.example.minimalplayer.db.PlayerDatabase
import java.util.concurrent.TimeUnit

class EpgSyncPreferences(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("epg_sync_prefs", Context.MODE_PRIVATE)

    var epgUrl: String
        get() = prefs.getString("epg_url", "").orEmpty()
        set(v) = prefs.edit { putString("epg_url", v.trim()) }

    var lastSyncEpochMs: Long
        get() = prefs.getLong("last_sync", 0L)
        set(v) = prefs.edit { putLong("last_sync", v.coerceAtLeast(0L)) }

    var syncIntervalHours: Int
        get() = prefs.getInt("interval_h", DEFAULT_HOURS).coerceIn(1, 168)
        set(v) = prefs.edit { putInt("interval_h", v.coerceIn(1, 168)) }

    fun isSyncDue(force: Boolean = false, now: Long = System.currentTimeMillis()): Boolean {
        if (force) return true
        if (epgUrl.isBlank()) return false
        val interval = syncIntervalHours * 3_600_000L
        // допуск 10%: система может запустить периодическую задачу чуть раньше срока
        return lastSyncEpochMs <= 0L || now - lastSyncEpochMs >= interval - interval / 10
    }

    companion object { const val DEFAULT_HOURS = 12 }
}

class EpgSyncWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val prefs = EpgSyncPreferences(applicationContext)
        val force = inputData.getBoolean(KEY_FORCE, false)
        val url = inputData.getString(KEY_URL)?.trim().orEmpty().ifEmpty { prefs.epgUrl }
        if (url.isEmpty() || !prefs.isSyncDue(force)) return Result.success()

        val repo = EpgRepository(PlayerDatabase.getInstance(applicationContext).dao())
        val res = repo.refreshFromUrl(url)
        return if (res.isSuccess) {
            prefs.lastSyncEpochMs = System.currentTimeMillis()
            Result.success()
        } else if (runAttemptCount < 3) {
            Result.retry()
        } else {
            Result.failure()
        }
    }

    companion object {
        const val PERIODIC_NAME = "epg_periodic_sync"
        const val ONESHOT_NAME = "epg_oneshot_sync"
        const val KEY_FORCE = "force"
        const val KEY_URL = "url"
    }
}

object EpgSyncScheduler {
    private val net = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    fun schedulePeriodic(context: Context, epgUrl: String, hours: Int) {
        val url = epgUrl.trim()
        val h = hours.coerceIn(1, 168)
        EpgSyncPreferences(context).apply { this.epgUrl = url; syncIntervalHours = h }
        val wm = WorkManager.getInstance(context.applicationContext)
        if (url.isEmpty()) { wm.cancelUniqueWork(EpgSyncWorker.PERIODIC_NAME); return }

        val request = PeriodicWorkRequestBuilder<EpgSyncWorker>((h * 60L).coerceAtLeast(15L), TimeUnit.MINUTES)
            .setConstraints(net)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10L, TimeUnit.MINUTES)
            .setInputData(workDataOf(EpgSyncWorker.KEY_FORCE to false, EpgSyncWorker.KEY_URL to url))
            .build()
        wm.enqueueUniquePeriodicWork(EpgSyncWorker.PERIODIC_NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    fun syncNow(context: Context, epgUrl: String? = null) {
        val prefs = EpgSyncPreferences(context)
        val url = epgUrl?.trim()?.takeIf { it.isNotEmpty() } ?: prefs.epgUrl
        if (url.isEmpty()) return
        prefs.epgUrl = url
        val request = OneTimeWorkRequestBuilder<EpgSyncWorker>()
            .setConstraints(net)
            .setInputData(workDataOf(EpgSyncWorker.KEY_FORCE to true, EpgSyncWorker.KEY_URL to url))
            .build()
        WorkManager.getInstance(context.applicationContext)
            .enqueueUniqueWork(EpgSyncWorker.ONESHOT_NAME, ExistingWorkPolicy.REPLACE, request)
    }

    fun cancelPeriodic(context: Context) {
        WorkManager.getInstance(context.applicationContext).cancelUniqueWork(EpgSyncWorker.PERIODIC_NAME)
    }
}
