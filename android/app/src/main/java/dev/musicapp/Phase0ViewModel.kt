package dev.musicapp

import android.app.Application
import android.media.MediaMetadataRetriever
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import dev.musicapp.core.MusicLibrary
import dev.musicapp.core.ScanReport
import dev.musicapp.core.coreVersion
import dev.musicapp.core.foldForSearch
import dev.musicapp.core.scanTags
import dev.musicapp.playback.PlayerConnection
import java.io.File
import kotlin.coroutines.cancellation.CancellationException
import kotlin.system.measureTimeMillis
import kotlin.time.measureTimedValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class BenchmarkResult(
    val files: Int,
    val rustMs: Long,
    val rustOk: Int,
    val rustFailed: Int,
    val rustThreads: Int,
    val firstFailure: String?,
    val retrieverFiles: Int,
    val retrieverMs: Long,
) {
    val rustPerFileMs: Double get() = if (files == 0) 0.0 else rustMs.toDouble() / files
    val retrieverPerFileMs: Double
        get() = if (retrieverFiles == 0) 0.0 else retrieverMs.toDouble() / retrieverFiles
}

data class Phase0State(
    val coreVersion: String = "",
    val hasPermission: Boolean = false,
    val busy: String? = null,
    val error: String? = null,
    val tracks: List<LocalTrack> = emptyList(),
    val mediaStoreMs: Long? = null,
    val benchmark: BenchmarkResult? = null,
    val dbResult: String? = null,
    val query: String = "",
    val queryTokens: List<String> = emptyList(),
    val playerReady: Boolean = false,
    val nowPlaying: String? = null,
    val isPlaying: Boolean = false,
)

/**
 * Màn hình thử nghiệm Giai đoạn 0:
 * 1. đọc MediaStore, 2. benchmark đọc tag Rust (lofty) vs MediaMetadataRetriever,
 * 3. ghi SQLite qua Rust, 4. phát nhạc qua MusicService, 5. tìm kiếm bỏ dấu.
 */
class Phase0ViewModel(app: Application) : AndroidViewModel(app) {

    private val _state = MutableStateFlow(
        Phase0State(
            coreVersion = runCatching { coreVersion() }
                .getOrElse { "KHÔNG tải được libmusiccore: ${it.message}" },
        )
    )
    val state: StateFlow<Phase0State> = _state.asStateFlow()

    private var controller: MediaController? = null
    private var library: MusicLibrary? = null
    private var lastReport: ScanReport? = null

