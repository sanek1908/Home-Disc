package com.example.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.preferences.SmbConnectionConfig
import com.example.ui.viewmodel.ConnectionViewModel

@Composable
fun ConnectionScreen(
    viewModel: ConnectionViewModel, editing: Boolean, granted: Boolean, denied: Boolean,
    onBack: () -> Unit, onConnect: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val c = state.draft
    val focus = LocalFocusManager.current
    var details by rememberSaveable { mutableStateOf(false) }
    var reveal by remember { mutableStateOf(false) }
    val scroll = rememberScrollState()
    val height = androidx.compose.ui.platform.LocalWindowInfo.current.containerSize.height
    val compact = with(androidx.compose.ui.platform.LocalDensity.current) { height.toDp() < 670.dp }
    fun submit() {
        focus.clearFocus()
        reveal = false
        if (!state.checking) onConnect()
    }
    LaunchedEffect(state.error) {
        if (state.error != null) scroll.animateScrollTo(scroll.maxValue)
    }

    Column(
        Modifier.widthIn(max = 510.dp).fillMaxSize().imePadding().verticalScroll(scroll)
            .padding(start = 22.dp, end = 22.dp, bottom = 28.dp, top = 8.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (editing) IconButton(onClick = onBack, enabled = !state.checking) {
                Icon(Icons.Outlined.Close, "Закрыть без изменений")
            }
            Text("Home Disc", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
            HelpButton()
        }
        if (!editing && !details && !compact) {
            HomeArt(Modifier.width(172.dp).align(Alignment.CenterHorizontally))
        }
        Text(if (editing) "Мой компьютер" else if (compact) "Подключите ПК" else "Подключите компьютер",
            style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        if (!editing) Hint("Включите ПК и подключите телефон к домашнему Wi-Fi. Укажите адрес ПК и логин через карандаш.")
        Block {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                LeadingIcon(Icons.Outlined.Computer, accent = true)
                Column(Modifier.weight(1f)) {
                    Text(c.shareName.ifBlank { "Общая папка" }, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Hint("${c.username}  ·  ${c.host}")
                }
                IconButton(onClick = { details = !details }, enabled = !state.checking,
                    modifier = Modifier.testTag("edit_computer")) {
                    Icon(if (details) Icons.Outlined.ExpandLess else Icons.Outlined.Edit,
                        if (details) "Свернуть" else "Изменить параметры")
                }
            }
            if (details) {
                @Composable fun field(value: String, label: String, tag: String, edit: (String) -> Unit) {
                    OutlinedTextField(value, edit, label = { Text(label) }, singleLine = true,
                        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Next),
                        enabled = !state.checking, shape = MaterialTheme.shapes.small,
                        modifier = Modifier.fillMaxWidth().testTag(tag))
                }
                field(c.host, "Адрес ПК", "smb_host_input", viewModel::editHost)
                field(c.shareName, "Общая папка", "smb_share_input") { viewModel.edit(c.copy(shareName = it)) }
                field(c.username, "Пользователь", "smb_username_input") { viewModel.edit(c.copy(username = it)) }
                field(c.domain, "Имя ПК или домен", "smb_domain_input") { viewModel.edit(c.copy(domain = it)) }
                TextButton(onClick = { viewModel.edit(SmbConnectionConfig.home); viewModel.password("") }, enabled = !state.checking) {
                    Text("Вернуть домашние параметры")
                }
                if (editing && c.storageId != state.saved.storageId) Hint("Для другого подключения будет отдельная очередь. Папки телефона понадобится выбрать заново.")
            }
        }
        OutlinedTextField(
            value = state.password, onValueChange = viewModel::password,
            label = { Text(if (state.canReuse) "Пароль сохранён" else "Пароль Windows") },
            leadingIcon = { Icon(Icons.Outlined.Lock, null) },
            trailingIcon = {
                IconButton(onClick = { reveal = !reveal }) {
                    Icon(if (reveal) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                        if (reveal) "Скрыть пароль" else "Показать пароль")
                }
            },
            visualTransformation = if (reveal) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { submit() }),
            singleLine = true, enabled = !state.checking,
            shape = MaterialTheme.shapes.medium,
            supportingText = {
                Text(if (state.canReuse) "Оставьте пустым, чтобы использовать сохранённый пароль."
                    else "Пароль пользователя ${c.username}. PIN компьютера не подойдёт.")
            },
            modifier = Modifier.fillMaxWidth().testTag("smb_password_input")
        )
        if (!granted) Hint(if (denied) "Откройте разрешения Home Disc, дайте доступ к локальной сети и вернитесь сюда."
            else "Android попросит доступ к локальной сети, чтобы найти папку на ПК.")
        state.error?.let { error ->
            Surface(color = MaterialTheme.colorScheme.errorContainer, shape = MaterialTheme.shapes.medium) {
                Text(error, Modifier.fillMaxWidth().padding(16.dp).testTag("connection_error"), style = MaterialTheme.typography.bodyMedium)
            }
        }
        MainButton(
            when {
                state.checking -> "Проверяем папку…"
                !granted && denied -> "Открыть разрешения"
                editing -> "Проверить и сохранить"
                else -> "Подключить"
            },
            Icons.Outlined.Link, "connect", !state.checking, ::submit
        )
        if (state.checking) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (!details) TextButton(onClick = { details = true }, modifier = Modifier.align(Alignment.CenterHorizontally), enabled = !state.checking) {
            Text("Изменить адрес или логин")
        }
    }
}
