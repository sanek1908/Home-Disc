package com.example.domain

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.net.toUri
import androidx.documentfile.provider.DocumentFile
import com.example.data.local.*
import com.example.data.preferences.SettingsRepository
import com.example.data.security.SmbSecurityValidator
import com.example.data.smb.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.FileNotFoundException

data class SyncRuntimeProgress(
    val isRunning: Boolean = false,
    val currentFileName: String = "",
    val processedCount: Int = 0,
    val totalCount: Int = 0,
    val currentFileFraction: Float = 0f,
    val speedBytesPerSec: Long = 0L,
    val lastSummary: String = "",
    val problem: Boolean = false
) {
    val overallFraction: Float
        get() = if (totalCount <= 0) 0f
        else ((processedCount + currentFileFraction) / totalCount.toFloat()).coerceIn(0f, 1f)
}

data class SyncBatchResult(val retryLater: Boolean = false, val message: String = "")

class PhotoSyncEngine(
    private val context: Context,
    private val dao: HomeDiscDao,
    private val settingsRepository: SettingsRepository,
    private val smbGateway: SmbClientGateway,
    private val metadataExtractor: PhotoMetadataExtractor,
    private val networkMonitor: NetworkStatusMonitor
) {
    private val mutex = Mutex()
    private val _progress = MutableStateFlow(SyncRuntimeProgress())
    val progress = _progress.asStateFlow()
    @Volatile private var stopRequested = false

    @Volatile private var automaticBatch = false

    fun stopBackgroundAfterFile() { if (automaticBatch) stopAfterFile() }

    fun stopAfterFile() {
        if (_progress.value.isRunning) {
            stopRequested = true
            _progress.value = _progress.value.copy(lastSummary = "Остановка после текущего файла…")
        }
    }

    fun reportFailure(message: String) {
        if (!_progress.value.isRunning) _progress.value = SyncRuntimeProgress(lastSummary = message, problem = true)
    }

    fun clearSummary() {
        if (!_progress.value.isRunning) _progress.value = SyncRuntimeProgress()
    }

    private suspend fun queue(
        key: String, files: List<LocalPhotoMetadata>, album: String = ""
    ): Int {
        if (files.isEmpty()) return 0
        val known = dao.findSources(key, files.map { it.uri }).associateBy { it.sourceUri }
        val inserts = mutableListOf<SyncedPhotoEntity>()
        var count = 0
        for (meta in files.distinctBy { it.uri }) {
            val old = known[meta.uri]
            if (old != null && album.isNotEmpty() && old.sizeBytes == meta.sizeBytes &&
                old.fileName == meta.fileName && (meta.lastModifiedMillis <= 0 || old.lastModifiedMillis == meta.lastModifiedMillis)
            ) continue
            val invalid = SmbSecurityValidator.validatePhotoFile(meta.fileName, meta.sizeBytes)
                as? SmbSecurityValidator.ValidationResult.Invalid
            val row = SyncedPhotoEntity(
                id = old?.id ?: 0L, storageKey = key, albumUri = album, sourceUri = meta.uri,
                fileName = meta.fileName, sizeBytes = meta.sizeBytes, lastModifiedMillis = meta.lastModifiedMillis,
                dateTakenMillis = meta.lastModifiedMillis,
                status = if (invalid == null) SyncStatus.PENDING else SyncStatus.FAILED,
                errorMessage = invalid?.message, attemptCount = if (invalid == null) 0 else MAX_SYNC_ATTEMPTS
            )
            if (old == null) inserts.add(row) else {
                // A manual selection is an explicit request to re-check the remote copy.
                dao.updateFile(row)
                count++
            }
        }
        if (inserts.isNotEmpty()) count += dao.addFiles(inserts).count { it > 0L }
        return count
    }

    suspend fun addWatchedFolder(tree: Uri): String = withContext(Dispatchers.IO) {
        val config = settingsRepository.getConnectionConfig()
        require(config.isConfigured)
        val doc = DocumentFile.fromTreeUri(context, tree)
        require(doc != null && doc.canRead() && doc.isDirectory)
        context.contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val name = doc.name?.takeIf { it.isNotBlank() } ?: "Альбом"
        dao.insertWatchedFolder(WatchedFolderEntity(config.storageId, tree.toString(), name))
        name
    }

    suspend fun removeWatchedFolder(tree: String) = withContext(Dispatchers.IO) {
        val key = settingsRepository.getConnectionConfig().storageId
        stopAfterFile()
        mutex.withLock {
            dao.deleteWatchedFolder(key, tree)
            dao.removeAlbumQueue(key, tree)
            if (dao.folderUses(tree) == 0) {
                runCatching { context.contentResolver.releasePersistableUriPermission(
                    tree.toUri(), Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            }
        }
    }

    private suspend fun releaseSelection(row: SyncedPhotoEntity) {
        if (row.albumUri.isNotEmpty() || dao.needsReadPermission(row.sourceUri)) return
        runCatching { context.contentResolver.releasePersistableUriPermission(
            row.sourceUri.toUri(), Intent.FLAG_GRANT_READ_URI_PERMISSION) }
    }

    suspend fun removeQueuedFile(key: String, id: Long) = withContext(Dispatchers.IO) {
        if (!mutex.tryLock()) return@withContext
        try {
            val row = dao.queuedItem(key, id) ?: return@withContext
            if (dao.excludeAlbumItem(key, id) > 0) return@withContext
            dao.deletePhotoById(key, id)
            releaseSelection(row)
        } finally { mutex.unlock() }
    }

    suspend fun editQueue(key: String, before: List<QueueEntry>, order: List<Long>) = withContext(Dispatchers.IO) {
        check(mutex.tryLock())
        try {
            check(settingsRepository.getConnectionConfig().storageId == key)
            val removed = dao.editQueue(key, before, order)
            removed.forEach { releaseSelection(it) }
            clearSummary()
        } finally { mutex.unlock() }
    }

    private suspend fun scan(key: String): Int {
        var unreadable = 0
        for (folder in dao.getWatchedFolders(key)) {
            if (stopRequested) break
            _progress.value = SyncRuntimeProgress(true, lastSummary = "Проверяем «${folder.displayName}»…")
            try {
                metadataExtractor.visitAlbum(folder.treeUri.toUri()) { batch ->
                    if (stopRequested) throw Stopped()
                    queue(key, batch, folder.treeUri)
                }
                dao.updateFolderScanTime(key, folder.treeUri, System.currentTimeMillis())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Stopped) {
                throw e
            } catch (_: Exception) {
                dao.updateFolderScanTime(key, folder.treeUri, -1)
                unreadable++
            }
        }
        return unreadable
    }

    private class Stopped : Exception()

    suspend fun syncPendingPhotos(
        includeFolderScan: Boolean = true,
        picked: List<Uri> = emptyList(),
        background: Boolean = false,
        expectedKey: String? = null
    ): SyncBatchResult = withContext(Dispatchers.IO) {
        mutex.withLock {
            stopRequested = false
            val login = settingsRepository.login()
            val config = login.config
            val key = config.storageId
            val prefs = settingsRepository.getSyncSettings()
            if (background && !prefs.automatic) return@withLock SyncBatchResult()
            fun finish(message: String, problem: Boolean = false, retry: Boolean = false): SyncBatchResult {
                _progress.value = SyncRuntimeProgress(lastSummary = message, problem = problem)
                return SyncBatchResult(retry, message)
            }
            if (!config.isConfigured || (expectedKey != null && key != expectedKey))
                return@withLock finish("Проверьте выбранный компьютер.", true)
            if (login.password.isEmpty()) return@withLock finish("Введите пароль заново в настройках компьютера.", true)
            var unreadable = 0
            var sent = 0
            var same = 0
            var failed = 0
            try {
                automaticBatch = background
                _progress.value = SyncRuntimeProgress(true, lastSummary = "Готовим файлы…")
                dao.adoptLegacy(key)
                if (picked.isNotEmpty()) {
                    val files = picked.distinct().mapNotNull { uri ->
                        currentCoroutineContext().ensureActive()
                        try {
                            val media = metadataExtractor.extractMetadata(uri)
                            runCatching { context.contentResolver.takePersistableUriPermission(
                                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                            media
                        } catch (e: CancellationException) { throw e }
                        catch (_: Exception) { unreadable++; null }
                    }
                    files.chunked(128).forEach { queue(key, it) }
                }
                if (stopRequested) throw Stopped()
                val net = networkMonitor.currentStatus()
                if (!net.isConnected || (prefs.wifiOnly && !net.isWifi))
                    return@withLock finish("Подключитесь к домашнему Wi-Fi. Очередь сохранена.", true, true)
                if (!networkMonitor.hasLocalPermission())
                    return@withLock finish("Разрешите Home Disc доступ к локальной сети.", true)
                if (includeFolderScan) unreadable += scan(key)
                if (stopRequested) throw Stopped()
                val lastId = dao.lastId(key)
                val total = dao.queueSize(key, lastId, MAX_SYNC_ATTEMPTS)
                if (total == 0) {
                    return@withLock if (unreadable > 0) finish("Нет доступа к части файлов. Выберите их заново.", true)
                        else if (picked.isNotEmpty()) finish("Проверьте формат и размер выбранных файлов.", true)
                        else finish("Новых файлов для отправки нет.")
                }
                _progress.value = SyncRuntimeProgress(true, totalCount = total, lastSummary = "Подключаемся к компьютеру…")
                smbGateway.withDisk(login) { disk, guid ->
                    smbGateway.recoverUploads(disk, config, guid)
                    var cursor = 0L
                    var lastRank = 0L
                    while (true) {
                        val page = dao.queuePage(key, cursor, lastId, MAX_SYNC_ATTEMPTS, lastRank)
                        if (page.isEmpty()) break
                        for (row in page) {
                            currentCoroutineContext().ensureActive()
                            if (stopRequested || settingsRepository.getConnectionConfig() != config) throw Stopped()
                            cursor = row.id
                            lastRank = row.queueRank.takeIf { it > 0 } ?: row.id
                            val uri = row.sourceUri.toUri()
                            _progress.value = SyncRuntimeProgress(true, row.fileName, sent + same + failed, total,
                                lastSummary = "Проверяем файл…")
                            val invalid = SmbSecurityValidator.validatePhotoFile(row.fileName, row.sizeBytes)
                                as? SmbSecurityValidator.ValidationResult.Invalid
                            if (invalid != null) {
                                dao.updateFile(row.copy(status = SyncStatus.FAILED, errorMessage = invalid.message,
                                    attemptCount = MAX_SYNC_ATTEMPTS))
                                failed++
                                continue
                            }
                            dao.updateFile(row.copy(status = SyncStatus.UPLOADING, errorMessage = null))
                            try {
                                val hash = metadataExtractor.computeSha256(uri)
                                currentCoroutineContext().ensureActive()
                                val previous = dao.previousPath(key, hash)
                                val result = smbGateway.uploadFileAtomic(
                                    disk, config, guid, row.fileName, row.sizeBytes, hash, previous,
                                    { context.contentResolver.openInputStream(uri) }
                                ) { written, size, speed ->
                                    _progress.value = _progress.value.copy(
                                        currentFileFraction = (written.toDouble() / size).toFloat().coerceIn(0f, 1f),
                                        speedBytesPerSec = speed,
                                        lastSummary = if (stopRequested) "Остановка после этого файла…" else "Отправляем на ПК…"
                                    )
                                }
                                val duplicate = result is SmbUploadOutcome.DuplicateOnServer
                                dao.updateFile(row.copy(
                                    status = if (duplicate) SyncStatus.SKIPPED_DUPLICATE else SyncStatus.SYNCED,
                                    errorMessage = null, sha256Hash = hash, smbRemotePath = result.remotePath,
                                    attemptCount = 0, uploadedAtMillis = System.currentTimeMillis()
                                ))
                                if (duplicate) same++ else sent++
                                releaseSelection(row)
                            } catch (e: CancellationException) {
                                withContext(NonCancellable) { dao.updateFile(row.copy(status = SyncStatus.PENDING)) }
                                throw e
                            } catch (e: Exception) {
                                val local = e is SecurityException || e is FileNotFoundException || e is TransferProblem
                                val reason = if (e is FileNotFoundException) "Оригинал недоступен. Выберите файл заново."
                                    else smbGateway.mapSmbError(e, config.host, config.shareName)
                                dao.updateFile(row.copy(status = SyncStatus.FAILED, errorMessage = reason,
                                    attemptCount = if (local) MAX_SYNC_ATTEMPTS else row.attemptCount + 1))
                                failed++
                                if (!local) throw e
                            }
                        }
                    }
                }
                finish(buildList {
                    add("Отправлено: $sent")
                    if (same > 0) add("уже на диске: $same")
                    if (failed > 0) add("ошибок: $failed")
                    if (unreadable > 0) add("недоступно: $unreadable")
                }.joinToString(" · "), failed + unreadable > 0)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Stopped) {
                finish("Отправка остановлена. Остальные файлы в очереди.")
            } catch (e: Exception) {
                val reason = smbGateway.mapSmbError(e, config.host, config.shareName)
                // Never keep retrying rejected credentials in the background.
                val status = generateSequence<Throwable>(e) { it.cause }.take(8)
                    .filterIsInstance<com.hierynomus.mssmb2.SMBApiException>().firstOrNull()?.statusCode
                if (status != null && (status and 0xFFFFFFFFL) in setOf(0xC000006DL, 0xC0000072L, 0xC0000071L, 0xC0000234L)) {
                    settingsRepository.updateAutomatic(false)
                    return@withLock finish("$reason. Фоновая отправка приостановлена. Проверьте пароль в настройках.", true)
                }
                finish(reason, true, e !is DifferentComputer && e !is LocalAccessRequired &&
                    e !is com.hierynomus.mssmb2.SMBApiException && e !is IllegalArgumentException)
            } finally {
                automaticBatch = false
                if (_progress.value.isRunning) _progress.value = SyncRuntimeProgress(lastSummary = "Очередь сохранена.")
            }
        }
    }
}
