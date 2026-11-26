package com.artempcode.offlinetube.sync

import android.content.Context
import com.artempcode.offlinetube.data.*
import com.artempcode.offlinetube.util.Cookies
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class SyncProgress(
    val running: Boolean = false,
    val playlistTitle: String = "",
    val message: String = "",
    val done: Int = 0,
    val total: Int = 0,
    val currentTrack: String = "",
    val trackPercent: Float = 0f,
    val log: List<String> = emptyList(),
)

/** Ядро синхронизации: сверка с YouTube, скачивание новых, удаление исчезнувших, сохранение локального порядка. */
private data class Attempt(val cookies: Boolean, val proxy: Boolean) {
    fun label() = when {
        cookies && proxy -> "cookies + прокси"
        cookies -> "cookies"
        proxy -> "прокси"
        else -> "напрямую"
    }
}

object SyncEngine {
    private val _progress = MutableStateFlow(SyncProgress())
    val progress: StateFlow<SyncProgress> = _progress

    private val mutex = Mutex()
    @Volatile private var cancelled = false
    private val activePids: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private const val TRACK_TIMEOUT_MS = 12 * 60 * 1000L

    fun cancel() {
        cancelled = true
        activePids.toList().forEach { Ytdlp.cancel(it) }
    }

    private fun log(line: String) = _progress.update { it.copy(log = (it.log + line).takeLast(200)) }

    suspend fun syncAll(ctx: Context, onlyAuto: Boolean) = withContext(Dispatchers.IO) {
        mutex.withLock {
            cancelled = false
            val store = LibraryStore.get(ctx)
            val list = store.snapshot.playlists.filter { !onlyAuto || it.autoSync }
            _progress.value = SyncProgress(running = true, message = "Синхронизация…", log = emptyList())
            try {
                for (pl in list) {
                    if (cancelled) break
                    syncOne(ctx, pl.id)
                }
            } finally {
                _progress.update { it.copy(running = false, message = if (cancelled) "Остановлено" else "Готово", currentTrack = "") }
            }
        }
    }

