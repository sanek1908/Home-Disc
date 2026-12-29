package com.example.worker

import android.app.*
import android.content.*
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.HomeDiscApplication
import com.example.MainActivity
import com.example.domain.SyncRuntimeProgress
import kotlinx.coroutines.*

class UploadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val app get() = (application as HomeDiscApplication).container
    private val manager get() = getSystemService(NotificationManager::class.java)
    private var wakeLock: android.os.PowerManager.WakeLock? = null
    private var active = 0
    private var lastStart = 0
    private var observer: Job? = null

    companion object {
        private const val CHANNEL = "active_upload"
        private const val ID = 210
        fun start(context: Context, key: String, scan: Boolean, files: List<Uri> = emptyList(),
                  automatic: Boolean = false): Boolean {
            val intent = Intent(context, UploadService::class.java)
                .putExtra("key", key).putExtra("scan", scan).putExtra("automatic", automatic)
            if (files.isNotEmpty()) {
                intent.clipData = ClipData.newRawUri("media", files.first()).apply {
                    files.drop(1).forEach { addItem(ClipData.Item(it)) }
                }
                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            return try { ContextCompat.startForegroundService(context, intent) != null }
            catch (_: RuntimeException) { false }
        }
    }

    override fun onBind(intent: Intent?) = null

    private fun notification(p: SyncRuntimeProgress): Notification {
        val open = PendingIntent.getActivity(this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val percent = (100 * p.overallFraction).toInt()
        val title = if (p.totalCount > 0) "Отправка на ПК · $percent %" else "Отправка на ПК"
        val detail = if (p.totalCount > 0) "Файл ${p.processedCount + 1} из ${p.totalCount}"
            else "Подготовка файлов…"
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle(title).setContentText(detail).setContentIntent(open)
            .setOnlyAlertOnce(true).setOngoing(true).setSilent(true)
            .setProgress(100, percent, p.totalCount == 0)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStart = startId
        if (Build.VERSION.SDK_INT >= 26)
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "Отправка на ПК", NotificationManager.IMPORTANCE_LOW))
        try {
            ServiceCompat.startForeground(this, ID, notification(app.syncEngine.progress.value),
                if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0)
        } catch (_: RuntimeException) {
            app.syncEngine.reportFailure("Android приостановил фоновую передачу. Откройте приложение и повторите выбор.")
            stopSelf()
            return START_NOT_STICKY
        }
        if (observer == null) observer = scope.launch {
            var last = 0L
            app.syncEngine.progress.collect { p ->
                val now = android.os.SystemClock.elapsedRealtime()
                if (p.isRunning && now - last >= 750 && manager.areNotificationsEnabled()) {
                    last = now
                    updateNotification(p)
                }
            }
        }
        if (active == 0) {
            val power = getSystemService(android.os.PowerManager::class.java)
            wakeLock = power.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "HomeDisc:Upload").apply {
                setReferenceCounted(false)
                acquire(6L * 60 * 60 * 1000)
            }
        }
        active++
        scope.launch {
            try {
                val key = intent?.getStringExtra("key") ?: return@launch
                val files = intent.clipData?.let { clip ->
                    (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri }
                }.orEmpty()
                val result = app.syncEngine.syncPendingPhotos(intent.getBooleanExtra("scan", false),
                    files, intent.getBooleanExtra("automatic", false), key)
                if (result.retryLater) app.workScheduler.enqueueImmediateSync(app.settingsRepository.getSyncSettings())
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { app.syncEngine.reportFailure("Не удалось обновить очередь. Повторите отправку.") }
            finally {
                active--
                if (active == 0) {
                    releasePower()
                    stopSelfResult(lastStart)
                }
            }
        }
        return START_NOT_STICKY
    }

    @Suppress("MissingPermission")
    private fun updateNotification(p: SyncRuntimeProgress) {
        try { manager.notify(ID, notification(p)) } catch (_: SecurityException) { }
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        scope.cancel()
        stopSelf()
    }

    private fun releasePower() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    override fun onDestroy() {
        releasePower()
        scope.cancel()
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
}
