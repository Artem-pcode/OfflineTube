package com.artempcode.offlinetube.ui

import android.app.Application
import android.content.ComponentName
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.artempcode.offlinetube.data.*
import com.artempcode.offlinetube.player.PlaybackService
import com.artempcode.offlinetube.player.QueueBuilder
import com.artempcode.offlinetube.sync.SyncEngine
import com.artempcode.offlinetube.sync.SyncProgress
import com.artempcode.offlinetube.sync.SyncWorker
import com.artempcode.offlinetube.sync.Ytdlp
import com.artempcode.offlinetube.util.Cookies
import com.google.common.util.concurrent.MoreExecutors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface Screen {
    data object Library : Screen
    data class PlaylistDetail(val id: String) : Screen
    data object Account : Screen
    data object Login : Screen
    data object Settings : Screen
}

data class PlayerUi(
    val connected: Boolean = false,
    val hasItems: Boolean = false,
    val isPlaying: Boolean = false,
    val mediaId: String? = null,
    val title: String = "",
    val artist: String = "",
    val artwork: ByteArray? = null,
    val durationMs: Long = 0L,
    val shuffle: Boolean = false,
    val repeatMode: Int = Player.REPEAT_MODE_ALL,
)

data class SettingsUi(
    val tileAction: TileAction,
    val favoriteId: String?,
    val autoSync: Boolean,
    val autoSyncHours: Int,
    val wifiOnly: Boolean,
    val deleteRemoved: Boolean,
    val embedCover: Boolean,
    val parallel: Int,
    val alwaysCookies: Boolean,
    val proxyEnabled: Boolean,
    val proxyFallbackOnly: Boolean,
    val proxyScheme: String,
    val proxyHost: String,
    val proxyUser: String,
    val proxyPass: String,
)

class AppViewModel(private val app: Application) : AndroidViewModel(app) {
    val store = LibraryStore.get(app)
    private val settings = Settings.get(app)

    val library: StateFlow<LibraryData> = store.state
    val sync: StateFlow<SyncProgress> = SyncEngine.progress

    // ----------------------------------------------------------------- навигация
    var screen: Screen by mutableStateOf(Screen.Library)
    var showNowPlaying by mutableStateOf(false)

    fun open(s: Screen) { screen = s }

    // ----------------------------------------------------------------- настройки
    private fun readSettings() = SettingsUi(
        settings.tileAction, settings.favoritePlaylistId, settings.autoSyncEnabled,
        settings.autoSyncHours, settings.wifiOnly, settings.deleteRemoved, settings.embedCover,
        settings.parallelDownloads, settings.alwaysCookies,
        settings.proxyEnabled, settings.proxyFallbackOnly, settings.proxyScheme,
        settings.proxyHost, settings.proxyUser, settings.proxyPass)

    private val _settings = MutableStateFlow(readSettings())
    val settingsUi: StateFlow<SettingsUi> = _settings

    fun editSettings(block: Settings.() -> Unit) {
        settings.block()
        _settings.value = readSettings()
        SyncWorker.applyAutoSync(app)
    }

    // ----------------------------------------------------------------- yt-dlp
    val ytdlpStatus = MutableStateFlow("")
    val ytdlpBusy = MutableStateFlow(false)

    fun loadYtdlpVersion() = viewModelScope.launch(Dispatchers.IO) {
        ytdlpStatus.value = "yt-dlp ${Ytdlp.version(app)}"
    }

    fun updateYtdlp() = viewModelScope.launch(Dispatchers.IO) {
        ytdlpBusy.value = true
        ytdlpStatus.value = "Обновляю yt-dlp…"
        ytdlpStatus.value = try {
            "Готово. Установлен yt-dlp ${Ytdlp.update(app)}"
        } catch (e: Exception) { "Ошибка обновления: ${e.message?.lineSequence()?.firstOrNull()}" }
        ytdlpBusy.value = false
    }

    val diagText = MutableStateFlow<String?>(null)
    val diagBusy = MutableStateFlow(false)

