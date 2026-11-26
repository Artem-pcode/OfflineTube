package com.artempcode.offlinetube.player

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.service.quicksettings.TileService
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.artempcode.offlinetube.R
import com.artempcode.offlinetube.data.LibraryStore
import com.artempcode.offlinetube.data.Settings
import com.artempcode.offlinetube.tile.PlayTileService
import com.artempcode.offlinetube.util.Notifs
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/**
 * Единственная точка воспроизведения. Её используют и UI, и плитка, и кнопки гарнитуры/часов.
 * Media3 MediaSessionService сам даёт: фоновую работу, уведомление-плеер, совместимость с Wear OS,
 * Bluetooth-управление, экран блокировки.
 *
 * ВАЖНО (баг "с первого раза не запускается из шторки"): плитка НЕ ходит через MediaController
 * и не полагается на уже прогретые объекты. Она шлёт сервису явный startForegroundService-интент,
 * а сервис в onStartCommand сразу же вызывает startForeground, строит очередь из файла библиотеки
 * и играет. Весь путь работает на "холодном" процессе.
 */
class PlaybackService : MediaSessionService() {

    private var session: MediaSession? = null
    private lateinit var player: ExoPlayer
    private lateinit var store: LibraryStore
    private lateinit var settings: Settings
    private val handler = Handler(Looper.getMainLooper())
    private var currentPlaylistId: String? = null

    private val positionSaver = object : Runnable {
        override fun run() {
            saveState()
            if (player.isPlaying) handler.postDelayed(this, 5000)
        }
    }

    override fun onCreate() {
        super.onCreate()
        store = LibraryStore.get(this)
        settings = Settings.get(this)
        Notifs.ensureChannels(this)

        setMediaNotificationProvider(
            DefaultMediaNotificationProvider.Builder(this)
                .setNotificationId(Notifs.ID_PLAYBACK)
                .setChannelId(Notifs.CH_PLAYBACK)
                .build()
                .also { it.setSmallIcon(R.drawable.ic_notification) }
        )

        player = ExoPlayer.Builder(this)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(), /* handleAudioFocus = */ true
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
        player.repeatMode = Player.REPEAT_MODE_ALL

        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                settings.isPlaying = isPlaying
                saveState()
                requestTileRefresh()
                handler.removeCallbacks(positionSaver)
                if (isPlaying) handler.postDelayed(positionSaver, 5000)
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                saveState()
            }
        })

        session = MediaSession.Builder(this, player)
            .setCallback(object : MediaSession.Callback {
                // Кнопка "play" на гарнитуре/часах, когда сервис уже был убит системой
                @Suppress("OVERRIDE_DEPRECATION")
                override fun onPlaybackResumption(
                    mediaSession: MediaSession, controller: MediaSession.ControllerInfo,
                ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
                    val q = QueueBuilder.build(store, settings, QueueBuilder.KIND_RESUME)
                        ?: return Futures.immediateFailedFuture(UnsupportedOperationException("nothing to play"))
                    currentPlaylistId = q.playlistId
                    val items = ImmutableList.copyOf(q.tracks.map { QueueBuilder.toItem(store, it) })
                    return Futures.immediateFuture(
                        MediaSession.MediaItemsWithStartPosition(items, q.startIndex, q.startPositionMs))
                }
            })
            .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PLAY, ACTION_TILE_TOGGLE -> {
                // Обязательно первым делом: у нас 5-10 секунд на startForeground после startForegroundService
                // если уже играет и это "пауза" с плитки — не затираем уведомление плеера заглушкой
                if (!(intent.action == ACTION_TILE_TOGGLE && player.isPlaying)) promoteToForeground()
                handleCommand(intent)
            }
        }
        return super.onStartCommand(intent, flags, startId)
    }

    private fun promoteToForeground() {
        val n: Notification = NotificationCompat.Builder(this, Notifs.CH_PLAYBACK)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.notif_playback_starting))
            .setSilent(true)
            .setOngoing(true)
            .build()
        try {
            if (Build.VERSION.SDK_INT >= 29)
                startForeground(Notifs.ID_PLAYBACK, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            else startForeground(Notifs.ID_PLAYBACK, n)
        } catch (_: Exception) {
            // Система запретила foreground из фона: сервис всё равно будет жить, пока его держит привязка/сессия
        }
    }

    private fun handleCommand(intent: Intent) {
        val toggle = intent.action == ACTION_TILE_TOGGLE
        if (toggle) {
            if (player.isPlaying) { player.pause(); return }
            // уже есть очередь, и плитка настроена на "продолжить" — просто жмём play
            if (player.mediaItemCount > 0 && settings.tileAction == com.artempcode.offlinetube.data.TileAction.RESUME_LAST) {
                player.play(); return
            }
        }
        val kind = if (toggle) QueueBuilder.KIND_TILE else (intent.getStringExtra(EXTRA_KIND) ?: QueueBuilder.KIND_RESUME)
        val q = QueueBuilder.build(
            store, settings, kind,
            intent.getStringExtra(EXTRA_PLAYLIST_ID), intent.getStringExtra(EXTRA_TRACK_ID))
        if (q == null) {
            Toast.makeText(this, R.string.tile_nothing_to_play, Toast.LENGTH_LONG).show()
            if (!player.isPlaying) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                if (player.mediaItemCount == 0) stopSelf()
            }
            return
        }
        currentPlaylistId = q.playlistId
        settings.lastPlaylistId = q.playlistId
        player.shuffleModeEnabled = q.shuffle
        player.setMediaItems(q.tracks.map { QueueBuilder.toItem(store, it) }, q.startIndex, q.startPositionMs)
        player.prepare()
        player.play()
    }

    private fun saveState() {
        val id = player.currentMediaItem?.mediaId ?: return
        currentPlaylistId?.let { settings.lastPlaylistId = it }
        settings.lastTrackId = id
        settings.lastPositionMs = player.currentPosition.coerceAtLeast(0L)
    }

    private fun requestTileRefresh() {
        try {
            TileService.requestListeningState(this, ComponentName(this, PlayTileService::class.java))
        } catch (_: Exception) {}
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Смахнули приложение из "недавних": если музыка не играет — сервис больше не нужен
        if (!player.playWhenReady || player.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        handler.removeCallbacks(positionSaver)
        saveState()
        settings.isPlaying = false
        requestTileRefresh()
        session?.run { player.release(); release() }
        session = null
        super.onDestroy()
    }

    companion object {
        const val ACTION_PLAY = "com.artempcode.offlinetube.PLAY"
        const val ACTION_TILE_TOGGLE = "com.artempcode.offlinetube.TILE_TOGGLE"
        const val EXTRA_KIND = "kind"
        const val EXTRA_PLAYLIST_ID = "playlist_id"
        const val EXTRA_TRACK_ID = "track_id"

        /** Запуск воспроизведения откуда угодно (UI, плитка, трамплин). */
        fun play(ctx: Context, kind: String, playlistId: String? = null, trackId: String? = null) {
            val i = Intent(ctx, PlaybackService::class.java).setAction(ACTION_PLAY)
                .putExtra(EXTRA_KIND, kind).putExtra(EXTRA_PLAYLIST_ID, playlistId).putExtra(EXTRA_TRACK_ID, trackId)
            ContextCompat.startForegroundService(ctx, i)
        }

        fun tileToggle(ctx: Context) {
            ContextCompat.startForegroundService(ctx,
                Intent(ctx, PlaybackService::class.java).setAction(ACTION_TILE_TOGGLE))
        }
    }
}
