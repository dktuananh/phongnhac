package dev.musicapp.player

import android.content.Context
import android.net.Uri
import android.os.Bundle
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import dev.musicapp.core.Track
import dev.musicapp.playback.ReplayGainTags
import dev.musicapp.data.MediaStoreScanner
import dev.musicapp.playback.PlaybackCommands
import dev.musicapp.playback.PlayerConnection
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch

data class NowPlaying(
    val mediaId: String,
    val title: String,
    val artist: String?,
    val album: String?,
    val artworkUri: Uri?,
    val albumKey: String?,
    val artistKey: String?,
)

/** Một bài trong hàng đợi. [index] là vị trí trong playlist của player (dùng cho seek/move/remove). */
data class QueueEntry(
    val index: Int,
    val mediaId: String,
    val title: String,
    val artist: String?,
    val artworkUri: Uri?,
    val durationMs: Long,
)

/** Hẹn giờ tắt: [endMs] epoch ms (0 nếu hẹn theo bài), hoặc dừng khi hết bài hiện tại. */
data class SleepTimer(val endMs: Long, val endOfTrack: Boolean)

data class PlayerState(
    val connected: Boolean = false,
    val nowPlaying: NowPlaying? = null,
    val isPlaying: Boolean = false,
    val durationMs: Long = 0,
    val shuffle: Boolean = false,
    val repeatMode: Int = Player.REPEAT_MODE_OFF,
    /** Hàng đợi theo thứ tự sẽ phát (đã tính xáo trộn). */
    val queue: List<QueueEntry> = emptyList(),
    /** Chỉ số playlist của bài đang phát, -1 nếu trống. */
    val currentIndex: Int = -1,
    val sleepTimer: SleepTimer? = null,
)

