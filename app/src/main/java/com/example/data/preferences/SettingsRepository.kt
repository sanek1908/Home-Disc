package com.example.data.preferences

import android.content.Context
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import com.example.data.security.KeystoreSecretManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal val Context.homeDiscDataStore by preferencesDataStore(name = "home_disc_settings")

data class SmbConnectionConfig(
    val host: String = "",
    val shareName: String = "Photos",
    val username: String = "photoapp",
    val domain: String = "",
    val destinationSubfolder: String = "",
    val hasSavedPassword: Boolean = false,
    val serverGuid: String = ""
) {
    val isConfigured: Boolean
        get() = host.isNotBlank() && shareName.isNotBlank() && username.isNotBlank() && hasSavedPassword

    val uncDisplayPath: String
        get() = listOf("\\\\$host", shareName, destinationSubfolder).filter { it.isNotBlank() }.joinToString("\\")

    fun sameLogin(other: SmbConnectionConfig): Boolean =
        host.trim().equals(other.host.trim(), true) && username.trim().equals(other.username.trim(), true) &&
            domain.trim().equals(other.domain.trim(), true)

    val storageId: String
        get() = listOf(host, shareName, destinationSubfolder, domain, username)
            .joinToString("|") { "${it.trim().length}:${it.trim().lowercase()}" }

    // Only the non-secret defaults of this personal build. Never override an existing profile.
    companion object {
        val home = SmbConnectionConfig(host = "192.168.1.25", domain = "HOME-PC")
    }
}

// Intentionally not a data class: do not include credentials in a generated toString.
class Login(val config: SmbConnectionConfig, val password: String)

data class SyncSettings(
    val wifiOnly: Boolean = true,
    val chargingOnly: Boolean = false,
    val intervalMinutes: Int = 60,
    val automatic: Boolean = true
)

class SettingsRepository(context: Context, private val secretManager: KeystoreSecretManager) {
    private val store = context.applicationContext.homeDiscDataStore

    private object Keys {
        val HOST = stringPreferencesKey("smb_host")
        val SHARE = stringPreferencesKey("smb_share_name")
        val USER = stringPreferencesKey("smb_username")
        val DOMAIN = stringPreferencesKey("smb_domain")
        val SECRET = stringPreferencesKey("smb_password_enc")
        val DEST = stringPreferencesKey("smb_dest_subfolder")
        val GUID = stringPreferencesKey("smb_server_guid")
        val WIFI = booleanPreferencesKey("sync_wifi_only")
        val CHARGING = booleanPreferencesKey("sync_charging_only")
        val INTERVAL = intPreferencesKey("sync_interval_minutes")
        val AUTOMATIC = booleanPreferencesKey("sync_automatic")
    }

    private fun config(p: Preferences) = SmbConnectionConfig(
        host = p[Keys.HOST].orEmpty(),
        shareName = p[Keys.SHARE] ?: "Photos",
        username = p[Keys.USER] ?: "photoapp",
        domain = p[Keys.DOMAIN].orEmpty(),
        destinationSubfolder = p[Keys.DEST].orEmpty(),
        hasSavedPassword = !p[Keys.SECRET].isNullOrBlank(),
        serverGuid = p[Keys.GUID].orEmpty()
    )

    val connectionConfigFlow = store.data.map(::config).distinctUntilChanged()
    val syncSettingsFlow = store.data.map { p ->
        SyncSettings(
            wifiOnly = p[Keys.WIFI] ?: true,
            chargingOnly = p[Keys.CHARGING] ?: false,
            intervalMinutes = (p[Keys.INTERVAL] ?: 60).coerceIn(15, 1440),
            automatic = p[Keys.AUTOMATIC] ?: true
        )
    }.distinctUntilChanged()

    suspend fun getConnectionConfig() = connectionConfigFlow.first()
    suspend fun getSyncSettings() = syncSettingsFlow.first()

    // One DataStore snapshot prevents a saved password being paired with a different host.
    suspend fun login(): Login = withContext(Dispatchers.IO) {
        val p = store.data.first()
        Login(config(p), secretManager.decrypt(p[Keys.SECRET].orEmpty()))
    }

    suspend fun saveChecked(login: Login, guid: String) = withContext(Dispatchers.IO) {
        require(login.password.isNotEmpty() && guid.isNotBlank())
        val encrypted = secretManager.encrypt(login.password)
        val c = login.config
        store.edit {
            it[Keys.HOST] = c.host.trim()
            it[Keys.SHARE] = c.shareName.trim()
            it[Keys.USER] = c.username.trim()
            it[Keys.DOMAIN] = c.domain.trim()
            it[Keys.SECRET] = encrypted
            it[Keys.GUID] = guid
            it[Keys.DEST] = c.destinationSubfolder
        }
        Unit
    }

    suspend fun updateDestinationSubfolder(subfolder: String) {
        store.edit { it[Keys.DEST] = subfolder.trim() }
    }

    suspend fun updateWifiOnly(enabled: Boolean) { store.edit { it[Keys.WIFI] = enabled } }
    suspend fun updateChargingOnly(enabled: Boolean) { store.edit { it[Keys.CHARGING] = enabled } }
    suspend fun updateAutomatic(enabled: Boolean) { store.edit { it[Keys.AUTOMATIC] = enabled } }
    suspend fun updateIntervalMinutes(minutes: Int) {
        store.edit { it[Keys.INTERVAL] = minutes.coerceIn(15, 1440) }
    }

    internal suspend fun pendingParts(scope: String): Set<String> =
        store.data.first()[stringSetPreferencesKey("parts_" + scope)].orEmpty()

    internal suspend fun trackPart(scope: String, path: String, add: Boolean) {
        val key = stringSetPreferencesKey("parts_" + scope)
        store.edit { prefs ->
            val old = prefs[key].orEmpty()
            val next = if (add) old + path else old - path
            if (next.isEmpty()) prefs.remove(key) else prefs[key] = next
        }
    }

    suspend fun exportSafeConfigJson(): String {
        val c = getConnectionConfig()
        val s = getSyncSettings()
        return JSONObject().put("app", "Home Disc").put("host", c.host).put("shareName", c.shareName)
            .put("username", c.username).put("domain", c.domain).put("destinationSubfolder", c.destinationSubfolder)
            .put("wifiOnly", s.wifiOnly).put("chargingOnly", s.chargingOnly).put("automatic", s.automatic)
            .put("intervalMinutes", s.intervalMinutes).toString(2)
    }
}
