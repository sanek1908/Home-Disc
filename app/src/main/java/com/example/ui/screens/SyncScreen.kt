package com.example.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.local.*
import com.example.data.security.SmbSecurityValidator
import com.example.domain.SyncRuntimeProgress
import com.example.ui.util.Formatters
import com.example.ui.viewmodel.*

@Composable
fun SyncScreen(
    viewModel: SyncViewModel, onComputer: () -> Unit, onSettings: () -> Unit,
    onGallery: () -> Unit, onNotice: (String) -> Unit, shared: List<android.net.Uri>, consumeShare: () -> Unit
) {
    val s by viewModel.uiState.collectAsStateWithLifecycle()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(50)) { uris ->
        viewModel.onPhotosPicked(uris)
    }
    val progress = s.runtimeProgress
    val totals = s.counts
    var editor by androidx.compose.runtime.saveable.rememberSaveable(s.connectionConfig.storageId) { mutableStateOf(false) }
    var hideHistory by remember { mutableStateOf(false) }
    val offline = !s.networkStatus.isConnected || (s.wifiOnly && !s.networkStatus.isWifi)
    LaunchedEffect(s.noticeMessage) { s.noticeMessage?.let { onNotice(it); viewModel.clearNotice() } }

    LazyColumn(
        modifier = Modifier.widthIn(max = 680.dp).fillMaxSize().testTag("send_page"),
        contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 8.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item("header") {
            PageTitle("Отправка") { HelpButton() }
        }
        item("destination") {
            Surface(onClick = onComputer, modifier = Modifier.fillMaxWidth().testTag("my_computer"),
                shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    LeadingIcon(if (offline) Icons.Outlined.WifiOff else Icons.Outlined.Computer, accent = !offline)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(s.connectionConfig.shareName, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Hint(if (offline) "Подключитесь к домашнему Wi-Fi"
                            else "${s.connectionConfig.host}  ·  ${s.connectionConfig.username}")
                    }
                    Icon(Icons.Outlined.ChevronRight, "Открыть настройки компьютера")
                }
            }
        }
        item("pick") {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                MainButton("Выбрать фото и видео", Icons.Outlined.AddPhotoAlternate, "pick_photos_button",
                    s.connectionConfig.isConfigured) {
                    try { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) }
                    catch (_: android.content.ActivityNotFoundException) {
                        onNotice("Откройте галерею телефона и выберите «Поделиться» → Home Disc.")
                    }
                }
                Hint(if (offline) "Выбранные файлы попадут в очередь. Их можно отправить при подключении."
                    else "Отправка начнётся после выбора. Оригиналы останутся на телефоне.")
            }
        }
        if (progress.isRunning) {
            item("running") {
                ProgressPanel(progress, viewModel::stop)
            }
        } else {
            if (progress.lastSummary.isNotEmpty()) item("summary") {
                val color = if (progress.problem) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.tertiaryContainer
                Surface(shape = MaterialTheme.shapes.medium, color = color) {
                    Row(Modifier.fillMaxWidth().padding(start = 16.dp, top = 4.dp, bottom = 4.dp, end = 4.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(progress.lastSummary, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        IconButton(onClick = viewModel::clearSummary) { Icon(Icons.Outlined.Close, "Скрыть сообщение") }
                    }
                }
            }
            if (totals.pending + totals.failed > 0 || s.watchedFoldersCount > 0) item("send") {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (totals.pending > 0 || s.watchedFoldersCount > 0) {
                        OutlinedButton(onClick = viewModel::startSyncNow,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("start_sync_button")) {
                            Icon(Icons.Outlined.Sync, null)
                            Spacer(Modifier.width(8.dp))
                            Text(if (totals.pending > 0) "Отправить сейчас (${totals.pending})" else "Проверить папки и отправить")
                        }
                    }
                    if (totals.failed > 0) TextButton(onClick = viewModel::retryFailed,
                        modifier = Modifier.fillMaxWidth().testTag("retry_failed_button")) {
                        Text("Повторить с ошибками (${totals.failed})", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
        if (totals.pending + totals.failed > 0) item("edit_queue") {
            FilledTonalButton(onClick = { editor = true },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("edit_queue")) {
                Icon(Icons.Outlined.Edit, null)
                Spacer(Modifier.width(10.dp))
                Text("Изменить очередь (${totals.pending + totals.failed})")
            }
        }
        item("links") {
            Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                Column {
                    ListItem(
                        headlineContent = { Text("Автоотправка") },
                        supportingContent = { Text(when {
                            s.watchedFoldersCount == 0 -> "Выберите папку камеры"
                            !s.automatic -> "На паузе"
                            else -> "Подключено папок: ${s.watchedFoldersCount}"
                        }) },
                        leadingContent = { Icon(Icons.Outlined.FolderCopy, null) },
                        trailingContent = { Icon(Icons.Outlined.ChevronRight, null) },
                        colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
                        modifier = Modifier.linkClick("albums", onSettings)
                    )
                    HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
                    ListItem(headlineContent = { Text("Открыть галерею") },
                        leadingContent = { Icon(Icons.Outlined.PhotoLibrary, null) },
                        trailingContent = { Icon(Icons.Outlined.ChevronRight, null) },
                        colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
                        modifier = Modifier.linkClick("open_gallery", onGallery))
                }
            }
        }
        if (totals.pending + totals.synced + totals.failed > 0) {
            item("filters") {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("История", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                        if (totals.synced > 0) IconButton(onClick = { hideHistory = true }) {
                            Icon(Icons.Outlined.VisibilityOff, "Скрыть завершённые")
                        }
                    }
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        QueueFilter.entries.forEach { f ->
                            val n = when (f) {
                                QueueFilter.PENDING -> totals.pending
                                QueueFilter.SYNCED -> totals.synced
                                QueueFilter.FAILED -> totals.failed
                                QueueFilter.ALL -> 0
                            }
                            FilterChip(selected = s.filter == f, onClick = { viewModel.setFilter(f) },
                                label = { Text(f.label + if (n > 0) " $n" else "") })
                        }
                    }
                }
            }
            if (s.photos.isEmpty()) item("none") { Hint("В этой категории пока нет файлов.") }
            items(s.photos, key = { it.id }, contentType = { "file" }) { file ->
                FileRow(file, progress.isRunning, { viewModel.retrySingle(file.id) }, { viewModel.removePhoto(file.id) })
            }
            if (s.more) item("more") {
                TextButton(onClick = viewModel::more, modifier = Modifier.fillMaxWidth()) { Text("Показать ещё") }
            }
        }
    }

    if (shared.isNotEmpty() && s.connectionConfig.isConfigured) {
        val tooMany = shared.size > 50
        AlertDialog(
            onDismissRequest = consumeShare,
            title = { Text(if (tooMany) "Слишком много файлов" else "Отправить на компьютер?") },
            text = { Text(if (tooMany) "Выберите до 50 файлов за один раз. Для большого альбома добавьте папку в настройках."
                else "Выбрано файлов: ${shared.size}. Папка на ПК — ${s.connectionConfig.uncDisplayPath}. Оригиналы останутся на телефоне.") },
            confirmButton = {
                TextButton(onClick = {
                    if (!tooMany) viewModel.onPhotosPicked(shared)
                    consumeShare()
                }, modifier = Modifier.testTag("confirm_share")) { Text(if (tooMany) "Понятно" else "Отправить") }
            },
            dismissButton = { if (!tooMany) TextButton(onClick = consumeShare) { Text("Отмена") } }
        )
    }

    if (editor) QueueEditor(viewModel, s.connectionConfig.storageId, progress.isRunning) { editor = false }

    if (hideHistory) AlertDialog(
        onDismissRequest = { hideHistory = false },
        title = { Text("Скрыть завершённые?") },
        text = { Text("Записи исчезнут из истории. Файлы на компьютере и телефоне останутся на месте.") },
        confirmButton = { TextButton(onClick = { viewModel.clearCompleted(); hideHistory = false }) { Text("Скрыть") } },
        dismissButton = { TextButton(onClick = { hideHistory = false }) { Text("Отмена") } }
    )
}

private fun Modifier.linkClick(tag: String, onClick: () -> Unit) =
    this.testTag(tag).clickable(onClick = onClick)

@Composable
private fun ProgressPanel(p: SyncRuntimeProgress, stop: () -> Unit) {
    Block {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(if (p.totalCount == 0) p.lastSummary else "Файл ${p.processedCount + 1} из ${p.totalCount}",
                    style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                if (p.currentFileName.isNotBlank()) Text(p.currentFileName, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            IconButton(onClick = stop, enabled = !p.lastSummary.startsWith("Остановка")) {
                Icon(Icons.Outlined.StopCircle, if (p.currentFileName.isEmpty()) "Остановить" else "Остановить после файла")
            }
        }
        if (p.totalCount == 0 || p.currentFileName.isEmpty()) LinearProgressIndicator(Modifier.fillMaxWidth())
        else {
            LinearProgressIndicator(progress = { p.overallFraction }, modifier = Modifier.fillMaxWidth())
            Hint(if (p.speedBytesPerSec == 0L || p.lastSummary.startsWith("Остановка")) p.lastSummary
                else "${(p.currentFileFraction * 100).toInt()} %  ·  ${Formatters.formatSpeed(p.speedBytesPerSec)}")
        }
    }
}

@Composable
private fun FileRow(item: SyncedPhotoEntity, busy: Boolean, retry: () -> Unit, remove: () -> Unit) {
    val video = SmbSecurityValidator.isVideo(item.fileName)
    val failed = item.status == SyncStatus.FAILED
    val label = when (item.status) {
        SyncStatus.PENDING -> "В очереди"
        SyncStatus.UPLOADING -> if (busy) "Отправляем" else "В очереди"
        SyncStatus.SYNCED -> "На диске"
        SyncStatus.SKIPPED_DUPLICATE -> "Уже на диске"
        SyncStatus.EXCLUDED -> "Убрано"
        SyncStatus.FAILED -> "Ошибка"
    }
    Row(Modifier.fillMaxWidth().testTag("sync_photo_item_${item.id}"), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        LeadingIcon(if (video) Icons.Outlined.Movie else Icons.Outlined.Image, accent = video)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(item.fileName, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
            Text("${if (video) "Видео" else "Фото"} · ${Formatters.formatBytes(item.sizeBytes)} · $label",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (failed) {
                Text(item.errorMessage ?: "Не удалось отправить", color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall)
                if (!busy) Row {
                    TextButton(onClick = retry) { Text("Повторить") }
                    TextButton(onClick = remove) { Text("Убрать") }
                }
            }
        }
        if (item.status == SyncStatus.SYNCED || item.status == SyncStatus.SKIPPED_DUPLICATE)
            Icon(Icons.Outlined.CheckCircle, "Готово", tint = MaterialTheme.colorScheme.tertiary)
        else if (!busy && !failed) IconButton(onClick = remove) { Icon(Icons.Outlined.Close, "Убрать из очереди") }
    }
}
