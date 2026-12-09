package dev.musicapp.player

import android.os.Bundle
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaConstants
import androidx.media3.session.MediaSession
import dev.musicapp.core.Track
import dev.musicapp.core.TrackSort
import dev.musicapp.data.ArtworkProvider
import dev.musicapp.data.LibraryRepository
import dev.musicapp.playback.MediaCatalog
import dev.musicapp.ui.components.UNKNOWN_ARTIST

/**
 * Cây thư viện cho Android Auto:
 * gốc → Playlist (Yêu thích, Nghe gần đây, Nghe nhiều, playlist), Album, Nghệ sĩ, Bài hát (kèm "Phát ngẫu nhiên").
 *
 * Mã mục: "playlists", "playlist:<id>", "smart:<favorites|recent|most>", "albums", "album:<key>", "artists",
 * "artist:<key>", "tracks", "shuffle_all". Bài trong một danh sách: "<mã danh sách>|<id bài>" —
 * chọn bài sẽ phát cả danh sách bắt đầu từ bài đó. Hàng đợi vẫn dùng `mediaId` = id bài (như trong app).
 */
@OptIn(UnstableApi::class) // MediaItemsWithStartPosition, MediaConstants
class LibraryCatalog(private val library: LibraryRepository) : MediaCatalog {

    // Media3 tự báo "hỗ trợ tìm kiếm" cho Auto (session có lệnh tìm kiếm).
    override fun root(): MediaItem = browsable(MediaCatalog.ROOT_ID, "Thư viện")

    override suspend fun children(parentId: String): List<MediaItem>? = when {
        parentId == MediaCatalog.ROOT_ID -> listOf(
            browsable(PLAYLISTS, "Playlist", style = LIST),
            browsable(ALBUMS, "Album", style = GRID),
            browsable(ARTISTS, "Nghệ sĩ", style = LIST),
            browsable(TRACKS, "Bài hát", style = LIST),
        )
        parentId == PLAYLISTS -> buildList {
            add(browsable("$SMART:favorites", "Yêu thích"))
            add(browsable("$SMART:recent", "Nghe gần đây"))
            add(browsable("$SMART:most", "Nghe nhiều"))
            library.playlists().forEach {
                add(browsable("$PLAYLIST:${it.id}", it.name, subtitle = "${it.trackCount} bài", artwork = it.artwork))
            }
        }
        parentId == ALBUMS -> library.albums().map {
            browsable("$ALBUM:${it.key}", it.title ?: "Không rõ album", subtitle = it.artist, artwork = it.artwork)
        }
        parentId == ARTISTS -> library.artists().map {
            browsable("$ARTIST:${it.key}", it.name ?: UNKNOWN_ARTIST, subtitle = "${it.trackCount} bài", artwork = it.artwork)
        }
        parentId == TRACKS -> listOf(shuffleItem()) + playable(TRACKS, tracksOf(TRACKS).orEmpty())
        else -> tracksOf(parentId)?.let { playable(parentId, it) }
    }

    override suspend fun item(mediaId: String): MediaItem? {
        if (mediaId == MediaCatalog.ROOT_ID) return root()
        if (mediaId == SHUFFLE_ALL) return shuffleItem()
        val (parent, trackId) = splitTrackId(mediaId) ?: return null
        return library.tracksByIds(listOf(trackId)).firstOrNull()?.let { playableItem(parent, it) }
    }

    override suspend fun search(query: String): List<MediaItem> =
        playable(SEARCH, library.searchAll(query, limit = 50).tracks)

    override suspend fun resolve(item: MediaItem): MediaSession.MediaItemsWithStartPosition? {
        val id = item.mediaId
        if (id == SHUFFLE_ALL) return shuffleAll()
        if (id.isEmpty() || id == MediaItem.DEFAULT_MEDIA_ID) {
            // Lệnh giọng nói: "Phát <tên bài> trên Phòng nhạc".
            val query = item.requestMetadata.searchQuery?.trim().orEmpty()
            if (query.isEmpty()) return shuffleAll()
            val found = library.searchAll(query, limit = 50).tracks
            if (found.isEmpty()) return null
            return MediaSession.MediaItemsWithStartPosition(found.map { it.toMediaItem() }, 0, 0)
        }
        val (parent, trackId) = splitTrackId(id) ?: return null
        val tracks = if (parent == SEARCH) library.tracksByIds(listOf(trackId)) else tracksOf(parent) ?: return null
        val index = tracks.indexOfFirst { it.id == trackId }.coerceAtLeast(0)
        if (tracks.isEmpty()) return null
        return MediaSession.MediaItemsWithStartPosition(tracks.map { it.toMediaItem() }, index, 0)
    }