    /** Диагностика: проверяет ffmpeg, libqjs и извлечение форматов тестового видео. */
    fun runDiagnostics() = viewModelScope.launch(Dispatchers.IO) {
        diagBusy.value = true
        diagText.value = "Проверяю… (до минуты)"
        diagText.value = try {
            Ytdlp.diagnose(app, "vx2u5uUu3DE")
        } catch (e: Exception) {
            "Ошибка диагностики: ${e.message ?: e.javaClass.simpleName}"
        }
        diagBusy.value = false
    }

    fun closeDiagnostics() { diagText.value = null }

    // ----------------------------------------------------------------- аккаунт
    val loggedIn = MutableStateFlow(settings.loggedIn && Cookies.exists(app))
    val accountPlaylists = MutableStateFlow<List<RemotePlaylist>>(emptyList())
    val accountLoading = MutableStateFlow(false)
    val accountError = MutableStateFlow<String?>(null)

    fun onLoginSuccess() {
        settings.loggedIn = true
        loggedIn.value = true
        screen = Screen.Account
        loadAccountPlaylists()
    }

    fun importCookies(text: String): Boolean {
        val ok = Cookies.importText(app, text)
        if (ok) onLoginSuccess()
        return ok
    }

    fun logout() {
        Cookies.clear(app)
        Cookies.wipeWebView()
        settings.loggedIn = false
        loggedIn.value = false
        accountPlaylists.value = emptyList()
    }

    fun loadAccountPlaylists() = viewModelScope.launch(Dispatchers.IO) {
        accountLoading.value = true
        accountError.value = null
        try {
            accountPlaylists.value = Ytdlp.fetchAccountPlaylists(app)
        } catch (e: Exception) {
            accountError.value = e.message?.lineSequence()?.firstOrNull() ?: e.javaClass.simpleName
        }
        accountLoading.value = false
    }

    // ----------------------------------------------------------------- библиотека
    fun addByUrl(url: String): String? {
        val id = Ytdlp.playlistIdFromUrl(url) ?: return "В ссылке нет параметра list=…"
        if (store.playlist(id) != null) return "Этот плейлист уже добавлен"
        addPlaylist(RemotePlaylist(id, "Плейлист $id", Ytdlp.canonicalPlaylistUrl(id)), fromAccount = false)
        return null
    }

    fun addPlaylist(p: RemotePlaylist, fromAccount: Boolean) {
        store.update { d ->
            if (d.playlists.any { it.id == p.id }) d
            else d.copy(playlists = d.playlists + Playlist(p.id, p.title, p.url, fromAccount = fromAccount))
        }
        SyncWorker.runNow(app, p.id)
    }

    fun addAllAccountPlaylists() {
        for (p in accountPlaylists.value) store.update { d ->
            if (d.playlists.any { it.id == p.id }) d
            else d.copy(playlists = d.playlists + Playlist(p.id, p.title, p.url, fromAccount = true))
        }
        SyncWorker.runNow(app, null)
    }

    fun syncAll() = SyncWorker.runNow(app, null)
    fun syncPlaylist(id: String) = SyncWorker.runNow(app, id)
    fun stopSync() = SyncWorker.stop(app)

    fun removePlaylist(id: String, deleteFiles: Boolean) {
        store.update { d ->
            val rest = d.playlists.filter { it.id != id }
            var tracks = d.tracks
            if (deleteFiles) {
                val used = rest.flatMap { it.order }.toSet()
                val gone = d.playlists.firstOrNull { it.id == id }?.order.orEmpty().filter { it !in used }
                gone.forEach { store.trackFile(it).delete() }
                tracks = tracks - gone.toSet()
            }
            d.copy(playlists = rest, tracks = tracks)
        }
        if (settings.favoritePlaylistId == id) settings.favoritePlaylistId = null
        _settings.value = readSettings()
        if (screen is Screen.PlaylistDetail) screen = Screen.Library
    }

    fun setPlaylistAutoSync(id: String, value: Boolean) = store.update { d ->
        d.copy(playlists = d.playlists.map { if (it.id == id) it.copy(autoSync = value) else it })
    }

