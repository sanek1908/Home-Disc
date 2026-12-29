package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import com.example.data.security.SmbSecurityValidator
import com.example.data.smb.*
import com.example.ui.util.Formatters
import com.example.ui.viewmodel.*
import java.io.File

@Composable
fun GalleryScreen(viewModel: GalleryViewModel, onComputer: () -> Unit, onSend: () -> Unit, onNotice: (String) -> Unit) {
    val s by viewModel.uiState.collectAsStateWithLifecycle()
    DisposableEffect(viewModel) {
        viewModel.refresh()
        onDispose { viewModel.leave() }
    }
    BackHandler(enabled = s.path.isNotEmpty() && s.photo == null) { viewModel.up() }
    LaunchedEffect(s.notice, s.photo) {
        if (s.photo == null) s.notice?.let { onNotice(it); viewModel.clearNotice() }
    }
    Column(Modifier.widthIn(max = 1024.dp).fillMaxSize().padding(horizontal = 16.dp).padding(top = 8.dp)) {
        PageTitle("Галерея") {
            if (s.path.isNotEmpty()) IconButton(onClick = viewModel::root) {
                Icon(Icons.Outlined.FolderOpen, "Все папки на ПК")
            }
            IconButton(onClick = viewModel::refresh, enabled = !s.loading, modifier = Modifier.testTag("gallery_refresh_button")) {
                Icon(Icons.Outlined.Refresh, "Обновить")
            }
        }
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            listOf("Фото", "Видео").forEach { name ->
                val selected = s.path == listOf(name)
                val scheme = MaterialTheme.colorScheme
                Surface(
                    onClick = { viewModel.category(name) },
                    color = if (selected) scheme.primary else scheme.surfaceContainerHigh,
                    shape = MaterialTheme.shapes.medium, modifier = Modifier.weight(1f).testTag("folder_tile_$name")
                ) {
                    Row(Modifier.padding(12.dp).heightIn(min = 28.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center) {
                        Icon(if (name == "Фото") Icons.Outlined.PhotoLibrary else Icons.Outlined.Movie, null)
                        Spacer(Modifier.width(8.dp))
                        Text(name, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
        val others = if (s.path.isEmpty()) s.directories.filterNot { it.name == "Фото" || it.name == "Видео" } else s.directories
        when {
            s.loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            s.error != null -> Column(Modifier.verticalScroll(rememberScrollState()).padding(top = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Block {
                    Text("Галерея недоступна", style = MaterialTheme.typography.titleLarge)
                    Hint(s.error!!)
                    MainButton("Повторить", Icons.Outlined.Refresh, "retry_gallery", onClick = viewModel::refresh)
                    TextButton(onClick = onComputer) { Text("Проверить подключение") }
                }
            }
            else -> key(s.path) {
                LazyVerticalGrid(GridCells.Adaptive(104.dp), verticalArrangement = Arrangement.spacedBy(6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.heightIn(min = 42.dp)) {
                            if (s.path.isNotEmpty()) IconButton(onClick = { viewModel.up() }) {
                                Icon(Icons.AutoMirrored.Outlined.ArrowBack, "На уровень выше")
                            }
                            Text(s.path.lastOrNull() ?: "Все папки", Modifier.weight(1f),
                                style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (s.files.isNotEmpty()) Hint("Файлов: ${s.files.size}")
                        }
                    }
                    items(others, key = { it.relativePath }, span = { GridItemSpan(maxLineSpan) }) { dir ->
                        Surface(onClick = { viewModel.openFolder(dir.name) }, shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.surfaceContainerLow) {
                            Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Icon(Icons.Outlined.Folder, null)
                                Text(dir.name, Modifier.weight(1f))
                                Icon(Icons.Outlined.ChevronRight, null)
                            }
                        }
                    }
                    if (s.files.isEmpty() && others.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                        Block {
                            if (s.path.isEmpty()) {
                                Text("Выберите «Фото» или «Видео»", style = MaterialTheme.typography.titleMedium)
                                Hint("Новые файлы будут в этих двух папках.")
                            } else {
                                Text("Здесь пока пусто", style = MaterialTheme.typography.titleMedium)
                                Hint("Отправьте файлы с телефона или обновите список.")
                            }
                            TextButton(onClick = onSend) { Text("К отправке") }
                        }
                    }
                    items(s.files, key = { it.relativePath }, contentType = { "media" }) { file ->
                        MediaTile(file, s.revision, viewModel)
                    }
                }
            }
        }
    }
    s.photo?.let { item ->
        key(item.relativePath) { Viewer(item, s, viewModel) }
    }
}

@Composable
private fun MediaTile(item: SmbRemoteItem, revision: Long, vm: GalleryViewModel) {
    Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(14.dp))
        .background(MaterialTheme.colorScheme.surfaceContainerHigh)
        .clickable(onClickLabel = "Открыть ${item.name}") { vm.open(item) }
        .testTag("gallery_photo_${item.name}"), contentAlignment = Alignment.Center) {
        if (SmbSecurityValidator.isVideo(item.name)) {
            Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Icon(Icons.Outlined.PlayCircle, "Смотреть", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(32.dp))
                Text(item.name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                Text(Formatters.formatBytes(item.sizeBytes), style = MaterialTheme.typography.labelSmall)
            }
        } else {
            var failed by remember(item, revision) { mutableStateOf(false) }
            val thumb by produceState<File?>(null, item, revision) {
                value = vm.thumbnail(item)
                if (value == null) failed = true
            }
            when {
                failed -> Column(Modifier.padding(8.dp)) {
                    Icon(Icons.Outlined.Image, null)
                    Text(item.name, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                thumb != null -> AsyncImage(model = thumb, contentDescription = item.name, contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(), onError = { failed = true })
                else -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            }
        }
    }
}

@Composable
private fun Viewer(item: SmbRemoteItem, s: GalleryUiState, vm: GalleryViewModel) {
    val index = remember(item, s.files) { s.files.indexOf(item) }
    var decodeError by remember { mutableStateOf(false) }
    val message = s.viewerError ?: if (decodeError) "Не удалось открыть этот формат. Можно сохранить файл на телефон." else null
    Dialog(onDismissRequest = vm::closeViewer, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp).heightIn(min = 56.dp),
                verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = vm::closeViewer, modifier = Modifier.testTag("close_viewer_button")) {
                    Icon(Icons.Outlined.Close, "Закрыть", tint = Color.White)
                }
                Column(Modifier.weight(1f)) {
                    Text(item.name, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleSmall)
                    Text(Formatters.formatBytes(item.sizeBytes), color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
                }
                if (s.saving) {
                    Text("${s.savePercent} %", color = Color.White, style = MaterialTheme.typography.labelLarge)
                    IconButton(onClick = vm::cancelSave) {
                        Icon(Icons.Outlined.StopCircle, "Отменить сохранение", tint = Color.White)
                    }
                } else IconButton(onClick = vm::save, modifier = Modifier.testTag("download_original_button")) {
                    Icon(Icons.Outlined.Download, "Сохранить на телефон", tint = Color.White)
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth().clipToBounds(), contentAlignment = Alignment.Center) {
                when {
                    message != null -> Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp)) {
                        Text(message, color = Color.White)
                        Button(onClick = { decodeError = false; vm.open(item) }) { Text("Повторить") }
                    }
                    s.movie != null -> MoviePlayer(item, s.movie) { decodeError = true }
                    s.original != null -> {
                        var scale by remember { mutableFloatStateOf(1f) }
                        var pan by remember { mutableStateOf(Offset.Zero) }
                        AsyncImage(model = s.original, contentDescription = item.name, contentScale = ContentScale.Fit,
                            onError = { decodeError = true }, modifier = Modifier.fillMaxSize()
                                .pointerInput(Unit) {
                                    detectTapGestures(onDoubleTap = {
                                        scale = if (scale > 1f) 1f else 2f
                                        pan = Offset.Zero
                                    })
                                }
                                .pointerInput(Unit) {
                                    detectTransformGestures { _, delta, zoom, _ ->
                                        scale = (scale * zoom).coerceIn(1f, 5f)
                                        val x = size.width * (scale - 1f) / 2f
                                        val y = size.height * (scale - 1f) / 2f
                                        pan = Offset((pan.x + delta.x).coerceIn(-x, x), (pan.y + delta.y).coerceIn(-y, y))
                                    }
                                }.graphicsLayer {
                                    scaleX = scale; scaleY = scale; translationX = pan.x; translationY = pan.y
                                })
                    }
                    s.fraction > 0f -> CircularProgressIndicator(progress = { s.fraction }, color = Color.White)
                    else -> CircularProgressIndicator(color = Color.White)
                }
            }
            s.notice?.let {
                Text(it, color = Color.White, modifier = Modifier.padding(horizontal = 16.dp))
                LaunchedEffect(it) { kotlinx.coroutines.delay(3500); vm.clearNotice() }
            }
            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { vm.step(-1) }, enabled = index > 0) {
                    Icon(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, "Предыдущий файл", tint = if (index > 0) Color.White else Color.Gray)
                }
                Text("${index + 1} из ${s.files.size}", color = Color.White)
                IconButton(onClick = { vm.step(1) }, enabled = index < s.files.lastIndex) {
                    Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, "Следующий файл",
                        tint = if (index < s.files.lastIndex) Color.White else Color.Gray)
                }
            }
        }
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
private fun MoviePlayer(item: SmbRemoteItem, movie: RemoteMovie, failed: () -> Unit) {
    val context = LocalContext.current
    val player = remember(movie) {
        ExoPlayer.Builder(context).build().apply {
            addListener(object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) { failed() }
            })
            val source = ProgressiveMediaSource.Factory { MovieSource(movie) }
                .createMediaSource(MediaItem.fromUri(android.net.Uri.Builder().scheme("homedisc")
                    .authority("local").appendPath(item.name).build()))
            setMediaSource(source)
            prepare()
            playWhenReady = true
        }
    }
    DisposableEffect(player) { onDispose { player.release() } }
    LifecycleResumeEffect(player) { onPauseOrDispose { player.pause() } }
    AndroidView(factory = { ctx ->
        PlayerView(ctx).apply {
            setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
            setShowNextButton(false)
            setShowPreviousButton(false)
            this.player = player
        }
    }, onRelease = { it.player = null }, modifier = Modifier.fillMaxSize())
}