    // ---------- Nội bộ ----------

    /** Auto lấy danh sách lớn theo trang: giữ lại danh sách vừa tải một lúc để khỏi truy vấn lại mỗi trang. */
    private var cache: Triple<String, Long, List<Track>>? = null

    private suspend fun tracksOf(parentId: String): List<Track>? {
        cache?.let { (id, at, list) ->
            if (id == parentId && SystemClock.elapsedRealtime() - at < CACHE_MS) return list
        }
        val list = when {
            parentId == TRACKS -> library.tracks(TrackSort.TITLE)
            parentId == "$SMART:favorites" -> library.favoriteTracks()
            parentId == "$SMART:recent" -> library.recentTracks()
            parentId == "$SMART:most" -> library.mostPlayed()
            parentId.startsWith("$PLAYLIST:") ->
                parentId.substringAfter(':').toLongOrNull()?.let { id -> library.playlistItems(id).map { it.track } }
            parentId.startsWith("$ALBUM:") -> library.albumTracks(parentId.substringAfter(':'))
            parentId.startsWith("$ARTIST:") -> library.artistTracks(parentId.substringAfter(':'))
            else -> null
        } ?: return null
        cache = Triple(parentId, SystemClock.elapsedRealtime(), list)
        return list
    }

    private suspend fun shuffleAll(): MediaSession.MediaItemsWithStartPosition? {
        val all = library.tracks(TrackSort.TITLE)
        if (all.isEmpty()) return null
        return MediaSession.MediaItemsWithStartPosition(all.shuffled().map { it.toMediaItem() }, 0, 0)
    }

    private fun splitTrackId(mediaId: String): Pair<String, Long>? {
        val parent = mediaId.substringBeforeLast('|', missingDelimiterValue = "")
        val id = mediaId.substringAfterLast('|').toLongOrNull() ?: return null
        return if (parent.isEmpty()) null else parent to id
    }

    private fun playable(parentId: String, tracks: List<Track>) = tracks.map { playableItem(parentId, it) }

    private fun playableItem(parentId: String, t: Track): MediaItem =
        MediaItem.Builder()
            .setMediaId("$parentId|${t.id}")
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(t.title)
                    .setArtist(t.artist ?: UNKNOWN_ARTIST)
                    .setAlbumTitle(t.album)
                    .setDurationMs(t.durationMs.toLong().takeIf { it > 0 })
                    .setArtworkUri(ArtworkProvider.uriFor(t.artwork))
                    .setIsBrowsable(false)
                    .setIsPlayable(true)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                    .build()
            )
            .build()

    private fun shuffleItem(): MediaItem =
        MediaItem.Builder()
            .setMediaId(SHUFFLE_ALL)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle("Phát ngẫu nhiên tất cả")
                    .setIsBrowsable(false)
                    .setIsPlayable(true)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_PLAYLIST)
                    .build()
            )
            .build()

    private fun browsable(
        id: String,
        title: String,
        subtitle: String? = null,
        artwork: String? = null,
        style: Int? = null,
    ): MediaItem {
        // Kiểu hiển thị các mục con trên Auto.
        val bundle = style?.let {
            Bundle().apply {
                putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE, it)
                putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE, LIST)
            }
        }
        return MediaItem.Builder()
            .setMediaId(id)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setSubtitle(subtitle)
                    .setArtist(subtitle)
                    .setArtworkUri(ArtworkProvider.uriFor(artwork))
                    .setIsBrowsable(true)
                    .setIsPlayable(false)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
                    .setExtras(bundle)
                    .build()
            )
            .build()
    }

    private companion object {
        const val PLAYLISTS = "playlists"
        const val PLAYLIST = "playlist"
        const val SMART = "smart"
        const val ALBUMS = "albums"
        const val ALBUM = "album"
        const val ARTISTS = "artists"
        const val ARTIST = "artist"
        const val TRACKS = "tracks"
        const val SEARCH = "search"
        const val SHUFFLE_ALL = "shuffle_all"
        const val CACHE_MS = 60_000L
        const val LIST = MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM
        const val GRID = MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM
    }
}
