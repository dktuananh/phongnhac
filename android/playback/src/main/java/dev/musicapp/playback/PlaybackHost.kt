package dev.musicapp.playback

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.MediaItem
import androidx.media3.session.MediaSession

/** Trạng thái hàng đợi cần lưu (id = `MediaItem.mediaId`). */
data class QueueSnapshot(
    val mediaIds: List<String>,
    val index: Int,
    val positionMs: Long,
    val shuffle: Boolean,
    val repeatMode: Int,
)

/** Hàng đợi khôi phục, đã dựng lại thành MediaItem. */
data class RestoredQueue(
    val items: List<MediaItem>,
    val index: Int,
    val positionMs: Long,
    val shuffle: Boolean,
    val repeatMode: Int,
)

/** Nơi lưu hàng đợi. Module app cài đặt (bằng lõi Rust); module playback không phụ thuộc Rust. */
interface QueueStore {
    suspend fun save(snapshot: QueueSnapshot)
    suspend fun savePosition(index: Int, positionMs: Long)
    suspend fun restore(): RestoredQueue?
}

/** Ghi lượt nghe (cho "Nghe gần đây"/"Nghe nhiều"). */
fun interface PlayHistory {
    /** Gọi khi bài `mediaId` đã phát đủ lâu (30 s hoặc nửa bài nếu bài ngắn hơn 1 phút). */
    suspend fun recordPlay(mediaId: String)
}

/**
 * Cây duyệt thư viện cho Android Auto và các trình duyệt media khác. Module app cài đặt bằng lõi Rust.
 * Mục duyệt được có `isBrowsable`; mục phát được chỉ cần `mediaId` — [resolve] đổi thành hàng đợi có URI.
 */
interface MediaCatalog {
    /** Mục gốc (không có con trực tiếp ở đây; xem [children] với [ROOT_ID]). */
    fun root(): MediaItem

    /** Con của một mục duyệt được; null nếu không có mục đó. */
    suspend fun children(parentId: String): List<MediaItem>?

    suspend fun item(mediaId: String): MediaItem?

    suspend fun search(query: String): List<MediaItem>

    /**
     * Hàng đợi để phát khi trình duyệt chọn [item]: bài trong một danh sách → cả danh sách, bắt đầu từ bài đó;
     * item chỉ có `requestMetadata.searchQuery` (lệnh giọng nói) → kết quả tìm, query rỗng → phát ngẫu nhiên tất cả.
     */
    @OptIn(UnstableApi::class) // MediaItemsWithStartPosition
    suspend fun resolve(item: MediaItem): MediaSession.MediaItemsWithStartPosition?

    companion object {
        const val ROOT_ID = "root"
    }
}

/** `Application` cài đặt interface này để cung cấp phụ thuộc cho [MusicService]. */
interface PlaybackHost {
    val queueStore: QueueStore
    val playHistory: PlayHistory
    val catalog: MediaCatalog
}

/** Lệnh tuỳ chỉnh giữa UI và [MusicService]. */
object PlaybackCommands {
    /** Đặt hẹn giờ tắt. Args: [ARG_MINUTES] (0 = huỷ) hoặc [ARG_END_OF_TRACK]. */
    const val SET_SLEEP_TIMER = "dev.musicapp.SET_SLEEP_TIMER"
    const val ARG_MINUTES = "minutes"
    const val ARG_END_OF_TRACK = "end_of_track"

    /** Session extras: thời điểm (epoch ms) hẹn giờ sẽ dừng, 0 = không hẹn. */
    const val EXTRA_SLEEP_END_MS = "sleep_end_ms"
    /** Session extras: true nếu đang hẹn dừng khi hết bài hiện tại. */
    const val EXTRA_SLEEP_END_OF_TRACK = "sleep_end_of_track"
}
