@file:OptIn(ExperimentalMaterial3Api::class)

package com.artempcode.offlinetube.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
fun LibraryScreen(vm: AppViewModel) {
    val lib by vm.library.collectAsState()
    val settings by vm.settingsUi.collectAsState()
    var showAdd by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Библиотека") },
                actions = {
                    IconButton(onClick = { vm.playAllRandom() }) { Icon(Icons.Default.Shuffle, "Случайная музыка из всех") }
                    IconButton(onClick = { vm.syncAll() }) { Icon(Icons.Default.Sync, "Синхронизировать всё") }
                },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(onClick = { showAdd = true }, icon = { Icon(Icons.Default.Add, null) },
                text = { Text("Плейлист по ссылке") })
        },
    ) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
            item { SyncBanner(vm) }
            if (lib.playlists.isEmpty()) item {
                Column(Modifier.fillMaxWidth().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Default.LibraryMusic, null, Modifier.size(64.dp), tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.height(12.dp))
                    Text("Пока пусто", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Добавьте открытый плейлист по ссылке или войдите во вкладке «YouTube», чтобы забрать свои.",
                        style = MaterialTheme.typography.bodyMedium)
                }
            }
            items(lib.playlists, key = { it.id }) { pl ->
                ListItem(
                    modifier = Modifier.clickable { vm.open(Screen.PlaylistDetail(pl.id)) },
                    headlineContent = { Text(pl.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    supportingContent = {
                        val missing = (pl.remoteCount - pl.order.size).coerceAtLeast(0)
                        Text(buildString {
                            append("${pl.order.size} треков")
                            if (missing > 0) append(" (+$missing не скачано)")
                            append(" · ").append(fmtDate(pl.lastSyncMs))
                            if (pl.customOrder) append(" · свой порядок")
                        })
                    },
                    leadingContent = {
                        IconButton(onClick = { vm.editSettings { favoritePlaylistId = if (favoritePlaylistId == pl.id) null else pl.id } }) {
                            Icon(
                                if (settings.favoriteId == pl.id) Icons.Default.Star else Icons.Default.StarBorder,
                                "Любимый плейлист (для плитки)",
                                tint = if (settings.favoriteId == pl.id) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    },
                    trailingContent = {
                        Row {
                            IconButton(onClick = { vm.syncPlaylist(pl.id) }) { Icon(Icons.Default.Sync, "Синхронизировать") }
                            IconButton(onClick = { vm.play(pl.id) }) { Icon(Icons.Default.PlayArrow, "Играть") }
                        }
                    },
                )
                HorizontalDivider()
            }
        }
    }

    if (showAdd) {
        var url by remember { mutableStateOf("") }
        var error by remember { mutableStateOf<String?>(null) }
        AlertDialog(
            onDismissRequest = { showAdd = false },
            title = { Text("Добавить плейлист") },
            text = {
                Column {
                    Text("Вставьте ссылку на открытый (или «по ссылке») плейлист YouTube.", style = MaterialTheme.typography.bodyMedium)
                    OutlinedTextField(url, { url = it; error = null }, singleLine = true,
                        placeholder = { Text("https://www.youtube.com/playlist?list=…") }, isError = error != null,
                        supportingText = { error?.let { Text(it) } })
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val e = vm.addByUrl(url)
                    if (e == null) showAdd = false else error = e
                }) { Text("Добавить и скачать") }
            },
            dismissButton = { TextButton(onClick = { showAdd = false }) { Text("Отмена") } },
        )
    }
}
