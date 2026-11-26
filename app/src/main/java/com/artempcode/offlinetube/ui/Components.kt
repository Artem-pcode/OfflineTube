@file:OptIn(ExperimentalMaterial3Api::class)

package com.artempcode.offlinetube.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import java.text.DateFormat
import java.util.Date

fun fmtTime(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return "%d:%02d".format(s / 60, s % 60)
}

fun fmtDate(ms: Long): String =
    if (ms <= 0) "ещё не синхронизирован"
    else DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(ms))

@Composable
fun Cover(art: ByteArray?, size: androidx.compose.ui.unit.Dp, modifier: Modifier = Modifier) {
    val bmp = remember(art) { art?.let { runCatching { BitmapFactory.decodeByteArray(it, 0, it.size) }.getOrNull() } }
    Box(
        modifier.size(size).clip(RoundedCornerShape(8.dp)).then(Modifier),
        contentAlignment = Alignment.Center,
    ) {
        if (bmp != null) Image(bmp.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.secondaryContainer) {
            Box(contentAlignment = Alignment.Center) {
                Icon(Icons.Default.MusicNote, null, Modifier.size(size / 2),
                    tint = MaterialTheme.colorScheme.onSecondaryContainer)
            }
        }
    }
}

@Composable
fun MiniPlayer(vm: AppViewModel) {
    val p by vm.player.collectAsState()
    Surface(tonalElevation = 3.dp, modifier = Modifier.fillMaxWidth().clickable { vm.showNowPlaying = true }) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Cover(p.artwork, 44.dp)
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(p.title.ifEmpty { "—" }, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyLarge)
                Text(p.artist, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall)
            }
            IconButton(onClick = { vm.prev() }) { Icon(Icons.Default.SkipPrevious, "Назад") }
            IconButton(onClick = { vm.togglePlay() }) {
                Icon(if (p.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow, "Играть/пауза")
            }
            IconButton(onClick = { vm.next() }) { Icon(Icons.Default.SkipNext, "Дальше") }
        }
    }
}

/** Полноэкранный плеер. */
@Composable
fun NowPlayingScreen(vm: AppViewModel) {
    val p by vm.player.collectAsState()
    var pos by remember { mutableLongStateOf(0L) }
    var dragging by remember { mutableStateOf<Float?>(null) }
    LaunchedEffect(p.isPlaying, p.mediaId) {
        while (true) {
            pos = vm.position()
            kotlinx.coroutines.delay(500)
        }
    }
    Surface(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().systemBarsPadding().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(Modifier.fillMaxWidth()) {
                IconButton(onClick = { vm.showNowPlaying = false }) { Icon(Icons.Default.KeyboardArrowDown, "Свернуть") }
            }
            Spacer(Modifier.weight(1f))
            Cover(p.artwork, 300.dp)
            Spacer(Modifier.height(24.dp))
            Text(p.title.ifEmpty { "—" }, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(p.artist, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(16.dp))
            val dur = p.durationMs.coerceAtLeast(1L)
            Slider(
                value = dragging ?: (pos.toFloat() / dur).coerceIn(0f, 1f),
                onValueChange = { dragging = it },
                onValueChangeFinished = { dragging?.let { vm.seekTo((it * dur).toLong()) }; dragging = null },
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(fmtTime(pos), style = MaterialTheme.typography.bodySmall)
                Text(fmtTime(p.durationMs), style = MaterialTheme.typography.bodySmall)
            }
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                IconButton(onClick = { vm.toggleShuffle() }) {
                    Icon(Icons.Default.Shuffle, "Перемешать",
                        tint = if (p.shuffle) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                }
                IconButton(onClick = { vm.prev() }, Modifier.size(56.dp)) { Icon(Icons.Default.SkipPrevious, "Назад", Modifier.size(36.dp)) }
                FilledIconButton(onClick = { vm.togglePlay() }, Modifier.size(72.dp)) {
                    Icon(if (p.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow, "Играть/пауза", Modifier.size(40.dp))
                }
                IconButton(onClick = { vm.next() }, Modifier.size(56.dp)) { Icon(Icons.Default.SkipNext, "Дальше", Modifier.size(36.dp)) }
                IconButton(onClick = { vm.cycleRepeat() }) {
                    Icon(
                        if (p.repeatMode == Player.REPEAT_MODE_ONE) Icons.Default.RepeatOne else Icons.Default.Repeat, "Повтор",
                        tint = if (p.repeatMode == Player.REPEAT_MODE_OFF) MaterialTheme.colorScheme.onSurfaceVariant
                        else MaterialTheme.colorScheme.primary)
                }
            }
            Spacer(Modifier.weight(1.2f))
        }
    }
}

/** Плашка прогресса синхронизации (общая для экранов). */
@Composable
fun SyncBanner(vm: AppViewModel) {
    val s by vm.sync.collectAsState()
    if (!s.running) return
    Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(s.playlistTitle.ifEmpty { "Синхронизация" }, style = MaterialTheme.typography.titleSmall,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        if (s.total > 0) "${s.done}/${s.total} · ${s.currentTrack}" else s.message,
                        style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                TextButton(onClick = { vm.stopSync() }) { Text("Стоп") }
            }
            if (s.total > 0) LinearProgressIndicator(
                progress = { ((s.done + s.trackPercent / 100f) / s.total).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
            else LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 6.dp))
        }
    }
}

@Composable
fun SyncLog(vm: AppViewModel) {
    val s by vm.sync.collectAsState()
    if (s.log.isEmpty()) return
    Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
        Column(Modifier.padding(12.dp)) {
            Text("Журнал синхронизации", style = MaterialTheme.typography.titleSmall)
            for (line in s.log.takeLast(8)) Text(line, style = MaterialTheme.typography.bodySmall)
        }
    }
}
