package com.example.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.BuildConfig
import com.example.ui.util.Formatters
import com.example.ui.viewmodel.SettingsViewModel

@Suppress("DEPRECATION")
@Composable
fun SettingsScreen(viewModel: SettingsViewModel, onComputer: () -> Unit, onShowSnackbar: (String) -> Unit) {
    val s by viewModel.uiState.collectAsStateWithLifecycle()
    val prefs = s.syncSettings
    val clip = LocalClipboardManager.current
    var extra by rememberSaveable { mutableStateOf(false) }
    var schedule by rememberSaveable { mutableStateOf(false) }
    var removing by remember { mutableStateOf<String?>(null) }
    var adding by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) viewModel.onAlbumFolderSelected(uri)
    }
    LaunchedEffect(Unit) { viewModel.refreshCacheSize() }
    LaunchedEffect(s.noticeMessage) { s.noticeMessage?.let { onShowSnackbar(it); viewModel.clearNotice() } }
    LazyColumn(Modifier.widthIn(max = 680.dp).fillMaxSize().testTag("settings_page"),
        contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 8.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item("header") { PageTitle("Настройки") { HelpButton() } }
        item("albums") {
            Block {
                Text("Автоотправка", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Hint("Выберите папку камеры. Фото и видео из неё и подпапок будут копироваться на ПК. Оригиналы останутся на телефоне.")
                s.watchedFolders.forEach { folder ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        LeadingIcon(Icons.Outlined.Folder, accent = true)
                        Column(Modifier.weight(1f)) {
                            Text(folder.displayName, style = MaterialTheme.typography.titleMedium)
                            val scan = folder.lastScannedAtMillis
                            when {
                                scan == null -> Hint("Ожидает проверки")
                                scan < 0 -> Text("Нет доступа. Выберите папку заново.", color = MaterialTheme.colorScheme.error)
                                else -> Hint("Проверено ${Formatters.formatDateTime(scan)}")
                            }
                        }
                        IconButton(onClick = { removing = folder.treeUri }) {
                            Icon(Icons.Outlined.LinkOff, "Отключить папку ${folder.displayName}")
                        }
                    }
                }
                MainButton("Добавить папку", Icons.Outlined.CreateNewFolder, "add_album_folder_button", s.connectionConfig.isConfigured) {
                    adding = true
                }
                Toggle("Фоновая отправка", "Проверять папки и очередь автоматически", prefs.automatic,
                    "auto_switch", viewModel::setAutomatic)
                if (prefs.automatic) {
                    Row(Modifier.fillMaxWidth().testTag("schedule").clickable { schedule = !schedule }.heightIn(min = 48.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Icon(Icons.Outlined.Schedule, null)
                        Column(Modifier.weight(1f)) {
                            Text("Расписание", style = MaterialTheme.typography.titleMedium)
                            Hint("Интервал — " + Formatters.formatInterval(prefs.intervalMinutes) +
                                if (prefs.chargingOnly) " · при зарядке" else "")
                        }
                        Icon(if (schedule) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null)
                    }
                    if (schedule) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(15, 30, 60, 360, 720, 1440).forEach { m ->
                                FilterChip(selected = prefs.intervalMinutes == m, onClick = { viewModel.setIntervalMinutes(m) },
                                    label = { Text(Formatters.formatInterval(m)) }, modifier = Modifier.testTag("interval_chip_$m"))
                            }
                        }
                        Hint("Android может отложить проверку для экономии заряда.")
                        Toggle("Только при зарядке", "Для фоновой отправки", prefs.chargingOnly,
                            "charging_only_switch", viewModel::setChargingOnly)
                    }
                }
            }
        }
        item("connection") {
            Block {
                Row(Modifier.fillMaxWidth().clickable(onClick = onComputer).heightIn(min = 60.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    LeadingIcon(Icons.Outlined.Computer)
                    Column(Modifier.weight(1f)) {
                        Text("Мой компьютер", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Hint(s.connectionConfig.uncDisplayPath)
                    }
                    Icon(Icons.Outlined.Edit, "Изменить подключение")
                }
                HorizontalDivider()
                Toggle("Только по Wi-Fi", "Не использовать мобильную сеть для доступа к ПК", prefs.wifiOnly,
                    "wifi_only_switch", viewModel::setWifiOnly)
            }
        }
        item("space") {
            Block {
                Text("Память телефона", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Hint("Кэш галереи занимает ${Formatters.formatBytes(s.cacheSizeBytes)}. Очистка не затронет файлы на ПК и сохранённые фотографии.")
                OutlinedButton(onClick = viewModel::clearThumbnailCache, modifier = Modifier.testTag("clear_cache_button")) {
                    Text("Очистить кэш")
                }
            }
        }
        item("extra") {
            Block {
                Row(Modifier.fillMaxWidth().clickable { extra = !extra }.heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text("Дополнительно", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    Icon(if (extra) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null)
                }
                if (extra) {
                    Hint("Оставьте поле пустым, чтобы «Фото» и «Видео» были в корне общей папки. При смене пути очередь и список альбомов будут отдельными.")
                    OutlinedTextField(s.destinationDraft, viewModel::onDestinationDraftChanged,
                        label = { Text("Подпапка на ПК") }, singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("destination_subfolder_input"),
                        isError = s.destinationError != null, shape = MaterialTheme.shapes.small)
                    s.destinationError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    FilledTonalButton(onClick = viewModel::saveDestinationSubfolder,
                        enabled = s.destinationDraft != s.connectionConfig.destinationSubfolder) { Text("Сохранить путь") }
                    TextButton(onClick = { viewModel.exportSafeConfig { clip.setText(AnnotatedString(it)) } }) {
                        Text("Скопировать настройки без пароля")
                    }
                }
            }
        }
        item("about") { Hint("Home Disc  ${BuildConfig.VERSION_NAME}  ·  Файлы хранятся на вашем ПК") }
    }
    if (adding) AlertDialog(
        onDismissRequest = { adding = false },
        title = { Text("Выберите папку камеры") },
        text = { Text("Обычно это DCIM → Camera. В очередь попадут все фото и видео из выбранной папки и подпапок, включая старые. Для одного снимка используйте «Отправку».") },
        confirmButton = {
            TextButton(onClick = {
                adding = false
                val camera = if (android.os.Build.VERSION.SDK_INT >= 26) android.provider.DocumentsContract.buildDocumentUri(
                    "com.android.externalstorage.documents", "primary:DCIM/Camera") else null
                try { picker.launch(camera) }
                catch (_: android.content.ActivityNotFoundException) {
                    onShowSnackbar("На телефоне нет системного выбора папки. Используйте «Выбрать фото и видео».")
                }
            }) { Text("Выбрать папку") }
        },
        dismissButton = { TextButton(onClick = { adding = false }) { Text("Отмена") } }
    )
    removing?.let { uri ->
        AlertDialog(
            onDismissRequest = { removing = null }, title = { Text("Отключить папку?") },
            text = { Text("Автоотправка из этой папки остановится после текущего файла. Копии на диске и оригиналы на телефоне останутся.") },
            confirmButton = { TextButton(onClick = { viewModel.removeWatchedFolder(uri); removing = null }) { Text("Отключить") } },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("Отмена") } }
        )
    }
}

@Composable
private fun Toggle(title: String, hint: String, value: Boolean, tag: String, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 58.dp).testTag(tag).toggleable(value, role = Role.Switch, onValueChange = change),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Hint(hint)
        }
        Switch(value, onCheckedChange = null)
    }
}
