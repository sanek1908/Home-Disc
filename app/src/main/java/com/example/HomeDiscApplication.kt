package com.example

import android.app.Application
import com.example.data.local.HomeDiscDatabase
import com.example.data.preferences.SettingsRepository
import com.example.data.security.KeystoreSecretManager
import com.example.data.smb.LocalEndpoint
import com.example.data.smb.NetworkStatusMonitor
import com.example.data.smb.SmbClientGateway
import com.example.domain.PhotoMetadataExtractor
import com.example.domain.PhotoSyncEngine
import com.example.domain.ThumbnailCacheManager
import com.example.worker.SyncWorkScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.*
import com.example.data.local.MAX_SYNC_ATTEMPTS

class AppContainer(val application: Application) {
    val database: HomeDiscDatabase = HomeDiscDatabase.getInstance(application)
    val dao = database.dao()
    val secretManager = KeystoreSecretManager()
    val settingsRepository = SettingsRepository(application, secretManager)
    val networkMonitor = NetworkStatusMonitor(application)
    val smbGateway = SmbClientGateway(LocalEndpoint(networkMonitor), settingsRepository)
    val metadataExtractor = PhotoMetadataExtractor(application)
    val thumbnailCacheManager = ThumbnailCacheManager(application, smbGateway)
    val syncEngine = PhotoSyncEngine(
        context = application,
        dao = dao,
        settingsRepository = settingsRepository,
        smbGateway = smbGateway,
        metadataExtractor = metadataExtractor,
        networkMonitor = networkMonitor
    )
    val workScheduler = SyncWorkScheduler(application)
}

class HomeDiscApplication : Application(), androidx.work.Configuration.Provider {
    override val workManagerConfiguration: androidx.work.Configuration
        get() = androidx.work.Configuration.Builder().build()
    lateinit var container: AppContainer
        private set

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        appScope.launch {
            val repo = container.settingsRepository
            repo.connectionConfigFlow.collectLatest { config ->
                if (!config.isConfigured) return@collectLatest
                container.dao.adoptLegacy(config.storageId)
                combine(
                    container.dao.needsWorker(config.storageId, MAX_SYNC_ATTEMPTS).distinctUntilChanged(),
                    repo.syncSettingsFlow
                ) { needed, settings -> settings.copy(automatic = needed && settings.automatic) }
                    .distinctUntilChanged()
                    .collect { container.workScheduler.schedulePeriodicSync(it) }
            }
        }
    }
}
