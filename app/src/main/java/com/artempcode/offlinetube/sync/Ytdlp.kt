package com.artempcode.offlinetube.sync

import android.content.Context
import android.net.Uri
import com.artempcode.offlinetube.data.RemoteEntry
import com.artempcode.offlinetube.data.Settings
import com.artempcode.offlinetube.data.RemotePlaylist
import com.artempcode.offlinetube.util.Cookies
import com.chaquo.python.PyObject
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.yausername.youtubedl_common.utils.ZipUtils
import java.io.File
import java.util.function.DoubleConsumer

/**
 * yt-dlp запускается прямо в процессе приложения через Chaquopy (см. python/ytbridge.py).
 * ffmpeg — отдельный бинарник из модуля ffmpeg (libffmpeg.so), его вызывает Python-мост.
 * Всё общение с yt-dlp сосредоточено здесь.
 */
object Ytdlp {
    @Volatile private var inited = false

    /** Тяжёлая инициализация (запуск Python + распаковка ffmpeg). Вызывать вне главного потока. */
    @Synchronized
    fun ensureInit(ctx: Context) {
        if (inited) return
        val app = ctx.applicationContext
        if (!Python.isStarted()) Python.start(AndroidPlatform(app))

        val nativeDir = File(app.applicationInfo.nativeLibraryDir)
        val ffmpegBin = File(nativeDir, "libffmpeg.so")
        val ffmpegZip = File(nativeDir, "libffmpeg.zip.so")
        val pkgDir = File(app.noBackupFilesDir, "ffmpeg-pkg")
        val stamp = File(app.noBackupFilesDir, "ffmpeg-pkg.stamp")
        val ver = ffmpegZip.length().toString()
        if (!pkgDir.exists() || !stamp.exists() || stamp.readText() != ver) {
            pkgDir.deleteRecursively()
            pkgDir.mkdirs()
            ZipUtils.unzip(ffmpegZip, pkgDir)
            stamp.writeText(ver)
        }
        // libc++_shared.so лежит в nativeLibraryDir (кладём свою копию в jniLibs) — добавляем его в путь поиска
        val ld = listOf(File(pkgDir, "usr/lib"), nativeDir).joinToString(":") { it.absolutePath }

        bridge().callAttr(
            "configure",
            app.filesDir.absolutePath,
            File(app.cacheDir, "ytdlp").absolutePath,
            ffmpegBin.absolutePath,
            ld,
        )
        inited = true
    }

    private fun bridge(): PyObject = Python.getInstance().getModule("ytbridge")

    @Volatile private var ffmpegChecked = false

    /** null — ffmpeg запускается; иначе текст проблемы. Результат "ок" запоминается. */
    fun ffmpegProblem(ctx: Context): String? {
        if (ffmpegChecked) return null
        ensureInit(ctx)
        val err = bridge().callAttr("ffmpeg_check").toString()
        if (err.isEmpty()) { ffmpegChecked = true; return null }
        return err
    }

    /** Обновляет yt-dlp до master-сборки. Возвращает установленную версию. */
    fun update(ctx: Context): String {
        ensureInit(ctx)
        return bridge().callAttr("update", "master", Settings.get(ctx).proxyUrl()).toString()
    }

    fun version(ctx: Context): String = try {
        ensureInit(ctx)
        bridge().callAttr("version").toString()
    } catch (e: Exception) { "?" }

    // ---------------------------------------------------------------- плейлисты

    /** Достаёт id плейлиста из ссылки (playlist?list=..., watch?v=..&list=..., music.youtube.com/...). */
    fun playlistIdFromUrl(url: String): String? {
        val u = Uri.parse(url.trim())
        return u.getQueryParameter("list")?.takeIf { it.isNotBlank() }
    }

    fun canonicalPlaylistUrl(id: String) = "https://www.youtube.com/playlist?list=$id"

    class PlaylistInfo(val title: String, val owner: String, val entries: List<RemoteEntry>)

    private fun flat(ctx: Context, url: String, useCookies: Boolean): JsonObject {
        ensureInit(ctx)
        val cookies = if (useCookies && Cookies.exists(ctx)) Cookies.file(ctx).absolutePath else null
        val st = Settings.get(ctx)
        val proxy = st.proxyUrl()
        fun run(px: String?): JsonObject =
            JsonParser.parseString(bridge().callAttr("extract_flat", url, cookies, px).toString()).asJsonObject
        return when {
            proxy == null -> run(null)
            !st.proxyFallbackOnly -> run(proxy)
            else -> try { run(null) } catch (e: Exception) { run(proxy) }
        }
    }

