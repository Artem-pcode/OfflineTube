package com.artempcode.offlinetube.sync

import android.app.Notification
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.*
import com.artempcode.offlinetube.R
import com.artempcode.offlinetube.data.Settings
import com.artempcode.offlinetube.util.Notifs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

class SyncWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result {
        Notifs.ensureChannels(applicationContext)
        try { setForeground(foregroundInfo(SyncProgress(running = true, message = "Запуск…"))) } catch (_: Exception) {
            // Фоновый старт FGS может быть запрещён системой — тогда просто работаем без уведомления
        }
        val scope = CoroutineScope(Dispatchers.Default)
        var last = 0L
        scope.launch {
            SyncEngine.progress.collect { p ->
                val now = System.currentTimeMillis()
                if (p.running && now - last > 1500) {
                    last = now
                    try { setForeground(foregroundInfo(p)) } catch (_: Exception) {}
                }
            }
        }
        return try {
            val playlistId = inputData.getString(KEY_PLAYLIST)
            if (playlistId != null) SyncEngine.syncPlaylist(applicationContext, playlistId)
            else SyncEngine.syncAll(applicationContext, onlyAuto = inputData.getBoolean(KEY_AUTO, false))
            Result.success()
        } finally {
            scope.cancel()
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo = foregroundInfo(SyncProgress(running = true))

    private fun foregroundInfo(p: SyncProgress): ForegroundInfo {
        val text = if (p.currentTrack.isNotEmpty()) p.currentTrack else p.message
        val n: Notification = NotificationCompat.Builder(applicationContext, Notifs.CH_SYNC)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(p.playlistTitle.ifEmpty { applicationContext.getString(R.string.notif_sync_title) })
            .setContentText(if (p.total > 0) "${p.done}/${p.total} · $text" else text)
            .setProgress(p.total, p.done, p.total == 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(0, "Стоп", androidx.work.WorkManager.getInstance(applicationContext).createCancelPendingIntent(id))
            .build()
        return if (Build.VERSION.SDK_INT >= 29)
            ForegroundInfo(Notifs.ID_SYNC, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else ForegroundInfo(Notifs.ID_SYNC, n)
    }

    companion object {
        const val KEY_PLAYLIST = "playlist"
        const val KEY_AUTO = "auto"
        private const val UNIQUE_MANUAL = "sync-manual"
        private const val UNIQUE_AUTO = "sync-auto"

        private fun constraints(ctx: Context) = Constraints.Builder()
            .setRequiredNetworkType(if (Settings.get(ctx).wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
            .setRequiresStorageNotLow(true)
            .build()

        /** Ручной запуск: всё или один плейлист. Ограничения сети не применяем — пользователь сам нажал. */
        fun runNow(ctx: Context, playlistId: String? = null) {
            val data = Data.Builder().apply { if (playlistId != null) putString(KEY_PLAYLIST, playlistId) }.build()
            val req = OneTimeWorkRequestBuilder<SyncWorker>()
                .setInputData(data)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(ctx).enqueueUniqueWork(UNIQUE_MANUAL, ExistingWorkPolicy.APPEND_OR_REPLACE, req)
        }

        fun stop(ctx: Context) {
            SyncEngine.cancel()
            WorkManager.getInstance(ctx).cancelUniqueWork(UNIQUE_MANUAL)
        }

        /** Включает/выключает периодическую автосинхронизацию согласно настройкам. */
        fun applyAutoSync(ctx: Context) {
            val wm = WorkManager.getInstance(ctx)
            val s = Settings.get(ctx)
            if (!s.autoSyncEnabled) { wm.cancelUniqueWork(UNIQUE_AUTO); return }
            val req = PeriodicWorkRequestBuilder<SyncWorker>(s.autoSyncHours.toLong(), TimeUnit.HOURS)
                .setInputData(Data.Builder().putBoolean(KEY_AUTO, true).build())
                .setConstraints(constraints(ctx))
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
                .build()
            wm.enqueueUniquePeriodicWork(UNIQUE_AUTO, ExistingPeriodicWorkPolicy.UPDATE, req)
        }
    }
}
