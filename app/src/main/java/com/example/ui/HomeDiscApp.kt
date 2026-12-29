package com.example.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.net.toUri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.AppContainer
import com.example.data.smb.NetworkStatusMonitor
import com.example.ui.screens.*
import com.example.ui.util.Formatters
import com.example.ui.viewmodel.*
import kotlinx.coroutines.launch

enum class HomeDiscTab(val title: String, val icon: ImageVector) {
    SEND("Отправка", Icons.Outlined.CloudUpload),
    GALLERY("Галерея", Icons.Outlined.PhotoLibrary),
    SETTINGS("Настройки", Icons.Outlined.Settings)
}

@Composable
fun HomeDiscApp(container: AppContainer, shared: List<Uri> = emptyList(), consumeShare: () -> Unit = {}) {
    val connect: ConnectionViewModel = viewModel(factory = ConnectionViewModel.factory(container))
    val connection by connect.uiState.collectAsStateWithLifecycle()
    if (!connection.ready) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        return
    }
    var tab by rememberSaveable { mutableStateOf(HomeDiscTab.SEND) }
    var editing by rememberSaveable { mutableStateOf(false) }
    val host = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val notify: (String) -> Unit = remember {
        { message -> scope.launch {
            host.currentSnackbarData?.dismiss()
            host.showSnackbar(message)
        } }
    }
    val monitor = container.networkMonitor
    val context = LocalContext.current
    val transfer by container.syncEngine.progress.collectAsStateWithLifecycle()
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(transfer.isRunning) {
        if (transfer.isRunning && android.os.Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            val prefs = context.getSharedPreferences("upload_ui", android.content.Context.MODE_PRIVATE)
            if (!prefs.getBoolean("asked", false)) {
                prefs.edit().putBoolean("asked", true).apply()
                notifications.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }
    var granted by remember { mutableStateOf(monitor.hasLocalPermission()) }
    var denied by rememberSaveable { mutableStateOf(false) }
    var pendingConnect by rememberSaveable { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) {
        granted = monitor.hasLocalPermission()
        if (granted) denied = false
        onPauseOrDispose { }
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        granted = allowed
        denied = !allowed
        if (allowed && pendingConnect) connect.connect()
        pendingConnect = false
    }
    fun requestAccess() {
        if (denied) {
            context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri()))
        } else launcher.launch(NetworkStatusMonitor.LOCAL_PERMISSION)
    }

    val configured = connection.saved.isConfigured
    val showLogin = !configured || editing
    LaunchedEffect(connection.checked) {
        if (connection.checked) {
            editing = false
            tab = HomeDiscTab.SEND
            notify("Компьютер подключён" + (connection.freeBytes?.let { " · свободно ${Formatters.formatBytes(it)}" } ?: ""))
            connect.consumeSuccess()
            container.syncEngine.clearSummary()
        }
    }
    fun editComputer() {
        connect.reset()
        editing = true
    }
    fun cancelEdit() {
        if (!connection.checking) {
            connect.reset()
            editing = false
        }
    }
    BackHandler(enabled = editing || (!showLogin && tab != HomeDiscTab.SEND)) {
        if (editing) cancelEdit() else tab = HomeDiscTab.SEND
    }

    LaunchedEffect(shared) { if (shared.isNotEmpty()) tab = HomeDiscTab.SEND }
    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = { SnackbarHost(host) },
        bottomBar = {
            if (!showLogin) {
                val sync: SyncViewModel = viewModel(factory = SyncViewModel.factory(container))
                val count by sync.badge.collectAsStateWithLifecycle()
                NavigationBar(containerColor = MaterialTheme.colorScheme.surface, tonalElevation = 0.dp) {
                    HomeDiscTab.entries.forEach { dest ->
                        NavigationBarItem(
                            selected = tab == dest,
                            onClick = { tab = dest },
                            icon = {
                                BadgedBox(badge = {
                                    if (dest == HomeDiscTab.SEND && count > 0) {
                                        Badge { Text(if (count > 99) "99+" else "$count") }
                                    }
                                }) { Icon(dest.icon, null) }
                            },
                            label = { Text(dest.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            modifier = Modifier.testTag("tab_${dest.name}")
                        )
                    }
                }
            }
        }
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding), contentAlignment = Alignment.TopCenter) {
            if (showLogin) {
                ConnectionScreen(connect, configured, granted, denied, ::cancelEdit) {
                    if (monitor.hasLocalPermission()) connect.connect()
                    else {
                        pendingConnect = true
                        requestAccess()
                    }
                }
            } else if (!granted && tab != HomeDiscTab.SETTINGS) {
                PermissionScreen(denied, ::requestAccess)
            } else when (tab) {
                HomeDiscTab.SEND -> SyncScreen(
                    viewModel(factory = SyncViewModel.factory(container)),
                    onComputer = ::editComputer,
                    onSettings = { tab = HomeDiscTab.SETTINGS },
                    onGallery = { tab = HomeDiscTab.GALLERY },
                    onNotice = notify, shared = shared, consumeShare = consumeShare
                )
                HomeDiscTab.GALLERY -> GalleryScreen(
                    viewModel(factory = GalleryViewModel.factory(container)),
                    onComputer = ::editComputer, onSend = { tab = HomeDiscTab.SEND }, onNotice = notify
                )
                HomeDiscTab.SETTINGS -> SettingsScreen(
                    viewModel(factory = SettingsViewModel.factory(container)),
                    onComputer = ::editComputer, onShowSnackbar = notify
                )
            }
        }
    }
}
