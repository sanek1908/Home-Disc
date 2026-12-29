package com.example.worker

import android.content.Context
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
import com.example.HomeDiscApplication
import com.example.data.preferences.SyncSettings
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit

class PhotoSyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? HomeDiscApplication ?: return Result.failure()
        return try {
            val container = app.container
            val config = container.settingsRepository.getConnectionConfig()
            if (!config.isConfigured || !container.settingsRepository.getSyncSettings().automatic) return Result.success()
            val result = container.syncEngine.syncPendingPhotos(
                includeFolderScan = true, background = true, expectedKey = config.storageId
            )
            if (result.retryLater && runAttemptCount < 2) Result.retry() else Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            if (runAttemptCount < 3) Result.retry() else Result.failure()
        }
    }
}

class SyncWorkScheduler(private val context: Context) {

    companion object {
        private const val PERIODIC_SYNC_NAME = "home_disc_periodic_photo_sync"
        private const val IMMEDIATE_SYNC_NAME = "home_disc_immediate_photo_sync"
    }

    private fun buildConstraints(settings: SyncSettings): Constraints {
        return Constraints.Builder()
            .setRequiredNetworkType(
                if (settings.wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED
            )
            .setRequiresCharging(settings.chargingOnly)
            .setRequiresBatteryNotLow(true)
            .build()
    }

    fun schedulePeriodicSync(settings: SyncSettings) {
        if (!settings.automatic) {
            val manager = WorkManager.getInstance(context)
            manager.cancelUniqueWork(PERIODIC_SYNC_NAME)
            manager.cancelUniqueWork(IMMEDIATE_SYNC_NAME)
            return
        }
        val intervalMinutes = settings.intervalMinutes.coerceAtLeast(15).toLong()
        val request = PeriodicWorkRequestBuilder<PhotoSyncWorker>(intervalMinutes, TimeUnit.MINUTES)
            .setConstraints(buildConstraints(settings))
            // The folder picker already starts the first scan. Do not start a second worker immediately.
            .setInitialDelay(intervalMinutes, TimeUnit.MINUTES)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 5, TimeUnit.MINUTES)
            .build()

        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            PERIODIC_SYNC_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            request
        )
    }

    fun enqueueImmediateSync(settings: SyncSettings) {
        if (!settings.automatic) return
        val request = OneTimeWorkRequestBuilder<PhotoSyncWorker>()
            .setConstraints(buildConstraints(settings))
            .setInitialDelay(2, TimeUnit.MINUTES)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
            .build()

        WorkManager.getInstance(context).enqueueUniqueWork(
            IMMEDIATE_SYNC_NAME,
            ExistingWorkPolicy.KEEP,
            request
        )
    }
}
