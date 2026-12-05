package dev.musicapp.player

import dev.musicapp.core.QueueState
import dev.musicapp.data.LibraryRepository
import dev.musicapp.playback.PlayHistory
import dev.musicapp.playback.QueueSnapshot
import dev.musicapp.playback.QueueStore
import dev.musicapp.playback.RestoredQueue

/** Lưu hàng đợi và lượt nghe vào SQLite của lõi Rust. `mediaId` của MediaItem là id bài trong thư viện. */
class LibraryQueueStore(private val library: LibraryRepository) : QueueStore, PlayHistory {

    override suspend fun recordPlay(mediaId: String) {
        mediaId.toLongOrNull()?.let { library.recordPlay(it) }
    }

    override suspend fun save(snapshot: QueueSnapshot) {
        val ids = snapshot.mediaIds.mapNotNull { it.toLongOrNull() }
        library.saveQueue(
            QueueState(
                trackIds = ids,
                index = snapshot.index.coerceIn(0, (ids.size - 1).coerceAtLeast(0)).toUInt(),
                positionMs = snapshot.positionMs.coerceAtLeast(0).toULong(),
                shuffle = snapshot.shuffle,
                repeatMode = snapshot.repeatMode.toUByte(),
            )
        )
    }

    override suspend fun savePosition(index: Int, positionMs: Long) =
        library.saveQueuePosition(index, positionMs)

    override suspend fun restore(): RestoredQueue? {
        val state = library.loadQueue() ?: return null
        val tracks = library.tracksByIds(state.trackIds)
        if (tracks.isEmpty()) return null
        return RestoredQueue(
            items = tracks.map { it.toMediaItem() },
            index = state.index.toInt().coerceIn(tracks.indices),
            positionMs = state.positionMs.toLong(),
            shuffle = state.shuffle,
            repeatMode = state.repeatMode.toInt(),
        )
    }
}
