package com.artempcode.offlinetube.data

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit

/** Настройки + последнее воспроизведение. SharedPreferences, чтобы читать синхронно из плитки. */
class Settings private constructor(ctx: Context) {
    private val p: SharedPreferences = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var tileAction: TileAction
        get() = runCatching { TileAction.valueOf(p.getString("tile_action", null) ?: "") }
            .getOrDefault(TileAction.RESUME_LAST)
        set(v) = p.edit { putString("tile_action", v.name) }

    var favoritePlaylistId: String?
        get() = p.getString("favorite_playlist", null)
        set(v) = p.edit { putString("favorite_playlist", v) }

    var autoSyncEnabled: Boolean
        get() = p.getBoolean("auto_sync", false)
        set(v) = p.edit { putBoolean("auto_sync", v) }

    var autoSyncHours: Int
        get() = p.getInt("auto_sync_hours", 12)
        set(v) = p.edit { putInt("auto_sync_hours", v) }

    var wifiOnly: Boolean
        get() = p.getBoolean("wifi_only", true)
        set(v) = p.edit { putBoolean("wifi_only", v) }

    var deleteRemoved: Boolean
        get() = p.getBoolean("delete_removed", true)
        set(v) = p.edit { putBoolean("delete_removed", v) }

    var parallelDownloads: Int
        get() = p.getInt("parallel", 3)
        set(v) = p.edit { putInt("parallel", v) }

    /** Качать с cookies сразу (медленнее). Иначе cookies — только запасной вариант, если без них не вышло. */
    var alwaysCookies: Boolean
        get() = p.getBoolean("always_cookies", false)
        set(v) = p.edit { putBoolean("always_cookies", v) }

    // --- прокси ---
    var proxyEnabled: Boolean
        get() = p.getBoolean("proxy_enabled", false)
        set(v) = p.edit { putBoolean("proxy_enabled", v) }

    /** true — прокси только как запасной вариант, когда напрямую не вышло. */
    var proxyFallbackOnly: Boolean
        get() = p.getBoolean("proxy_fallback", false)
        set(v) = p.edit { putBoolean("proxy_fallback", v) }

    var proxyScheme: String
        get() = p.getString("proxy_scheme", "http") ?: "http"
        set(v) = p.edit { putString("proxy_scheme", v) }

    /** "адрес:порт" */
    var proxyHost: String
        get() = p.getString("proxy_host", "") ?: ""
        set(v) = p.edit { putString("proxy_host", v.trim()) }

    var proxyUser: String
        get() = p.getString("proxy_user", "") ?: ""
        set(v) = p.edit { putString("proxy_user", v) }

    var proxyPass: String
        get() = p.getString("proxy_pass", "") ?: ""
        set(v) = p.edit { putString("proxy_pass", v) }

    /** Готовая ссылка вида scheme://user:pass@host:port или null, если прокси выключен/не заполнен. */
    fun proxyUrl(): String? {
        if (!proxyEnabled) return null
        val host = proxyHost.trim().removePrefix("http://").removePrefix("https://")
            .removePrefix("socks5://").removePrefix("socks5h://").trimEnd('/')
        if (host.isEmpty()) return null
        val auth = if (proxyUser.isNotEmpty())
            android.net.Uri.encode(proxyUser) + (if (proxyPass.isNotEmpty()) ":" + android.net.Uri.encode(proxyPass) else "") + "@"
        else ""
        return "$proxyScheme://$auth$host"
    }

    var embedCover: Boolean
        get() = p.getBoolean("embed_cover", true)
        set(v) = p.edit { putBoolean("embed_cover", v) }

    var loggedIn: Boolean
        get() = p.getBoolean("logged_in", false)
        set(v) = p.edit { putBoolean("logged_in", v) }

    // --- последнее воспроизведение (пишет PlaybackService) ---
    var lastPlaylistId: String?
        get() = p.getString("last_playlist", null)
        set(v) = p.edit { putString("last_playlist", v) }

    var lastTrackId: String?
        get() = p.getString("last_track", null)
        set(v) = p.edit { putString("last_track", v) }

    var lastPositionMs: Long
        get() = p.getLong("last_pos", 0L)
        set(v) = p.edit { putLong("last_pos", v) }

    /** Флаг для плитки: играет ли сейчас музыка. */
    var isPlaying: Boolean
        get() = p.getBoolean("is_playing", false)
        set(v) = p.edit { putBoolean("is_playing", v) }

    companion object {
        @Volatile private var instance: Settings? = null
        fun get(context: Context): Settings =
            instance ?: synchronized(this) {
                instance ?: Settings(context.applicationContext).also { instance = it }
            }
    }
}
