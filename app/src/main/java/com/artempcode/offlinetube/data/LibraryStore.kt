package com.artempcode.offlinetube.data

import android.content.Context
import android.util.Log
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.util.concurrent.Executors

/**
 * Хранилище библиотеки в одном JSON-файле. Ленивая синглтон-инициализация:
 * работает из любого места (плитка, сервис, воркер), даже если Application ещё не успел ничего прогреть.
 */
class LibraryStore private constructor(private val appContext: Context) {

    private val gson = Gson()
    private val jsonFile = File(appContext.filesDir, "library.json")
    private val io = Executors.newSingleThreadExecutor()
    private val _state = MutableStateFlow(load())
    val state: StateFlow<LibraryData> = _state

    val musicDir: File = (appContext.getExternalFilesDir(android.os.Environment.DIRECTORY_MUSIC)
        ?: File(appContext.filesDir, "music")).also { it.mkdirs() }

    fun trackFile(id: String) = File(musicDir, "$id.mp3")

    val snapshot: LibraryData get() = _state.value

    @Synchronized
    fun update(block: (LibraryData) -> LibraryData) {
        val next = block(_state.value)
        _state.value = next
        val json = gson.toJson(next)
        io.execute {
            try {
                val tmp = File(jsonFile.parentFile, "library.json.tmp")
                tmp.writeText(json)
                if (!tmp.renameTo(jsonFile)) { jsonFile.writeText(json); tmp.delete() }
            } catch (e: Exception) {
                Log.e(TAG, "save failed", e)
            }
        }
    }

    fun playlist(id: String): Playlist? = snapshot.playlists.firstOrNull { it.id == id }

    /** Проигрываемые треки плейлиста в локальном порядке (только те, чей mp3 реально лежит на диске). */
    fun playableTracks(playlistId: String): List<Track> {
        val data = snapshot
        val pl = data.playlists.firstOrNull { it.id == playlistId } ?: return emptyList()
        return pl.order.mapNotNull { data.tracks[it] }.filter { trackFile(it.id).exists() }
    }

    fun allPlayableTracks(): List<Track> =
        snapshot.tracks.values.filter { trackFile(it.id).exists() }

    private fun load(): LibraryData {
        if (!jsonFile.exists()) return LibraryData()
        return try {
            val type = object : TypeToken<LibraryData>() {}.type
            sanitize(gson.fromJson<LibraryData>(jsonFile.readText(), type))
        } catch (e: Exception) {
            Log.e(TAG, "load failed", e)
            LibraryData()
        }
    }

    // Gson не вызывает конструкторы Kotlin => значения по умолчанию не применяются, чиним null'ы
    @Suppress("SENSELESS_COMPARISON", "USELESS_ELVIS")
    private fun sanitize(d: LibraryData?): LibraryData {
        if (d == null) return LibraryData()
        val pls = (d.playlists ?: emptyList()).map {
            it.copy(
                order = it.order ?: emptyList(),
                remoteOrder = it.remoteOrder ?: emptyList(),
                owner = it.owner ?: "",
            )
        }
        return LibraryData(pls, d.tracks ?: emptyMap())
    }

    companion object {
        private const val TAG = "LibraryStore"
        @Volatile private var instance: LibraryStore? = null
        fun get(context: Context): LibraryStore =
            instance ?: synchronized(this) {
                instance ?: LibraryStore(context.applicationContext).also { instance = it }
            }
    }
}
