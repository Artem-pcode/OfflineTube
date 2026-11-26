@file:OptIn(ExperimentalMaterial3Api::class)

package com.artempcode.offlinetube.ui

import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.provider.Settings as AndroidSettings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontFamily
import android.content.ClipData
import android.content.ClipboardManager
import com.artempcode.offlinetube.R
import com.artempcode.offlinetube.data.TileAction
import com.artempcode.offlinetube.tile.PlayTileService

@Composable
fun SettingsScreen(vm: AppViewModel) {
    val s by vm.settingsUi.collectAsState()
    val lib by vm.library.collectAsState()
    val ytStatus by vm.ytdlpStatus.collectAsState()
    val ytBusy by vm.ytdlpBusy.collectAsState()
    val ctx = LocalContext.current
    LaunchedEffect(Unit) { vm.loadYtdlpVersion() }

    Scaffold(topBar = { TopAppBar(title = { Text("Настройки") }) }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {

            Section("Плитка в шторке")
            Text("Что делает нажатие на плитку «Музыка». Если музыка уже играет, нажатие ставит на паузу.",
                Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
            val options = listOf(
                TileAction.FAVORITE_FROM_START to "Любимый плейлист с начала",
                TileAction.RESUME_LAST to "Продолжить с последнего трека",
                TileAction.RANDOM_PLAYLIST to "Случайный плейлист",
                TileAction.RANDOM_ALL to "Случайная музыка из всех плейлистов",
            )
            for ((action, label) in options) {
                Row(Modifier.fillMaxWidth().clickable { vm.editSettings { tileAction = action } }.padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = s.tileAction == action, onClick = { vm.editSettings { tileAction = action } })
                    Text(label)
                }
            }
            var menu by remember { mutableStateOf(false) }
            val favTitle = lib.playlists.firstOrNull { it.id == s.favoriteId }?.title ?: "не выбран"
            Box(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                OutlinedButton(onClick = { menu = true }) { Text("Любимый плейлист: $favTitle") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("не выбран") }, onClick = { vm.editSettings { favoritePlaylistId = null }; menu = false })
                    for (pl in lib.playlists) DropdownMenuItem(text = { Text(pl.title) },
                        onClick = { vm.editSettings { favoritePlaylistId = pl.id }; menu = false })
                }
            }
            if (Build.VERSION.SDK_INT >= 33) {
                OutlinedButton(
                    onClick = {
                        val sbm = ctx.getSystemService(StatusBarManager::class.java)
                        sbm.requestAddTileService(
                            ComponentName(ctx, PlayTileService::class.java),
                            ctx.getString(R.string.tile_label),
                            Icon.createWithResource(ctx, R.drawable.ic_tile),
                            ctx.mainExecutor,
                        ) { }
                    },
                    modifier = Modifier.padding(horizontal = 16.dp),
                ) { Text("Добавить плитку в шторку") }
            } else {
                Text("Добавить плитку: потяните шторку вниз → значок карандаша → перетащите «Музыка» в активные.",
                    Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall)
            }

            Section("Синхронизация")
            SwitchRow("Автосинхронизация", s.autoSync) { v -> vm.editSettings { autoSyncEnabled = v } }
            if (s.autoSync) {
                Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (h in listOf(6, 12, 24, 48)) FilterChip(
                        selected = s.autoSyncHours == h,
                        onClick = { vm.editSettings { autoSyncHours = h } },
                        label = { Text("$h ч") })
                }
            }
            Text("Одновременных загрузок", Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
            Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (n in 1..4) FilterChip(
                    selected = s.parallel == n,
                    onClick = { vm.editSettings { parallelDownloads = n } },
                    label = { Text("$n") })
            }
            SwitchRow("Только по Wi-Fi (автосинхронизация)", s.wifiOnly) { v -> vm.editSettings { wifiOnly = v } }
            SwitchRow("Удалять файлы треков, исчезнувших с YouTube", s.deleteRemoved) { v -> vm.editSettings { deleteRemoved = v } }
            SwitchRow("Плейлисты аккаунта: всегда качать с cookies (медленнее)", s.alwaysCookies) { v -> vm.editSettings { alwaysCookies = v } }
            Text("Выключено: сначала быстрая загрузка без cookies, а если не вышло (приватное, возрастное видео) — повтор с cookies.",
                Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
            SwitchRow("Встраивать обложки в MP3", s.embedCover) { v -> vm.editSettings { embedCover = v } }

            Section("Прокси")
            Text("Для роликов, которые не скачиваются напрямую. Работает и для обычных плейлистов, и для плейлистов аккаунта (в том числе вместе с cookies).",
                Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
            SwitchRow("Использовать прокси", s.proxyEnabled) { v -> vm.editSettings { proxyEnabled = v } }
            if (s.proxyEnabled) {
                Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for ((sch, lbl) in listOf("http" to "HTTP", "socks5" to "SOCKS5")) FilterChip(
                        selected = s.proxyScheme == sch,
                        onClick = { vm.editSettings { proxyScheme = sch } },
                        label = { Text(lbl) })
                }
                var host by remember { mutableStateOf(s.proxyHost) }
                var user by remember { mutableStateOf(s.proxyUser) }
                var pass by remember { mutableStateOf(s.proxyPass) }
                OutlinedTextField(host, { host = it; vm.editSettings { proxyHost = it } }, singleLine = true,
                    label = { Text("Адрес:порт") }, placeholder = { Text("1.2.3.4:8080") },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp))
                OutlinedTextField(user, { user = it; vm.editSettings { proxyUser = it } }, singleLine = true,
                    label = { Text("Логин (необязательно)") },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp))
                OutlinedTextField(pass, { pass = it; vm.editSettings { proxyPass = it } }, singleLine = true,
                    label = { Text("Пароль (необязательно)") }, visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp))
                SwitchRow("Только если напрямую не получилось", s.proxyFallbackOnly) { v -> vm.editSettings { proxyFallbackOnly = v } }
                Text("Выключено — всё идёт через прокси. Включено — сначала напрямую (быстрее), прокси подключается как запасной вариант.",
                    Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
            }

            Section("yt-dlp")
            Text(ytStatus, Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodyMedium)
            Button(onClick = { vm.updateYtdlp() }, enabled = !ytBusy, modifier = Modifier.padding(16.dp)) {
                Text("Обновить yt-dlp (master)")
            }
            val diag by vm.diagText.collectAsState()
            val diagBusy by vm.diagBusy.collectAsState()
            OutlinedButton(onClick = { vm.runDiagnostics() }, enabled = !diagBusy, modifier = Modifier.padding(horizontal = 16.dp)) {
                Text("Диагностика загрузки")
            }
            if (diag != null) AlertDialog(
                onDismissRequest = { vm.closeDiagnostics() },
                title = { Text("Диагностика") },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        Text(diag ?: "", fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        ctx.getSystemService(ClipboardManager::class.java)
                            .setPrimaryClip(ClipData.newPlainText("OfflineTube diagnostics", diag ?: ""))
                    }) { Text("Копировать") }
                },
                dismissButton = { TextButton(onClick = { vm.closeDiagnostics() }) { Text("Закрыть") } },
            )
            Text("YouTube часто меняется. Если скачивание перестало работать — сначала обновите yt-dlp.",
                Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)

            Section("Работа в фоне")
            Text("Если музыку или синхронизацию убивает система (особенно Xiaomi, Huawei, Samsung), разрешите приложению работать без ограничений батареи.",
                Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = {
                ctx.startActivity(Intent(AndroidSettings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }, modifier = Modifier.padding(16.dp)) { Text("Настройки оптимизации батареи") }
        }
    }
}

@Composable
private fun Section(title: String) {
    Text(title, Modifier.padding(start = 16.dp, top = 20.dp, bottom = 6.dp),
        style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
}

@Composable
private fun SwitchRow(label: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!value) }.padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(value, onChange)
    }
}