    suspend fun syncPlaylist(ctx: Context, playlistId: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            cancelled = false
            _progress.value = SyncProgress(running = true, message = "Синхронизация…", log = emptyList())
            try {
                syncOne(ctx, playlistId)
            } finally {
                _progress.update { it.copy(running = false, message = if (cancelled) "Остановлено" else "Готово", currentTrack = "") }
            }
        }
    }

    /** Добавить плейлист по ссылке и сразу синхронизировать. */
    suspend fun addPlaylist(ctx: Context, remote: RemotePlaylist, fromAccount: Boolean) {
        val store = LibraryStore.get(ctx)
        store.update { d ->
            if (d.playlists.any { it.id == remote.id }) d
            else d.copy(playlists = d.playlists + Playlist(
                id = remote.id, title = remote.title, url = remote.url, fromAccount = fromAccount))
        }
        syncPlaylist(ctx, remote.id)
    }

    // ------------------------------------------------------------------------------------------

    private suspend fun syncOne(ctx: Context, playlistId: String) {
        val store = LibraryStore.get(ctx)
        val settings = Settings.get(ctx)
        val pl0 = store.playlist(playlistId) ?: return
        val useCookies = pl0.fromAccount && Cookies.exists(ctx) // cookies — только для чтения списка плейлиста

        // ffmpeg должен запускаться — иначе нет смысла качать (раньше каждый трек скачивался и падал на конвертации)
        val ffProblem = try { Ytdlp.ffmpegProblem(ctx) } catch (e: Exception) { e.message ?: "ошибка инициализации" }
        if (ffProblem != null) {
            log("✖ ffmpeg не запускается: ${ffProblem.take(300)}")
            log("  Откройте Настройки → «Диагностика загрузки»")
            return
        }

        _progress.update { it.copy(playlistTitle = pl0.title, message = "Получаю список треков…", done = 0, total = 0) }
        log("▶ ${pl0.title}")

        val info = try {
            Ytdlp.fetchPlaylist(ctx, pl0.url, useCookies)
        } catch (e: Exception) {
            log("✖ Не удалось получить плейлист: ${e.message?.lineSequence()?.firstOrNull() ?: e.javaClass.simpleName}")
            if (pl0.fromAccount && !Cookies.exists(ctx)) log("  (нужен вход в аккаунт YouTube)")
            return
        }
        val remote = info.entries
        if (remote.isEmpty() && pl0.remoteOrder.isNotEmpty()) {
            // защита: пустой ответ почти наверняка ошибка/потеря авторизации — ничего не удаляем
            log("✖ YouTube вернул пустой плейлист — пропускаю, ничего не удаляю")
            return
        }
        val remoteIds = remote.map { it.id }
        val remoteSet = remoteIds.toSet()
        val byId = remote.associateBy { it.id }

        // 1) метаданные для уже лежащих на диске треков + удаление исчезнувших
        store.update { d ->
            val tracks = d.tracks.toMutableMap()
            for (e in remote) if (store.trackFile(e.id).exists())
                tracks[e.id] = Track(e.id, e.title, e.artist, e.durationSec, "${e.id}.mp3")
            val available = remoteIds.filter { store.trackFile(it).exists() }.toSet()
            d.copy(
                tracks = tracks,
                playlists = d.playlists.map {
                    if (it.id != playlistId) it else it.copy(
                        title = info.title, owner = info.owner,
                        remoteOrder = remoteIds, remoteCount = remoteIds.size,
                        order = mergeOrder(it.order, remoteIds, available, it.customOrder),
                    )
                })
        }
        val removed = pl0.order.filter { it !in remoteSet }
        if (removed.isNotEmpty()) {
            log("🗑 Исчезло с YouTube: ${removed.size}")
            if (settings.deleteRemoved) deleteOrphans(store, removed)
        }

        // 2) скачиваем недостающее по порядку YouTube
        val missing = remote.filter { !store.trackFile(it.id).exists() }
        _progress.update { it.copy(total = missing.size, done = 0, message = "Скачивание…") }
        if (missing.isEmpty()) log("✔ Всё актуально (${remoteIds.size} треков)")
        val failed = AtomicInteger(0)
        val doneCount = AtomicInteger(0)
        val activePct = ConcurrentHashMap<String, Float>()
        val sem = Semaphore(settings.parallelDownloads.coerceIn(1, 4))

        fun publish(current: String? = null) {
            val avg = if (activePct.isEmpty()) 0f else activePct.values.average().toFloat()
            _progress.update { it.copy(done = doneCount.get(), trackPercent = avg, currentTrack = current ?: it.currentTrack) }
        }

        // Порядок попыток: быстро напрямую → с cookies → через прокси → cookies+прокси
        val proxy = settings.proxyUrl()
        val proxyFirst = proxy != null && !settings.proxyFallbackOnly
        val cookiesFirst = useCookies && settings.alwaysCookies
        val attempts = buildList {
            if (!cookiesFirst) add(Attempt(false, proxyFirst))
            if (useCookies) add(Attempt(true, proxyFirst))
            if (proxy != null && !proxyFirst) {
                if (!cookiesFirst) add(Attempt(false, true))
                if (useCookies) add(Attempt(true, true))
            }
        }

        supervisorScope {
            for (e in missing) launch {
                sem.withPermit {
                    if (cancelled) return@withPermit
                    val pid = "dl-${e.id}"
                    activePids += pid
                    activePct[e.id] = 0f
                    publish("${e.artist} — ${e.title}")
                    // сторож: если трек качается дольше лимита — отменяем (Python сам остановится на ближайшем шаге)
                    val watchdog = launch { delay(TRACK_TIMEOUT_MS); Ytdlp.cancel(pid) }
                    try {
                        kotlinx.coroutines.withContext(Dispatchers.IO) {
                            val onPr: (Float) -> Unit = { pr ->
                                activePct[e.id] = pr.coerceIn(0f, 100f)
                                publish()
                            }
                            var last: Exception? = null
                            for ((i, at) in attempts.withIndex()) {
                                try {
                                    Ytdlp.downloadMp3(ctx, e, store.musicDir, settings.embedCover, at.cookies,
                                        if (at.proxy) proxy else null, pid, onPr)
                                    last = null
                                    break
                                } catch (ex: Exception) {
                                    last = ex
                                    if (cancelled || i == attempts.lastIndex || ex.message?.contains("ffmpeg:") == true) break
                                    log("↻ ${e.title}: ${shortMsg(ex)} → повтор: ${attempts[i + 1].label()}")
                                    activePct[e.id] = 0f
                                }
                            }
                            last?.let { throw it }
                        }
                        registerTrack(store, playlistId, remoteIds, byId[e.id]!!)
                    } catch (ex: CancellationException) {
                        throw ex
                    } catch (ex: Exception) {
                        if (!cancelled) {
                            failed.incrementAndGet()
                            log("✖ ${e.title}: ${shortMsg(ex)}")
                        }
                    } finally {
                        watchdog.cancel()
                        activePids -= pid
                        activePct.remove(e.id)
                        doneCount.incrementAndGet()
                        publish()
                    }
                }
            }
        }
        if (cancelled) return
        _progress.update { it.copy(done = missing.size) }
        store.update { d ->
            d.copy(playlists = d.playlists.map { if (it.id == playlistId) it.copy(lastSyncMs = System.currentTimeMillis()) else it })
        }
        log(if (failed.get() == 0) "✔ Готово: ${pl0.title}" else "⚠ ${pl0.title}: не скачано ${failed.get()} из ${missing.size}")
    }

    private fun shortMsg(ex: Exception): String =
        (ex.message?.lineSequence()?.lastOrNull { it.isNotBlank() } ?: ex.javaClass.simpleName).take(400)

    private fun registerTrack(store: LibraryStore, playlistId: String, remoteIds: List<String>, e: RemoteEntry) {
        store.update { d ->
            val tracks = d.tracks + (e.id to Track(e.id, e.title, e.artist, e.durationSec, "${e.id}.mp3"))
            d.copy(tracks = tracks, playlists = d.playlists.map {
                if (it.id != playlistId) it else {
                    val available = remoteIds.filter { id -> store.trackFile(id).exists() }.toSet()
                    it.copy(order = mergeOrder(it.order, remoteIds, available, it.customOrder))
                }
            })
        }
    }

    /** Удаляет файлы треков, которые больше не входят ни в один плейлист. */
    private fun deleteOrphans(store: LibraryStore, candidates: List<String>) {
        store.update { d ->
            val stillUsed = d.playlists.flatMap { pl -> if (pl.remoteOrder.isEmpty()) pl.order else pl.remoteOrder }.toSet()
            val tracks = d.tracks.toMutableMap()
            for (id in candidates) if (id !in stillUsed) {
                store.trackFile(id).delete()
                tracks.remove(id)
            }
            d.copy(tracks = tracks)
        }
    }

    /**
     * Слияние порядка.
     *  - customOrder = false → порядок как на YouTube;
     *  - customOrder = true  → сохраняем локальный порядок существующих, новые добавляем в конец.
     */
    fun mergeOrder(current: List<String>, remote: List<String>, available: Set<String>, custom: Boolean): List<String> {
        val avail = remote.filter { it in available }
        if (!custom) return avail
        val remoteSet = remote.toSet()
        val kept = current.filter { it in remoteSet && it in available }
        val keptSet = kept.toSet()
        return kept + avail.filter { it !in keptSet }
    }
}
