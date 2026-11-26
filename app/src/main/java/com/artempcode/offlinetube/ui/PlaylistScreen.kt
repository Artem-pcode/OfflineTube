@file:OptIn(ExperimentalMaterial3Api::class)

package com.artempcode.offlinetube.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
fun PlaylistScreen(vm: AppViewModel, playlistId: String) {
    val lib by vm.library.collectAsState()
    val player by vm.player.collectAsState()
    val pl = lib.playlists.firstOrNull { it.id == playlistId }
    if (pl == null) { LaunchedEffect(Unit) { vm.open(Screen.Library) }; return }

    var editMode by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val tracks = pl.order.mapNotNull { lib.tracks[it] }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(pl.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onClick = { vm.open(Screen.Library) }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Назад") }
                },
                actions = {
                    IconButton(onClick = { editMode = !editMode }) {
                        Icon(if (editMode) Icons.Default.Done else Icons.Default.Edit, "Изменить порядок")
                    }
                    IconButton(onClick = { confirmDelete = true }) { Icon(Icons.Default.Delete, "Удалить плейлист") }
                },
            )
        },
    ) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            item { SyncBanner(vm) }
            item {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Text("${tracks.size} треков · ${fmtDate(pl.lastSyncMs)}", style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { vm.play(pl.id) }, enabled = tracks.isNotEmpty()) {
                            Icon(Icons.Default.PlayArrow, null); Spacer(Modifier.width(4.dp)); Text("Играть")
                        }
                        OutlinedButton(onClick = { vm.playShuffled(pl.id) }, enabled = tracks.isNotEmpty()) {
                            Icon(Icons.Default.Shuffle, null); Spacer(Modifier.width(4.dp)); Text("Вперемешку")
                        }
                        FilledTonalButton(onClick = { vm.syncPlaylist(pl.id) }) {
                            Icon(Icons.Default.Sync, null); Spacer(Modifier.width(4.dp)); Text("Синхр.")
                        }
                    }
                    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Автосинхронизация этого плейлиста", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        Switch(pl.autoSync, { vm.setPlaylistAutoSync(pl.id, it) })
                    }
                    if (pl.customOrder) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Порядок изменён вручную — синхронизация его сохраняет.",
                                Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                            TextButton(onClick = { vm.resetOrderToYoutube(pl.id) }) { Text("Как на YouTube") }
                        }
                    }
                    if (editMode) Text(
                        "Стрелками переставляйте треки. Новые треки после синхронизации добавляются в конец.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                }
            }
            itemsIndexed(tracks, key = { _, t -> t.id }) { index, t ->
                val current = player.mediaId == t.id
                ListItem(
                    modifier = Modifier.clickable(enabled = !editMode) { vm.play(pl.id, t.id) },
                    leadingContent = {
                        Text("${index + 1}", style = MaterialTheme.typography.bodyMedium,
                            color = if (current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                    },
                    headlineContent = {
                        Text(t.title, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            color = if (current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                    },
                    supportingContent = { Text("${t.artist} · ${fmtTime(t.durationSec * 1000L)}", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    trailingContent = {
                        if (editMode) Row {
                            IconButton(onClick = { vm.moveTrack(pl.id, index, 0) }, enabled = index > 0) { Icon(Icons.Default.VerticalAlignTop, "В начало") }
                            IconButton(onClick = { vm.moveTrack(pl.id, index, index - 1) }, enabled = index > 0) { Icon(Icons.Default.ArrowUpward, "Выше") }
                            IconButton(onClick = { vm.moveTrack(pl.id, index, index + 1) }, enabled = index < tracks.lastIndex) { Icon(Icons.Default.ArrowDownward, "Ниже") }
                        }
                    },
                )
            }
        }
    }

    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text("Удалить плейлист?") },
        text = { Text("Убрать «${pl.title}» из библиотеки. Файлы можно оставить или удалить с телефона.") },
        confirmButton = {
            TextButton(onClick = { confirmDelete = false; vm.removePlaylist(pl.id, deleteFiles = true) }) { Text("Удалить с файлами") }
        },
        dismissButton = {
            Row {
                TextButton(onClick = { confirmDelete = false; vm.removePlaylist(pl.id, deleteFiles = false) }) { Text("Оставить файлы") }
                TextButton(onClick = { confirmDelete = false }) { Text("Отмена") }
            }
        },
    )
}
