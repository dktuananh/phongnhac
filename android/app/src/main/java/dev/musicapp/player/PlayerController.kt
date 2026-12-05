package dev.musicapp.player

import android.content.Context
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import dev.musicapp.core.Track
import dev.musicapp.data.MediaStoreScanner
import dev.musicapp.playback.PlayerConnection
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class NowPlaying(
    val mediaId: String,
    val title: String,
    val artist: String?,
    val artworkUri: Uri?,
)

data class PlayerState(
    val connected: Boolean = false,
    val nowPlaying: NowPlaying? = null,
    val isPlaying: Boolean = false,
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

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = publish(player)
    }

    /** Kết nối lười: chỉ khi UI mở, để service khởi động một mình không tự nối vào chính nó. */
    fun connect() {
        if (controller != null || connecting?.isActive == true) return
        connecting = scope.launch {
            runCatching { PlayerConnection.connect(context) }.onSuccess { c ->
                controller = c
                c.addListener(listener)
                publish(c)
            }
        }
    }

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

    fun togglePlay() = withController { if (it.isPlaying) it.pause() else it.play() }
    fun next() = withController { it.seekToNext() }
    fun previous() = withController { it.seekToPrevious() }

    private fun withController(action: (MediaController) -> Unit) {
        controller?.let(action) ?: run {
            connect()
            scope.launch {
                connecting?.join()
                controller?.let(action)
            }
        }
    }

    private fun publish(player: Player) {
        val item = player.currentMediaItem
        val md = player.mediaMetadata
        _state.value = PlayerState(
            connected = true,
            nowPlaying = item?.let {
                NowPlaying(
                    mediaId = it.mediaId,
                    title = md.title?.toString().orEmpty(),
                    artist = md.artist?.toString(),
                    artworkUri = md.artworkUri,
                )
            },
            isPlaying = player.isPlaying,
        )
    }
}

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
                .setArtworkUri(artwork?.let { Uri.fromFile(File(it)) })
                .setIsPlayable(true)
                .setIsBrowsable(false)
                .build()
        )
        .build()
