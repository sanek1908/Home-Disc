package com.example.ui.viewmodel

import androidx.lifecycle.*
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.lifecycle.viewmodel.initializer
import com.example.AppContainer
import com.example.data.preferences.*
import com.example.data.security.SmbSecurityValidator
import com.example.data.smb.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

data class ConnectionUiState(
    val ready: Boolean = false,
    val saved: SmbConnectionConfig = SmbConnectionConfig(),
    val draft: SmbConnectionConfig = SmbConnectionConfig.home,
    val password: String = "",
    val checking: Boolean = false,
    val error: String? = null,
    val checked: Boolean = false,
    val freeBytes: Long? = null
) {
    val canReuse get() = saved.isConfigured && saved.sameLogin(draft)
    override fun toString() = "ConnectionUiState(ready=$ready, checking=$checking)"
}

class ConnectionViewModel(private val app: AppContainer) : ViewModel() {
    private val repo = app.settingsRepository
    private val state = MutableStateFlow(ConnectionUiState())
    val uiState = state.asStateFlow()

    init {
        viewModelScope.launch {
            repo.connectionConfigFlow.collect { config ->
                state.update { current ->
                    if (!current.ready) ConnectionUiState(true, config,
                        if (config.host.isBlank()) SmbConnectionConfig.home else config)
                    else current.copy(saved = config)
                }
            }
        }
    }

    fun reset() {
        val c = state.value.saved
        state.value = ConnectionUiState(true, c, if (c.host.isBlank()) SmbConnectionConfig.home else c)
    }

    fun edit(c: SmbConnectionConfig) {
        state.update { if (it.checking) it else it.copy(draft = c, error = null) }
    }

    fun editHost(text: String) {
        val parts = text.trim().removePrefix("smb://").trimStart('/','\\').split('/','\\')
        val c = state.value.draft
        edit(if (parts.size == 2 && parts[1].isNotEmpty())
            c.copy(host = parts[0], shareName = parts[1]) else c.copy(host = text))
    }

    fun password(value: String) {
        state.update { if (it.checking) it else it.copy(password = value, error = null) }
    }

    fun connect() {
        val current = state.value
        if (!current.ready || current.checking) return
        val draft = current.draft
        val c = draft.copy(host = draft.host.trim(), username = draft.username.trim(),
            domain = draft.domain.trim(), shareName = draft.shareName.trim(),
            serverGuid = if (current.canReuse && current.password.isEmpty()) current.saved.serverGuid else "")
        state.update { it.copy(checking = true, error = null) }
        viewModelScope.launch {
            try {
                val password = if (current.password.isEmpty() && current.canReuse) {
                    val previous = repo.login()
                    if (c.sameLogin(previous.config)) previous.password else ""
                } else current.password
                val error = listOf(
                    SmbSecurityValidator.validateLanHost(c.host),
                    SmbSecurityValidator.validateShareName(c.shareName),
                    SmbSecurityValidator.validateNonGuestCredentials(c.username, password)
                ).filterIsInstance<SmbSecurityValidator.ValidationResult.Invalid>().firstOrNull()
                if (error != null) {
                    state.update { it.copy(checking = false, error = error.message) }
                    return@launch
                }
                val login = Login(c, password)
                val checked = app.smbGateway.check(login)
                try {
                    repo.saveChecked(login, checked.serverGuid)
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) {
                    state.update { it.copy(checking = false, error = "Папка доступна, но сохранить пароль не удалось. Разблокируйте телефон и повторите.") }
                    return@launch
                }
                val saved = c.copy(serverGuid = checked.serverGuid, hasSavedPassword = true)
                state.value = ConnectionUiState(true, saved, saved, checked = true, freeBytes = checked.freeBytes)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                val message = app.smbGateway.mapSmbError(e, c.host, c.shareName)
                state.update { it.copy(checking = false, error = message) }
            }
        }
    }

    fun consumeSuccess() { state.update { it.copy(checked = false) } }

    companion object {
        fun factory(app: AppContainer) = viewModelFactory { initializer { ConnectionViewModel(app) } }
    }
}
