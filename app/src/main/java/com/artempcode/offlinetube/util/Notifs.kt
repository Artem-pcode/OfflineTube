package com.artempcode.offlinetube.util

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build

object Notifs {
    const val CH_SYNC = "sync"
    const val CH_PLAYBACK = "playback"
    const val ID_SYNC = 2001
    const val ID_PLAYBACK = 1001

    fun ensureChannels(ctx: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_SYNC,
            ctx.getString(com.artempcode.offlinetube.R.string.notif_channel_sync), NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(CH_PLAYBACK,
            ctx.getString(com.artempcode.offlinetube.R.string.notif_channel_playback), NotificationManager.IMPORTANCE_LOW))
    }
}
