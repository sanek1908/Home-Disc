package com.example.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@Composable
fun PageTitle(text: String, actions: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold,
            modifier = Modifier.weight(1f).semantics { heading() })
        actions()
    }
}

@Composable
fun LeadingIcon(icon: ImageVector, modifier: Modifier = Modifier, accent: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    Box(modifier.size(44.dp).background(if (accent) colors.tertiaryContainer else colors.primaryContainer, CircleShape),
        contentAlignment = Alignment.Center) {
        Icon(icon, null, tint = if (accent) colors.onTertiaryContainer else colors.onPrimaryContainer)
    }
}

@Composable
fun Hint(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
fun Block(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
    }
}

@Composable
fun MainButton(text: String, icon: ImageVector, tag: String, enabled: Boolean = true, onClick: () -> Unit) {
    Button(onClick, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag(tag),
        shape = MaterialTheme.shapes.medium, enabled = enabled, contentPadding = PaddingValues(12.dp)) {
        Icon(icon, null)
        Spacer(Modifier.width(10.dp))
        Text(text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun HelpButton() {
    var visible by remember { mutableStateOf(false) }
    IconButton(onClick = { visible = true }, modifier = Modifier.testTag("help")) {
        Icon(Icons.AutoMirrored.Outlined.HelpOutline, "Как пользоваться")
    }
    if (visible) AlertDialog(
        onDismissRequest = { visible = false },
        title = { Text("Как пользоваться") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                listOf(
                    "1. Подключение" to "Включите ПК и подключите телефон к домашнему Wi-Fi. Если видите «Отправку», всё готово. При первом входе введите пароль Windows и нажмите «Подключить».",
                    "2. Отправка" to "Нажмите «Выбрать фото и видео». После выбора отправка начнётся сама. Оригиналы останутся на телефоне.",
                    "Из галереи телефона" to "Выберите до 50 файлов, нажмите «Поделиться» → Home Disc и подтвердите отправку.",
                    "3. Галерея" to "Откройте «Фото» или «Видео» и коснитесь файла. Для просмотра нужен включённый ПК.",
                    "Автоотправка" to "В «Настройках» добавьте папку камеры. Скопируются старые и новые файлы из неё и подпапок. Частоту проверок можно изменить в «Расписании».",
                    "Если нет связи" to "Проверьте Wi-Fi и доступ к локальной сети. В Windows введите ipconfig и сравните IPv4 беспроводной сети с адресом в «Мой компьютер».",
                    "Если вход запрещён" to "Проверьте имя пользователя и пароль Windows. PIN для входа на ПК не подойдёт. У пользователя должны быть права на изменение общей папки."
                ).forEach { (title, body) ->
                    Text(title, fontWeight = FontWeight.Bold)
                    Text(body)
                }
            }
        },
        confirmButton = { TextButton(onClick = { visible = false }) { Text("Понятно") } }
    )
}

@Composable
fun PermissionScreen(denied: Boolean, onAccess: () -> Unit) {
    Column(Modifier.widthIn(max = 480.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)) {
        LeadingIcon(Icons.Outlined.Wifi)
        Text("Доступ к домашней сети", style = MaterialTheme.typography.headlineSmall)
        Hint("Чтобы отправлять файлы и открывать галерею, разрешите Home Disc подключаться к устройствам в локальной сети.")
        MainButton(if (denied) "Открыть разрешения" else "Разрешить доступ",
            Icons.Outlined.Wifi, "grant_network", onClick = onAccess)
    }
}

/** Two photo prints and the monitor, drawn at the density of the device. */
@Composable
fun HomeArt(modifier: Modifier = Modifier) {
    Canvas(modifier.aspectRatio(1.63f)) {
        val u = size.width / 180f
        fun p(x: Int, y: Int) = Offset(x * u, y * u)
        fun panel(x: Int, y: Int, w: Int, h: Int, radius: Int, color: Long) {
            drawRoundRect(Color(color), p(x,y), Size(w*u,h*u), CornerRadius(radius*u))
        }
        drawCircle(Color(0xffc4eee5), 46*u, p(99,55))
        panel(56,15,111,72,9,0xff113c46)
        panel(61,20,101,62,5,0xffdeeeff)
        panel(103,86,17,12,1,0xff113c46)
        panel(87,96,49,5,3,0xff113c46)
        panel(91,38,27,15,4,0xffe6a739)
        panel(91,43,47,27,4,0xffffc35c)
        panel(92,48,46,22,4,0xffffdb8b)
        rotate(-13f, p(46,66)) {
            panel(15,35,59,68,7,0xff537cf0)
            panel(19,38,58,65,6,0xfffdfdfc)
            panel(24,43,48,46,3,0xff9ad8f9)
            drawCircle(Color(0xffffd477), 6*u, p(57,55))
            drawPath(Path().apply {
                moveTo(24*u,76*u); lineTo(40*u,57*u); lineTo(57*u,78*u); lineTo(72*u,67*u)
                lineTo(72*u,89*u); lineTo(24*u,89*u); close()
            }, Color(0xff04796f))
        }
    }
}
