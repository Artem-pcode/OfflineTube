package com.artempcode.offlinetube.data

/** Один скачанный трек. Файл лежит в music/<id>.mp3 и общий для всех плейлистов. */
data class Track(
    val id: String,
    val title: String,
    val artist: String,
    val durationSec: Int,
    val file: String,
)

/**
 * Плейлист.
 *  order       — ЛОКАЛЬНЫЙ порядок (его видит и проигрывает плеер, его меняет пользователь)
 *  remoteOrder — последний известный порядок на YouTube (нужен для "сбросить как на YouTube")
 *  customOrder — true, если пользователь менял порядок вручную: тогда синхронизация его не трогает
 */
data class Playlist(
    val id: String,
    val title: String,
    val url: String,
    val owner: String = "",
    val order: List<String> = emptyList(),
    val remoteOrder: List<String> = emptyList(),
    val customOrder: Boolean = false,
    val autoSync: Boolean = true,
    val lastSyncMs: Long = 0L,
    val remoteCount: Int = 0,
    val fromAccount: Boolean = false,
)

data class LibraryData(
    val playlists: List<Playlist> = emptyList(),
    val tracks: Map<String, Track> = emptyMap(),
)

/** Плейлист, найденный в аккаунте YouTube (ещё не добавленный в библиотеку). */
data class RemotePlaylist(val id: String, val title: String, val url: String)

/** Элемент плейлиста на YouTube (flat-playlist). */
data class RemoteEntry(val id: String, val title: String, val artist: String, val durationSec: Int)

enum class TileAction {
    FAVORITE_FROM_START,   // любимый плейлист с начала
    RESUME_LAST,           // продолжить с последнего трека
    RANDOM_PLAYLIST,       // случайный плейлист
    RANDOM_ALL,            // случайная музыка из всех плейлистов
}
