package com.example.ui.viewmodel

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.AppContainer
import com.example.data.local.HomeDiscDao
import com.example.data.local.WatchedFolderEntity
import com.example.data.preferences.SettingsRepository
import com.example.data.preferences.SmbConnectionConfig
import com.example.data.preferences.SyncSettings
import com.example.data.security.SmbSecurityValidator
import com.example.domain.PhotoSyncEngine
import com.example.domain.ThumbnailCacheManager
import com.example.worker.SyncWorkScheduler
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class SettingsUiState(
    val syncSettings: SyncSettings = SyncSettings(),
    val connectionConfig: SmbConnectionConfig = SmbConnectionConfig(),
    val watchedFolders: List<WatchedFolderEntity> = emptyList(),
    val destinationDraft: String = "",
    val destinationError: String? = null,
    val cacheSizeBytes: Long = 0L,
    val noticeMessage: String? = null
)

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class SettingsViewModel(private val application: android.app.Application,
    private val settingsRepository: SettingsRepository,
    private val dao: HomeDiscDao,
    private val syncEngine: PhotoSyncEngine,
    private val thumbnailCacheManager: ThumbnailCacheManager,
    private val workScheduler: SyncWorkScheduler
) : ViewModel() {

    private val _destinationDraft = MutableStateFlow("")
    private val _destinationError = MutableStateFlow<String?>(null)
    private val _cacheSizeBytes = MutableStateFlow(0L)
    private val _notice = MutableStateFlow<String?>(null)
    private var draftInitialized = false

    val uiState: StateFlow<SettingsUiState> = combine(
        settingsRepository.syncSettingsFlow,
        settingsRepository.connectionConfigFlow,
        settingsRepository.connectionConfigFlow.flatMapLatest { dao.observeWatchedFolders(it.storageId) },
        combine(_destinationDraft, _destinationError, _cacheSizeBytes, _notice) { d, e, c, n ->
            DraftMeta(d, e, c, n)
        }
    ) { sync, conn, folders, meta ->
        if (!draftInitialized) {
            draftInitialized = true
            _destinationDraft.value = conn.destinationSubfolder
        }
        SettingsUiState(
            syncSettings = sync,
            connectionConfig = conn,
            watchedFolders = folders,
            destinationDraft = meta.draft,
            destinationError = meta.error,
            cacheSizeBytes = meta.cacheBytes,
            noticeMessage = meta.notice
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = SettingsUiState()
    )

    private data class DraftMeta(
        val draft: String,
        val error: String?,
        val cacheBytes: Long,
        val notice: String?
    )

    fun refreshCacheSize() {
        viewModelScope.launch {
            _cacheSizeBytes.value = thumbnailCacheManager.calculateCacheSizeBytes()
        }
    }

    fun setWifiOnly(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.updateWifiOnly(enabled)
        }
    }

    fun setChargingOnly(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.updateChargingOnly(enabled)
        }
    }

    fun setIntervalMinutes(minutes: Int) {
        viewModelScope.launch {
            settingsRepository.updateIntervalMinutes(minutes)
            _notice.value = "Интервал фоновой проверки обновлен"
        }
    }

    fun setAutomatic(enabled: Boolean) {
        viewModelScope.launch {
            if (!enabled) syncEngine.stopBackgroundAfterFile()
            settingsRepository.updateAutomatic(enabled)
            if (enabled && uiState.value.watchedFolders.isNotEmpty())
                workScheduler.enqueueImmediateSync(settingsRepository.getSyncSettings())
            _notice.value = if (enabled) "Фоновая отправка включена" else "Фоновая отправка приостановлена"
        }
    }

    fun onDestinationDraftChanged(value: String) {
        _destinationDraft.value = value
        _destinationError.value = null
    }

    fun saveDestinationSubfolder() {
        val raw = _destinationDraft.value.trim()
        val sanitized = SmbSecurityValidator.sanitizeRelativeSmbPath(raw, allowEmpty = true)
        if (sanitized == null) {
            _destinationError.value = "Запрещены «..», начальные слэши и спецсимволы Windows"
            return
        }
        viewModelScope.launch {
            settingsRepository.updateDestinationSubfolder(sanitized)
            _destinationDraft.value = sanitized
            _destinationError.value = null
            _notice.value = if (sanitized.isEmpty()) {
                "Папка назначения: корень ресурса"
            } else {
                "Папка назначения сохранена: $sanitized"
            }
        }
    }

    fun onAlbumFolderSelected(treeUri: Uri) {
        viewModelScope.launch {
            try {
                val name = syncEngine.addWatchedFolder(treeUri)
                val settings = settingsRepository.getSyncSettings()
                if (settings.automatic) {
                    _notice.value = "Папка «$name» подключена. Проверяем файлы…"
                    if (settings.chargingOnly) {
                        workScheduler.enqueueImmediateSync(settings)
                        _notice.value = "Папка «$name» подключена. Отправка при зарядке."
                    } else {
                        if (com.example.worker.UploadService.start(application, uiState.value.connectionConfig.storageId,
                            scan = true, automatic = true)) return@launch
                        val result = syncEngine.syncPendingPhotos(background = true,
                            expectedKey = uiState.value.connectionConfig.storageId)
                        if (result.retryLater) workScheduler.enqueueImmediateSync(settings)
                        _notice.value = result.message
                    }
                } else {
                    _notice.value = "Папка добавлена. Включите фоновую отправку или нажмите «Отправить сейчас»."
                }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { _notice.value = "Нет доступа к папке. Выберите её заново и разрешите чтение." }
        }
    }

    fun removeWatchedFolder(treeUri: String) {
        viewModelScope.launch {
            syncEngine.removeWatchedFolder(treeUri)
            _notice.value = "Папка удалена из автосинхронизации"
        }
    }

    fun clearThumbnailCache() {
        viewModelScope.launch {
            thumbnailCacheManager.clearCache()
            refreshCacheSize()
            _notice.value = "Кэш очищен. Файлы на ПК не изменились."
        }
    }

    fun exportSafeConfig(onExportReady: (String) -> Unit) {
        viewModelScope.launch {
            val json = settingsRepository.exportSafeConfigJson()
            onExportReady(json)
            _notice.value = "Конфигурация (без пароля) скопирована в буфер обмена"
        }
    }

    fun clearNotice() {
        _notice.value = null
    }


    companion object {
        fun factory(container: AppContainer): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return SettingsViewModel(application = container.application,
                        settingsRepository = container.settingsRepository,
                        dao = container.dao,
                        syncEngine = container.syncEngine,
                        thumbnailCacheManager = container.thumbnailCacheManager,
                        workScheduler = container.workScheduler
                    ) as T
                }
            }
    }
}