    /** Список треков плейлиста в порядке YouTube (flat — быстро, без запросов по каждому видео). */
    fun fetchPlaylist(ctx: Context, playlistUrl: String, useCookies: Boolean): PlaylistInfo {
        val root = flat(ctx, playlistUrl, useCookies)
        val title = root.str("title") ?: "Playlist"
        val owner = root.str("uploader") ?: ""
        val seen = HashSet<String>()
        val entries = ArrayList<RemoteEntry>()
        val arr = root.getAsJsonArray("entries")
        if (arr != null) for (el in arr) {
            if (!el.isJsonObject) continue
            val e = el.asJsonObject
            val id = e.str("id") ?: continue
            val t = e.str("title") ?: ""
            if (t == "[Private video]" || t == "[Deleted video]" || t.isBlank()) continue
            if (!seen.add(id)) continue
            val dur = e.get("duration")?.takeIf { !it.isJsonNull }?.asDouble?.toInt() ?: 0
            val (artist, name) = splitTitle(t, e.str("uploader") ?: e.str("channel") ?: "")
            entries += RemoteEntry(id, name, artist, dur)
        }
        return PlaylistInfo(title, owner, entries)
    }

    /** Плейлисты аккаунта (нужны cookies). Плюс системные "Понравившиеся" (LL) и "Смотреть позже" (WL). */
    fun fetchAccountPlaylists(ctx: Context): List<RemotePlaylist> {
        val result = LinkedHashMap<String, RemotePlaylist>()
        result["LL"] = RemotePlaylist("LL", "Понравившиеся (Liked videos)", canonicalPlaylistUrl("LL"))
        result["WL"] = RemotePlaylist("WL", "Смотреть позже (Watch later)", canonicalPlaylistUrl("WL"))
        var lastError: Exception? = null
        var gotAny = false
        for (feed in listOf("https://www.youtube.com/feed/playlists", "https://www.youtube.com/feed/library")) {
            try {
                val arr = flat(ctx, feed, true).getAsJsonArray("entries") ?: continue
                for (el in arr) {
                    if (!el.isJsonObject) continue
                    val e = el.asJsonObject
                    val url = e.str("url") ?: continue
                    val id = playlistIdFromUrl(url) ?: e.str("id") ?: continue
                    if (id.length < 10 && id != "LL" && id != "WL") continue
                    val title = e.str("title") ?: id
                    result.putIfAbsent(id, RemotePlaylist(id, title, canonicalPlaylistUrl(id)))
                    gotAny = true
                }
                if (gotAny) break
            } catch (e: Exception) {
                lastError = e
            }
        }
        if (!gotAny && lastError != null) throw lastError
        return result.values.toList()
    }

    // ---------------------------------------------------------------- скачивание

    /** Скачивает дорожку в MP3: [musicDir]/<id>.mp3. Бросает исключение при неудаче или отмене. */
    fun downloadMp3(
        ctx: Context,
        entry: RemoteEntry,
        musicDir: File,
        embedCover: Boolean,
        withCookies: Boolean,
        proxy: String?,
        processId: String,
        onProgress: (Float) -> Unit,
    ) {
        ensureInit(ctx)
        val cookies = if (withCookies && Cookies.exists(ctx)) Cookies.file(ctx).absolutePath else null
        val qjs = File(ctx.applicationInfo.nativeLibraryDir, "libqjs.so").takeIf { it.exists() }?.absolutePath
        bridge().callAttr(
            "download",
            entry.id,
            musicDir.absolutePath,
            entry.title,
            entry.artist,
            embedCover,
            processId,
            DoubleConsumer { onProgress(it.toFloat()) },
            cookies,
            qjs,
            proxy,
        )
        if (!File(musicDir, "${entry.id}.mp3").exists()) error("mp3 не создан для ${entry.id}")
    }

    /** Отчёт о состоянии ffmpeg / quickjs / извлечения форматов. Тяжёлый — вызывать вне главного потока. */
    fun diagnose(ctx: Context, videoId: String): String {
        ensureInit(ctx)
        val cookies = if (Cookies.exists(ctx)) Cookies.file(ctx).absolutePath else null
        val qjs = File(ctx.applicationInfo.nativeLibraryDir, "libqjs.so").takeIf { it.exists() }?.absolutePath
        return bridge().callAttr("diagnose", videoId, cookies, qjs, Settings.get(ctx).proxyUrl()).toString()
    }

    fun cancel(processId: String) {
        try { bridge().callAttr("cancel", processId) } catch (_: Exception) {}
    }

    // ---------------------------------------------------------------- утилиты

    private fun JsonObject.str(key: String): String? =
        get(key)?.takeIf { !it.isJsonNull && it.isJsonPrimitive }?.asString

    /** "Исполнитель - Название" → (исполнитель, название); иначе исполнитель = канал без " - Topic". */
    private fun splitTitle(title: String, channel: String): Pair<String, String> {
        val cleanChannel = channel.removeSuffix(" - Topic").trim()
        val idx = title.indexOf(" - ")
        return if (idx in 1 until title.length - 3)
            title.substring(0, idx).trim() to title.substring(idx + 3).trim()
        else cleanChannel to title
    }
}
