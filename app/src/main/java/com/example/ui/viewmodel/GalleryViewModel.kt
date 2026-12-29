package com.example.ui.viewmodel

import androidx.lifecycle.*
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.lifecycle.viewmodel.initializer
import com.example.AppContainer
import com.example.data.preferences.Login
import com.example.data.security.SmbSecurityValidator
import com.example.data.smb.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.io.File

data class GalleryUiState(
    val path: List<String> = emptyList(),
    val loading: Boolean = false,
    val directories: List<SmbRemoteItem> = emptyList(),
    val files: List<SmbRemoteItem> = emptyList(),
    val error: String? = null,
    val photo: SmbRemoteItem? = null,
    val original: File? = null,
    val movie: RemoteMovie? = null,
    val viewerError: String? = null,
    val saving: Boolean = false,
    val savePercent: Int = 0,
    val notice: String? = null,
    val fraction: Float = 0f,
    val revision: Long = 0L
)

class GalleryViewModel(private val app: AppContainer) : ViewModel() {
    private val cache = app.thumbnailCacheManager
    private val gateway = app.smbGateway
    private val state = MutableStateFlow(GalleryUiState())
    val uiState = state.asStateFlow()
    private var directoryJob: Job? = null
    private var viewerJob: Job? = null
    private var saveJob: Job? = null
    private var current: Login? = null
    private var storage: String? = null

    fun refresh() = load(state.value.path)
    fun openFolder(name: String) = load(state.value.path + name)
    fun up() = load(state.value.path.dropLast(1))
    fun root() = load(emptyList())
    fun category(name: String) = load(listOf(name))

    fun leave() {
        directoryJob?.cancel()
        closeViewer()
        current = null
    }

    private fun load(segments: List<String>) {
        directoryJob?.cancel()
        closeViewer()
        state.update { it.copy(loading = true, error = null, path = segments, files = emptyList(), directories = emptyList()) }
        directoryJob = viewModelScope.launch {
            try {
                val login = app.settingsRepository.login()
                if (!login.config.isConfigured || login.password.isBlank())
                    throw TransferProblem("Сначала подключите компьютер в настройках.")
                val path = if (storage == login.config.storageId) segments else listOf("Фото")
                storage = login.config.storageId
                current = login
                state.update { it.copy(path = path) }
                val items = gateway.listDirectory(login, path.joinToString("\\"))
                ensureActive()
                val (folders, files) = withContext(Dispatchers.Default) { items.partition { it.isDirectory } }
                state.update { it.copy(
                    loading = false, revision = it.revision + 1,
                    directories = folders.sortedBy { f -> when (f.name) { "Фото" -> 0; "Видео" -> 1; else -> 2 } },
                    files = files
                ) }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { state.update { it.copy(loading = false, error = friendly(e)) } }
        }
    }

    private fun friendly(e: Exception): String {
        val c = current?.config
        return gateway.mapSmbError(e, c?.host ?: "ПК", c?.shareName ?: "Photos")
    }

    // Scoped to the visible grid cell by produceState. Scrolling cancels stale thumbnail requests.
    suspend fun thumbnail(item: SmbRemoteItem): File? {
        val login = current ?: return null
        return try { cache.getOrFetchThumbnail(login, item) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { null }
    }

    fun open(item: SmbRemoteItem) {
        val login = current ?: return
        viewerJob?.cancel()
        state.update { it.copy(photo = item, original = null, movie = null, fraction = 0f,
            viewerError = null, notice = null) }
        viewerJob = viewModelScope.launch {
            try {
                if (SmbSecurityValidator.isVideo(item.name)) {
                    gateway.stream(login, item) { movie ->
                        ensureActive()
                        state.update { it.copy(movie = movie) }
                    }
                } else {
                    val file = cache.getOrFetchOriginal(login, item) { written ->
                        ensureActive()
                        state.update { it.copy(fraction = (written.toDouble() / item.sizeBytes).toFloat()) }
                    }
                    state.update { it.copy(original = file) }
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { state.update { it.copy(viewerError = friendly(e)) } }
        }
    }

    fun closeViewer() {
        viewerJob?.cancel()
        state.update { it.copy(photo = null, original = null, movie = null, viewerError = null, fraction = 0f) }
    }

    fun step(direction: Int) {
        val s = state.value
        val index = s.files.indexOf(s.photo)
        if (index >= 0) s.files.getOrNull(index + direction)?.let(::open)
    }

    fun save() {
        val item = state.value.photo ?: return
        val login = current ?: return
        if (state.value.saving) return
        state.update { it.copy(saving = true, savePercent = 0, notice = null) }
        saveJob = viewModelScope.launch {
            try {
                val dest = cache.saveOriginalToDeviceGallery(login, item) { bytes ->
                    ensureActive()
                    val percent = (bytes * 100.0 / item.sizeBytes.coerceAtLeast(1)).toInt().coerceIn(0, 100)
                    state.update { it.copy(savePercent = percent) }
                }
                state.update { it.copy(notice = "Сохранено в $dest") }
            } catch (e: CancellationException) {
                state.update { it.copy(notice = "Сохранение отменено") }
                throw e
            } catch (e: Exception) { state.update { it.copy(notice = friendly(e)) } }
            finally { state.update { it.copy(saving = false) } }
        }
    }

    fun cancelSave() { saveJob?.cancel() }

    fun clearNotice() { state.update { it.copy(notice = null) } }

    companion object {
        fun factory(app: AppContainer) = viewModelFactory { initializer { GalleryViewModel(app) } }
    }
}
