package com.artempcode.offlinetube.tile

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.util.Log
import com.artempcode.offlinetube.R
import com.artempcode.offlinetube.data.Settings
import com.artempcode.offlinetube.player.PlaybackService

/**
 * Плитка в шторке. Нажатие → то, что выбрано в настройках (см. TileAction).
 * Плитка ничего не знает о плеере: только шлёт интент в PlaybackService (см. комментарий там).
 */
class PlayTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refresh()
    }

    override fun onClick() {
        super.onClick()
        if (isLocked) unlockAndRun { fire() } else fire()
    }

    private fun fire() {
        val s = Settings.get(this)
        // Оптимистично переключаем вид, реальное состояние придёт из сервиса (requestListeningState)
        render(!s.isPlaying)
        try {
            PlaybackService.tileToggle(this)
        } catch (e: Exception) {
            // Android 12+: если система не дала стартовать FGS из фона — идём через невидимую Activity
            Log.w(TAG, "direct start failed, using trampoline", e)
            val i = Intent(this, TileTrampolineActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (Build.VERSION.SDK_INT >= 34) {
                startActivityAndCollapse(PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_IMMUTABLE))
            } else {
                @Suppress("DEPRECATION") startActivityAndCollapse(i)
            }
        }
    }

    private fun refresh() = render(Settings.get(this).isPlaying)

    private fun render(playing: Boolean) {
        val tile = qsTile ?: return
        tile.state = if (playing) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = getString(R.string.tile_label)
        if (Build.VERSION.SDK_INT >= 29) {
            tile.subtitle = getString(if (playing) R.string.tile_subtitle_playing else R.string.tile_subtitle_idle)
        }
        tile.updateTile()
    }

    companion object { private const val TAG = "PlayTile" }
}