/** Phía UI của trình phát: bọc MediaController nối tới MusicService. */
class PlayerController(
    private val context: Context,
    private val scope: CoroutineScope,
) {
    private var controller: MediaController? = null
    private var connecting: Job? = null

    private val _state = MutableStateFlow(PlayerState())
    val state: StateFlow<PlayerState> = _state.asStateFlow()

    private var cachedQueue: List<QueueEntry> = emptyList()
    private var sleepTimer: SleepTimer? = null

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            val queueChanged = events.containsAny(
                Player.EVENT_TIMELINE_CHANGED,
                Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED,
            )
            publish(player, rebuildQueue = queueChanged)
        }
    }

    private val sessionListener = object : MediaController.Listener {
        override fun onExtrasChanged(controller: MediaController, extras: Bundle) {
            sleepTimer = extras.toSleepTimer()
            _state.value = _state.value.copy(sleepTimer = sleepTimer)
        }
    }

    /** Kết nối lười: chỉ khi UI mở, để service khởi động một mình không tự nối vào chính nó. */
    fun connect() {
        if (controller != null || connecting?.isActive == true) return
        connecting = scope.launch {
            runCatching { PlayerConnection.connect(context, sessionListener) }.onSuccess { c ->
                controller = c
                sleepTimer = c.sessionExtras.toSleepTimer()
                c.addListener(listener)
                publish(c, rebuildQueue = true)
            }
        }
    }

    // ---------- Phát ----------

    fun play(tracks: List<Track>, startIndex: Int = 0, shuffle: Boolean = false) {
        if (tracks.isEmpty()) return
        withController { c ->
            c.shuffleModeEnabled = shuffle
            val index = if (shuffle) tracks.indices.random() else startIndex.coerceIn(tracks.indices)
            c.setMediaItems(tracks.map { it.toMediaItem() }, index, 0L)
            c.prepare()
            c.play()
        }
    }

    fun togglePlay() = withController {
        if (it.isPlaying) {
            it.pause()
        } else {
            if (it.playbackState == Player.STATE_IDLE) it.prepare()
            if (it.playbackState == Player.STATE_ENDED) it.seekToDefaultPosition(it.currentMediaItemIndex)
            it.play()
        }
    }

    /** Tiếp tục phát (không đảo trạng thái như [togglePlay]); hàng đợi trống → service khôi phục hàng đợi đã lưu. */
    fun resume() = withController {
        if (it.playbackState == Player.STATE_IDLE) it.prepare()
        if (it.playbackState == Player.STATE_ENDED) it.seekToDefaultPosition(it.currentMediaItemIndex)
        it.play()
    }

    fun next() = withController { it.seekToNext() }
    fun previous() = withController { it.seekToPrevious() }
    fun seekTo(positionMs: Long) = withController { it.seekTo(positionMs) }

    fun toggleShuffle() = withController { it.shuffleModeEnabled = !it.shuffleModeEnabled }

    /** Tắt → lặp tất cả → lặp một bài → tắt. */
    fun cycleRepeat() = withController {
        it.repeatMode = nextRepeatMode(it.repeatMode)
    }

    // ---------- Hàng đợi ----------

    /** Chèn ngay sau bài đang phát. Khi đang xáo trộn, vị trí phát do thứ tự xáo trộn quyết định. */
    fun playNext(tracks: List<Track>) = withController { c ->
        if (tracks.isEmpty()) return@withController
        if (c.mediaItemCount == 0) return@withController play(tracks)
        c.addMediaItems(c.currentMediaItemIndex + 1, tracks.map { it.toMediaItem() })
    }

    fun addToQueue(tracks: List<Track>) = withController { c ->
        if (tracks.isEmpty()) return@withController
        if (c.mediaItemCount == 0) return@withController play(tracks)
        c.addMediaItems(tracks.map { it.toMediaItem() })
    }

    /** Phát bài ở vị trí [index] trong playlist. */
    fun skipTo(index: Int) = withController { c ->
        if (index !in 0 until c.mediaItemCount) return@withController
        c.seekToDefaultPosition(index)
        if (c.playbackState == Player.STATE_IDLE) c.prepare()
        c.play()
    }

    fun removeAt(index: Int) = withController { c ->
        if (index in 0 until c.mediaItemCount) c.removeMediaItem(index)
    }

    fun move(from: Int, to: Int) = withController { c ->
        val n = c.mediaItemCount
        if (from in 0 until n && to in 0 until n && from != to) c.moveMediaItem(from, to)
    }

    /** Xoá mọi bài trong hàng đợi trừ bài đang phát. */
    fun clearUpcoming() = withController { c ->
        val current = c.currentMediaItemIndex
        val n = c.mediaItemCount
        if (current + 1 < n) c.removeMediaItems(current + 1, n)
        if (current > 0) c.removeMediaItems(0, current)
    }

    // ---------- Hẹn giờ tắt ----------

    /** [minutes] > 0: dừng sau số phút; [endOfTrack]: dừng khi hết bài; cả hai không → huỷ. */
    fun setSleepTimer(minutes: Int = 0, endOfTrack: Boolean = false) = withController { c ->
        val args = Bundle().apply {
            putInt(PlaybackCommands.ARG_MINUTES, minutes)
            putBoolean(PlaybackCommands.ARG_END_OF_TRACK, endOfTrack)
        }
        c.sendCustomCommand(SessionCommand(PlaybackCommands.SET_SLEEP_TIMER, Bundle.EMPTY), args)
    }

    /** Vị trí phát, cập nhật mỗi [intervalMs] khi có người quan sát. */
    fun positionUpdates(intervalMs: Long = 250): Flow<Long> = flow {
        while (true) {
            emit(controller?.currentPosition ?: 0L)
            delay(intervalMs)
        }
    }

    // ---------- Nội bộ ----------

    private fun withController(action: (MediaController) -> Unit) {
        controller?.let(action) ?: run {
            connect()
            scope.launch {
                connecting?.join()
                controller?.let(action)
            }
        }
    }

    private fun publish(player: Player, rebuildQueue: Boolean) {
        if (rebuildQueue) cachedQueue = player.queueInPlayOrder()
        val item = player.currentMediaItem
        val md = player.mediaMetadata
        val duration = player.duration.takeIf { it != C.TIME_UNSET && it > 0 }
            ?: md.durationMs ?: 0L
        _state.value = PlayerState(
            connected = true,
            nowPlaying = item?.let {
                NowPlaying(
                    mediaId = it.mediaId,
                    title = md.title?.toString().orEmpty(),
                    artist = md.artist?.toString(),
                    album = md.albumTitle?.toString(),
                    artworkUri = md.artworkUri,
                    albumKey = md.extras?.getString(EXTRA_ALBUM_KEY),
                    artistKey = md.extras?.getString(EXTRA_ARTIST_KEY),
                )
            },
            isPlaying = player.isPlaying,
            durationMs = duration,
            shuffle = player.shuffleModeEnabled,
            repeatMode = player.repeatMode,
            queue = cachedQueue,
            currentIndex = if (player.mediaItemCount == 0) -1 else player.currentMediaItemIndex,
            sleepTimer = sleepTimer,
        )
    }

    private fun Player.queueInPlayOrder(): List<QueueEntry> {
        val timeline = currentTimeline
        if (timeline.isEmpty) return emptyList()
        val shuffle = shuffleModeEnabled
        val out = ArrayList<QueueEntry>(timeline.windowCount)
        var i = timeline.getFirstWindowIndex(shuffle)
        while (i != C.INDEX_UNSET && out.size < timeline.windowCount) {
            val item = getMediaItemAt(i)
            val md = item.mediaMetadata
            out += QueueEntry(
                index = i,
                mediaId = item.mediaId,
                title = md.title?.toString().orEmpty(),
                artist = md.artist?.toString(),
                artworkUri = md.artworkUri,
                durationMs = md.durationMs ?: 0L,
            )
            i = timeline.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, shuffle)
        }
        return out
    }

    private fun Bundle.toSleepTimer(): SleepTimer? {
        val end = getLong(PlaybackCommands.EXTRA_SLEEP_END_MS, 0)
        val eot = getBoolean(PlaybackCommands.EXTRA_SLEEP_END_OF_TRACK, false)
        return if (end > 0 || eot) SleepTimer(end, eot) else null
    }
}

private const val EXTRA_ALBUM_KEY = "album_key"
private const val EXTRA_ARTIST_KEY = "artist_key"

fun Track.toMediaItem(): MediaItem =
    MediaItem.Builder()
        .setMediaId(id.toString())
        .setUri(MediaStoreScanner.contentUri(mediaId))
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title)
                .setArtist(artist)
                .setAlbumTitle(album)
                .setAlbumArtist(albumArtist)
                .setTrackNumber(trackNumber?.toInt())
                .setDiscNumber(discNumber?.toInt())
                .setRecordingYear(year?.toInt())
                .setDurationMs(durationMs.toLong().takeIf { it > 0 })
                .setArtworkUri(artwork?.let { Uri.fromFile(File(it)) })
                .setIsPlayable(true)
                .setIsBrowsable(false)
                .setExtras(
                    Bundle().apply {
                        putString(EXTRA_ALBUM_KEY, albumKey)
                        putString(EXTRA_ARTIST_KEY, artistKey)
                        ReplayGainTags(rgTrackGain, rgTrackPeak, rgAlbumGain, rgAlbumPeak).toBundle(this)
                    }
                )
                .build()
        )
        .build()

/** Thứ tự nút lặp: Tắt → Lặp danh sách → Lặp một bài → Tắt. */
fun nextRepeatMode(mode: Int): Int = when (mode) {
    Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
    Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
    else -> Player.REPEAT_MODE_OFF
}