    /** Ручная перестановка. После этого синхронизация этот порядок не ломает (customOrder=true). */
    fun moveTrack(playlistId: String, from: Int, to: Int) = store.update { d ->
        d.copy(playlists = d.playlists.map { pl ->
            if (pl.id != playlistId || from !in pl.order.indices || to !in pl.order.indices || from == to) pl
            else {
                val m = pl.order.toMutableList()
                m.add(to, m.removeAt(from))
                pl.copy(order = m, customOrder = true)
            }
        })
    }

    fun resetOrderToYoutube(playlistId: String) = store.update { d ->
        d.copy(playlists = d.playlists.map { pl ->
            if (pl.id != playlistId) pl else {
                val have = pl.order.toSet()
                val fromRemote = pl.remoteOrder.filter { it in have }
                val rest = pl.order.filter { it !in fromRemote.toSet() }
                pl.copy(order = fromRemote + rest, customOrder = false)
            }
        })
    }

    fun deleteTrackFromPlaylist(playlistId: String, trackId: String) = store.update { d ->
        val pls = d.playlists.map { if (it.id == playlistId) it.copy(order = it.order - trackId) else it }
        val used = pls.flatMap { it.order }.toSet()
        var tracks = d.tracks
        if (trackId !in used) { store.trackFile(trackId).delete(); tracks = tracks - trackId }
        d.copy(playlists = pls, tracks = tracks)
    }

    // ----------------------------------------------------------------- воспроизведение
    fun play(playlistId: String, trackId: String? = null) =
        PlaybackService.play(app, QueueBuilder.KIND_PLAYLIST, playlistId, trackId)

    fun playShuffled(playlistId: String) {
        PlaybackService.play(app, QueueBuilder.KIND_PLAYLIST, playlistId, null)
        // включим shuffle сразу после старта очереди
        viewModelScope.launch {
            kotlinx.coroutines.delay(600)
            controller?.shuffleModeEnabled = true
        }
    }

    fun playAllRandom() = PlaybackService.play(app, QueueBuilder.KIND_RANDOM_ALL)

    private val _player = MutableStateFlow(PlayerUi())
    val player: StateFlow<PlayerUi> = _player
    private var controller: MediaController? = null

    fun connectPlayer() {
        if (controller != null) return
        val token = SessionToken(app, ComponentName(app, PlaybackService::class.java))
        val future = MediaController.Builder(app, token).buildAsync()
        future.addListener({
            val c = try { future.get() } catch (e: Exception) { return@addListener }
            controller = c
            c.addListener(object : Player.Listener {
                override fun onEvents(player: Player, events: Player.Events) = refreshPlayer()
            })
            refreshPlayer()
        }, MoreExecutors.directExecutor())
    }

    private fun refreshPlayer() {
        val c = controller ?: return
        val md: MediaMetadata = c.mediaMetadata
        _player.value = PlayerUi(
            connected = true,
            hasItems = c.mediaItemCount > 0,
            isPlaying = c.isPlaying,
            mediaId = c.currentMediaItem?.mediaId,
            title = md.title?.toString() ?: "",
            artist = md.artist?.toString() ?: "",
            artwork = md.artworkData,
            durationMs = c.duration.takeIf { it > 0 } ?: 0L,
            shuffle = c.shuffleModeEnabled,
            repeatMode = c.repeatMode,
        )
    }

    fun position(): Long = controller?.currentPosition ?: 0L
    fun togglePlay() {
        val c = controller ?: return
        if (c.isPlaying) c.pause()
        else if (c.mediaItemCount > 0) c.play()
        else PlaybackService.play(app, QueueBuilder.KIND_RESUME)
    }
    fun next() { controller?.seekToNextMediaItem() }
    fun prev() { controller?.seekToPrevious() }
    fun seekTo(ms: Long) { controller?.seekTo(ms) }
    fun toggleShuffle() { controller?.let { it.shuffleModeEnabled = !it.shuffleModeEnabled } }
    fun cycleRepeat() {
        controller?.let {
            it.repeatMode = when (it.repeatMode) {
                Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                Player.REPEAT_MODE_ONE -> Player.REPEAT_MODE_OFF
                else -> Player.REPEAT_MODE_ALL
            }
        }
    }

    override fun onCleared() {
        controller?.release()
        controller = null
        super.onCleared()
    }
}
