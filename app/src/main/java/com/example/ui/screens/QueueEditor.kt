package com.example.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.data.local.*
import com.example.ui.util.Formatters
import com.example.ui.viewmodel.SyncViewModel
import kotlinx.coroutines.*

@Composable
fun QueueEditor(vm: SyncViewModel, key: String, running: Boolean, close: () -> Unit) {
    var waiting by remember { mutableStateOf(false) }
    var before by remember { mutableStateOf<List<QueueEntry>?>(null) }
    var rows by remember { mutableStateOf(emptyList<QueueEntry>()) }
    var selected by remember { mutableStateOf(emptySet<Long>()) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    var discard by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val list = rememberLazyListState()
    fun dismiss() {
        if (!saving) {
            if (before != null && rows != before) discard = true else close()
        }
    }
    fun toggle(id: Long) { selected = if (id in selected) selected - id else selected + id }
    fun move(top: Boolean) {
        val (marked, rest) = rows.partition { it.id in selected }
        rows = if (top) marked + rest else rest + marked
        selected = emptySet()
        scope.launch { list.scrollToItem(if (top) 0 else rows.lastIndex.coerceAtLeast(0)) }
    }
    fun save() {
        if (saving) return
        val original = before ?: return
        saving = true
        scope.launch {
            try {
                vm.saveOrder(key, original, rows.map { it.id })
                close()
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = true }
            finally { saving = false }
        }
    }
    LaunchedEffect(running) {
        if (!running && before == null) {
            try {
                rows = vm.queueEntries(key)
                before = rows
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = true }
        }
    }
    if (error) {
        AlertDialog(onDismissRequest = close, title = { Text("Проверьте очередь") },
            text = { Text("Не удалось применить изменения. Очередь могла обновиться. Откройте её заново.") },
            confirmButton = { TextButton(onClick = close) { Text("Закрыть") } })
        return
    }
    if (running && !saving) {
        AlertDialog(onDismissRequest = close, title = { Text("Идёт отправка") },
            text = { Text(if (waiting) "Завершаем текущий файл…" else "Закончить текущий файл и остановить отправку для редактирования?") },
            confirmButton = { TextButton(enabled = !waiting, onClick = { waiting = true; vm.stop() }) { Text("Остановить и изменить") } },
            dismissButton = { TextButton(onClick = close) { Text("Закрыть") } })
        return
    }
    Dialog(onDismissRequest = ::dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding().widthIn(max = 680.dp).padding(horizontal = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = ::dismiss, enabled = !saving) { Icon(Icons.Outlined.Close, "Закрыть редактор") }
                    Text("Очередь · ${rows.size}", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = { if (before?.size == rows.size) save() else confirm = true },
                        enabled = before != null && before != rows && !saving, modifier = Modifier.testTag("save_queue")) {
                        Text("Сохранить")
                    }
                }
                if (before == null || saving) LinearProgressIndicator(Modifier.fillMaxWidth())
                Hint("Стрелки меняют порядок. Отметьте файлы для группового действия. Ошибки можно повторить отдельно.")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(enabled = rows.isNotEmpty() && !saving, onClick = {
                        selected = if (selected.size == rows.size) emptySet() else rows.map { it.id }.toSet()
                    }) { Text(if (selected.isNotEmpty() && selected.size == rows.size) "Снять выбор" else "Выбрать все") }
                    Spacer(Modifier.weight(1f))
                    Text("Выбрано: ${selected.size}")
                }
                if (selected.isNotEmpty() && !saving) {
                    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        TextButton(onClick = { move(true) }) { Text("В начало") }
                        TextButton(onClick = { move(false) }) { Text("В конец") }
                        TextButton(onClick = {
                            rows = rows.filterNot { it.id in selected }
                            selected = emptySet()
                        }) { Text("Убрать", color = MaterialTheme.colorScheme.error) }
                    }
                }
                HorizontalDivider()
                LazyColumn(Modifier.weight(1f), state = list) {
                    if (rows.isEmpty() && before != null) item {
                        Text(if (before!!.isEmpty()) "Очередь пуста" else "Сохраните, чтобы очистить очередь.", Modifier.padding(20.dp))
                    }
                    itemsIndexed(rows, key = { _, row -> row.id }) { i, row ->
                        fun shift(offset: Int) {
                            val index = rows.indexOf(row)
                            if (index >= 0 && index + offset in rows.indices) {
                                rows = rows.toMutableList().apply { add(index + offset, removeAt(index)) }
                            }
                        }
                        Row(Modifier.fillMaxWidth().heightIn(min = 68.dp).clickable(enabled = !saving) { toggle(row.id) },
                            verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(row.id in selected, onCheckedChange = null, modifier = Modifier.padding(horizontal = 10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(row.fileName, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Hint("${i + 1} · ${Formatters.formatBytes(row.sizeBytes)}" +
                                    if (row.status == SyncStatus.FAILED) " · Ошибка" else "")
                            }
                            IconButton(enabled = i > 0 && !saving, onClick = { shift(-1) }) {
                                Icon(Icons.Outlined.KeyboardArrowUp, "Выше · ${row.fileName}")
                            }
                            IconButton(enabled = i < rows.lastIndex && !saving, onClick = { shift(1) }) {
                                Icon(Icons.Outlined.KeyboardArrowDown, "Ниже · ${row.fileName}")
                            }
                        }
                    }
                }
                TextButton(enabled = before != null && !saving && rows != before, onClick = {
                    rows = before.orEmpty(); selected = emptySet()
                }) { Text("Сбросить изменения") }
            }
        }
    }
    if (confirm || discard) AlertDialog(
        onDismissRequest = { confirm = false; discard = false },
        title = { Text(if (discard) "Выйти без сохранения?" else "Убрать из очереди: ${before.orEmpty().size - rows.size}?") },
        text = { Text(if (discard) "Изменения порядка и выбора будут отменены."
            else "Оригиналы и копии на ПК останутся. Файлы из автопапок пропускаются до изменения или ручного выбора.") },
        confirmButton = { TextButton(onClick = { if (discard) close() else { confirm = false; save() } }) {
            Text(if (discard) "Выйти" else "Сохранить")
        } },
        dismissButton = { TextButton(onClick = { discard = false; confirm = false }) { Text("Отмена") } }
    )
}