    private val playerListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = syncPlayer(player)
    }

    init {
        viewModelScope.launch {
            runCatching { PlayerConnection.connect(getApplication()) }
                .onSuccess { c ->
                    controller = c
                    c.addListener(playerListener)
                    syncPlayer(c)
                    _state.update { it.copy(playerReady = true) }
                }
                .onFailure { e ->
                    _state.update { it.copy(error = "Không kết nối được MusicService: ${e.message}") }
                }
        }
    }

    fun onPermissionResult(granted: Boolean) {
        _state.update { it.copy(hasPermission = granted) }
        if (granted && _state.value.tracks.isEmpty()) loadMediaStore()
    }

    fun loadMediaStore() = runBusy("Đang đọc MediaStore…") {
        val (tracks, elapsed) = measureTimedValue {
            withContext(Dispatchers.IO) { MediaStoreSource.load(getApplication()) }
        }
        val keyed = withContext(Dispatchers.Default) {
            tracks.map { it.copy(searchKey = foldForSearch("${it.title} ${it.artist} ${it.album}")) }
        }
        _state.update { it.copy(tracks = keyed, mediaStoreMs = elapsed.inWholeMilliseconds) }
    }

    fun runBenchmark() = runBusy("Đang đọc tag (Rust rồi Android)…") {
        val paths = _state.value.tracks.map { it.path }
        check(paths.isNotEmpty()) { "Chưa có bài nào — hãy quét MediaStore trước" }

        val report = withContext(Dispatchers.Default) { scanTags(paths) }
        lastReport = report

        val sample = paths.take(RETRIEVER_SAMPLE)
        val retrieverMs = withContext(Dispatchers.Default) {
            measureTimeMillis { sample.forEach(::readWithRetriever) }
        }

        _state.update {
            it.copy(
                benchmark = BenchmarkResult(
                    files = paths.size,
                    rustMs = report.elapsedMs.toLong(),
                    rustOk = report.tracks.size,
                    rustFailed = report.failures.size,
                    rustThreads = report.threads.toInt(),
                    firstFailure = report.failures.firstOrNull()?.let { f -> "${f.path}: ${f.reason}" },
                    retrieverFiles = sample.size,
                    retrieverMs = retrieverMs,
                )
            )
        }
    }

    fun saveToDb() = runBusy("Đang ghi SQLite…") {
        val report = checkNotNull(lastReport) { "Hãy chạy benchmark trước để có dữ liệu tag" }
        val message = withContext(Dispatchers.IO) {
            val lib = library ?: MusicLibrary.open(
                File(getApplication<Application>().filesDir, "library.db").path
            ).also { library = it }
            val (written, elapsed) = measureTimedValue { lib.upsertTracks(report.tracks) }
            "Đã ghi $written bài trong ${elapsed.inWholeMilliseconds} ms · DB có ${lib.trackCount()} bài"
        }
        _state.update { it.copy(dbResult = message) }
    }

    fun onQueryChange(query: String) {
        val tokens = foldForSearch(query).split(' ').filter { it.isNotBlank() }
        _state.update { it.copy(query = query, queryTokens = tokens) }
    }

    fun play(track: LocalTrack, queue: List<LocalTrack>) {
        val c = controller ?: return
        val index = queue.indexOfFirst { it.id == track.id }.coerceAtLeast(0)
        c.setMediaItems(queue.map { it.toMediaItem() }, index, 0L)
        c.prepare()
        c.play()
    }

    fun togglePlay() {
        controller?.let { if (it.isPlaying) it.pause() else it.play() }
    }

    fun next() {
        controller?.seekToNext()
    }

    fun previous() {
        controller?.seekToPrevious()
    }

    override fun onCleared() {
        controller?.removeListener(playerListener)
        controller?.release()
        controller = null
        library?.close()
        library = null
    }

    private fun syncPlayer(player: Player) {
        _state.update {
            it.copy(nowPlaying = player.mediaMetadata.title?.toString(), isPlaying = player.isPlaying)
        }
    }

    private fun runBusy(label: String, block: suspend () -> Unit) {
        if (_state.value.busy != null) return
        viewModelScope.launch {
            _state.update { it.copy(busy = label, error = null) }
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.update { it.copy(error = "${e::class.simpleName}: ${e.message}") }
            } finally {
                _state.update { it.copy(busy = null) }
            }
        }
    }

    private fun readWithRetriever(path: String) {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(path)
            for (key in RETRIEVER_KEYS) r.extractMetadata(key)
            r.embeddedPicture
        } catch (_: RuntimeException) {
            // file lỗi: bỏ qua, chỉ đo thời gian
        } finally {
            r.release()
        }
    }

    private companion object {
        /** MediaMetadataRetriever chậm nên chỉ đo trên mẫu rồi so theo ms/file. */
        const val RETRIEVER_SAMPLE = 300
        val RETRIEVER_KEYS = intArrayOf(
            MediaMetadataRetriever.METADATA_KEY_TITLE,
            MediaMetadataRetriever.METADATA_KEY_ARTIST,
            MediaMetadataRetriever.METADATA_KEY_ALBUM,
            MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST,
            MediaMetadataRetriever.METADATA_KEY_GENRE,
            MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER,
            MediaMetadataRetriever.METADATA_KEY_DISC_NUMBER,
            MediaMetadataRetriever.METADATA_KEY_DURATION,
            MediaMetadataRetriever.METADATA_KEY_BITRATE,
        )
    }
}

private fun LocalTrack.toMediaItem(): MediaItem =
    MediaItem.Builder()
        .setMediaId(id.toString())
        .setUri(uri)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title)
                .setArtist(artist)
                .setAlbumTitle(album)
                .build()
        )
        .build()
