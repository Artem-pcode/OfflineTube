package com.artempcode.offlinetube

import android.app.Application
import com.artempcode.offlinetube.data.LibraryStore
import com.artempcode.offlinetube.sync.SyncWorker
import com.artempcode.offlinetube.util.Notifs

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Notifs.ensureChannels(this)
        LibraryStore.get(this)
        SyncWorker.applyAutoSync(this)
        // Прогреваем Python/yt-dlp в фоне, чтобы первая синхронизация не ждала запуска интерпретатора
        Thread { runCatching { com.artempcode.offlinetube.sync.Ytdlp.ensureInit(this) } }.start()
    }
}
