package com.example.ui.viewmodel

import android.net.Uri
import androidx.lifecycle.*
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.lifecycle.viewmodel.initializer
import com.example.AppContainer
import com.example.data.local.*
import com.example.data.preferences.SmbConnectionConfig
import com.example.data.smb.NetworkStatus
import com.example.domain.SyncRuntimeProgress
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

enum class QueueFilter(val label: String) { ALL("Все"), PENDING("В очереди"), SYNCED("На диске"), FAILED("Ошибки") }

data class SyncScreenUiState(
    val photos: List<SyncedPhotoEntity> = emptyList(),
    val filter: QueueFilter = QueueFilter.ALL,
    val counts: QueueTotals = QueueTotals(),
    val more: Boolean = false,
    val watchedFoldersCount: Int = 0,
    val runtimeProgress: SyncRuntimeProgress = SyncRuntimeProgress(),
    val connectionConfig: SmbConnectionConfig = SmbConnectionConfig(),
    val networkStatus: NetworkStatus = NetworkStatus(),
    val automatic: Boolean = true,
    val wifiOnly: Boolean = true,
    val noticeMessage: String? = null
)

@OptIn(ExperimentalCoroutinesApi::class)
class SyncViewModel(private val app: AppContainer) : ViewModel() {
    private val dao = app.dao
    private val engine = app.syncEngine
    private val repo = app.settingsRepository
    private val filter = MutableStateFlow(QueueFilter.ALL to 60)
    private val notice = MutableStateFlow<String?>(null)
    private val profile = repo.connectionConfigFlow
    private val pending = profile.flatMapLatest { dao.observeCounts(it.storageId) }
    val badge = pending.map { it.pending + it.failed }.distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(3000), 0)

    private val history = profile.flatMapLatest { config ->
        val key = config.storageId
        combine(
            filter.flatMapLatest { (selected, limit) ->
                dao.observePhotos(key, selected.name, limit + 1)
                    .map { rows -> Triple(selected, rows.take(limit), rows.size > limit) }
            },
            dao.observeCounts(key),
            dao.observeWatchedFolders(key)
        ) { (selected, rows, more), counts, folders ->
            SyncScreenUiState(rows, selected, counts, more, folders.size, connectionConfig = config)
        }
    }

    val uiState = combine(history, engine.progress, app.networkMonitor.observeStatus(),
        repo.syncSettingsFlow, notice) { page, progress, network, prefs, message ->
        page.copy(runtimeProgress = progress, networkStatus = network, noticeMessage = message,
            automatic = prefs.automatic, wifiOnly = prefs.wifiOnly)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(3000), SyncScreenUiState())

    fun setFilter(selected: QueueFilter) { filter.value = selected to 60 }
    fun more() { filter.update { it.first to it.second + 60 } }
    fun clearNotice() { notice.value = null }
    fun stop() = engine.stopAfterFile()
    fun clearSummary() = engine.clearSummary()

    private fun send(picked: List<Uri> = emptyList(), scan: Boolean = false) {
        val key = uiState.value.connectionConfig.storageId
        viewModelScope.launch {
            try {
                if (picked.isNotEmpty()) {
                    setFilter(QueueFilter.ALL)
                    if (engine.progress.value.isRunning) notice.value = "Выбранные файлы отправятся после текущей серии."
                }
                if (com.example.worker.UploadService.start(app.application, key, scan, picked)) return@launch
                notice.value = "Фоновый режим недоступен. Оставьте приложение открытым."
                val result = engine.syncPendingPhotos(scan, picked, expectedKey = key)
                if (result.retryLater) app.workScheduler.enqueueImmediateSync(repo.getSyncSettings())
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { notice.value = "Не удалось обновить очередь. Повторите отправку." }
        }
    }
    fun onPhotosPicked(uris: List<Uri>) {
        val picked = uris.distinct()
        if (picked.size > 50) {
            notice.value = "За один раз можно выбрать до 50 файлов. Для большого альбома добавьте папку в настройках."
        } else if (picked.isNotEmpty()) send(picked)
    }
    fun startSyncNow() = send(scan = true)
    fun retryFailed() {
        viewModelScope.launch {
            dao.resetFailures(uiState.value.connectionConfig.storageId)
            setFilter(QueueFilter.ALL)
            send()
        }
    }
    fun retrySingle(id: Long) {
        viewModelScope.launch {
            dao.resetSingleToPending(id)
            setFilter(QueueFilter.ALL)
            send()
        }
    }
    suspend fun queueEntries(key: String) = dao.entries(key)
    suspend fun saveOrder(key: String, before: List<QueueEntry>, order: List<Long>) {
        engine.editQueue(key, before, order)
        setFilter(if (order.isEmpty()) QueueFilter.ALL else QueueFilter.PENDING)
        notice.value = "Очередь сохранена. Осталось файлов: ${order.size}"
    }

    fun removePhoto(id: Long) {
        viewModelScope.launch { engine.removeQueuedFile(uiState.value.connectionConfig.storageId, id) }
    }
    fun clearCompleted() {
        viewModelScope.launch {
            dao.hideCompleted(uiState.value.connectionConfig.storageId)
            setFilter(QueueFilter.ALL)
            notice.value = "История скрыта. Файлы остались на диске."
        }
    }
    companion object {
        fun factory(app: AppContainer) = viewModelFactory { initializer { SyncViewModel(app) } }
    }
}
