package com.artempcode.offlinetube.player

import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import com.artempcode.offlinetube.data.LibraryStore
import com.artempcode.offlinetube.data.Settings
import com.artempcode.offlinetube.data.Track
import com.artempcode.offlinetube.data.TileAction

/** Результат выбора "что играть": очередь + откуда начать + нужно ли перемешивание. */
class Queue(
    val playlistId: String,        // id плейлиста или ALL_ID
    val tracks: List<Track>,
    val startIndex: Int,
    val startPositionMs: Long,
    val shuffle: Boolean,
)

object QueueBuilder {
    const val ALL_ID = "__all__"

    const val KIND_PLAYLIST = "playlist"
    const val KIND_RESUME = "resume"
    const val KIND_FAVORITE = "favorite"
    const val KIND_RANDOM_PLAYLIST = "random_playlist"
    const val KIND_RANDOM_ALL = "random_all"
    const val KIND_TILE = "tile"   // то, что настроено для плитки

    fun kindFor(action: TileAction) = when (action) {
        TileAction.FAVORITE_FROM_START -> KIND_FAVORITE
        TileAction.RESUME_LAST -> KIND_RESUME
        TileAction.RANDOM_PLAYLIST -> KIND_RANDOM_PLAYLIST
        TileAction.RANDOM_ALL -> KIND_RANDOM_ALL
    }

    fun build(
        store: LibraryStore, settings: Settings, kind: String,
        playlistId: String? = null, trackId: String? = null,
    ): Queue? {
        val effectiveKind = if (kind == KIND_TILE) kindFor(settings.tileAction) else kind
        return when (effectiveKind) {
            KIND_PLAYLIST -> playlist(store, playlistId, trackId, shuffle = false)
            KIND_FAVORITE -> favorite(store, settings)
            KIND_RESUME -> resume(store, settings)
            KIND_RANDOM_PLAYLIST -> randomPlaylist(store)
            KIND_RANDOM_ALL -> randomAll(store)
            else -> null
        } ?: fallback(store, settings)
    }

    private fun playlist(store: LibraryStore, id: String?, trackId: String?, shuffle: Boolean): Queue? {
        if (id == null) return null
        if (id == ALL_ID) return randomAll(store, trackId)
        val tracks = store.playableTracks(id)
        if (tracks.isEmpty()) return null
        val idx = trackId?.let { t -> tracks.indexOfFirst { it.id == t } }?.takeIf { it >= 0 } ?: 0
        return Queue(id, tracks, idx, 0L, shuffle)
    }

    private fun favorite(store: LibraryStore, s: Settings): Queue? =
        playlist(store, s.favoritePlaylistId, null, false)

    private fun resume(store: LibraryStore, s: Settings): Queue? {
        val pid = s.lastPlaylistId ?: return null
        val q = if (pid == ALL_ID) randomAll(store, s.lastTrackId) else playlist(store, pid, s.lastTrackId, false)
        if (q == null) return null
        val sameTrack = q.tracks.getOrNull(q.startIndex)?.id == s.lastTrackId
        return Queue(q.playlistId, q.tracks, q.startIndex, if (sameTrack) s.lastPositionMs else 0L, q.shuffle)
    }

    private fun randomPlaylist(store: LibraryStore): Queue? {
        val candidates = store.snapshot.playlists.filter { store.playableTracks(it.id).isNotEmpty() }
        val pl = candidates.randomOrNull() ?: return null
        return playlist(store, pl.id, null, false)
    }

    private fun randomAll(store: LibraryStore, trackId: String? = null): Queue? {
        // Стабильный порядок + shuffle внутри плеера: тогда "следующий/предыдущий" ведут себя предсказуемо
        val tracks = store.allPlayableTracks().sortedBy { it.id }
        if (tracks.isEmpty()) return null
        val idx = trackId?.let { t -> tracks.indexOfFirst { it.id == t } }?.takeIf { it >= 0 } ?: tracks.indices.random()
        return Queue(ALL_ID, tracks, idx, 0L, true)
    }

    /** Если выбранное действие невозможно (нет любимого плейлиста и т.п.) — играем хоть что-нибудь. */
    private fun fallback(store: LibraryStore, s: Settings): Queue? =
        favorite(store, s) ?: randomPlaylist(store) ?: randomAll(store)

    fun toItem(store: LibraryStore, t: Track): MediaItem =
        MediaItem.Builder()
            .setMediaId(t.id)
            .setUri(Uri.fromFile(store.trackFile(t.id)))
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(t.title)
                    .setArtist(t.artist)
                    .setIsPlayable(true)
                    .build()
            ).build()
}
