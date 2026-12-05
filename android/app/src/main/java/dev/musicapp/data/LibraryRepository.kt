package dev.musicapp.data

import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import dev.musicapp.core.AlbumSummary
import dev.musicapp.core.ArtistSummary
import dev.musicapp.core.FolderSummary
import dev.musicapp.core.MusicLibrary
import dev.musicapp.core.QueueState
import dev.musicapp.core.ScanListener
import dev.musicapp.core.SyncReport
import dev.musicapp.core.Track
import dev.musicapp.core.TrackSort
import java.io.File
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext

sealed interface ScanState {
    data object Idle : ScanState
    data class Running(val done: Int, val total: Int) : ScanState
    data class Finished(val report: SyncReport) : ScanState
    data class Failed(val message: String) : ScanState
}

/**
 * Cửa ngõ duy nhất tới thư viện nhạc (lõi Rust). Mọi lời gọi Rust chạy trên Dispatchers.IO.
 * UI quan sát [version]: mỗi lần sync xong, version tăng → các màn hình truy vấn lại.
 */
class LibraryRepository(
    private val context: Context,
    private val scope: CoroutineScope,
    val settings: LibrarySettings,
) {
    private val library = scope.async(Dispatchers.IO, start = CoroutineStart.LAZY) {
        MusicLibrary.open(File(context.filesDir, "library.db").path)
    }
    private val artDir = File(context.filesDir, "artwork")

    private val _scanState = MutableStateFlow<ScanState>(ScanState.Idle)
    val scanState: StateFlow<ScanState> = _scanState.asStateFlow()

    private val _version = MutableStateFlow(0)
    val version: StateFlow<Int> = _version.asStateFlow()

    private val syncLock = Mutex()
    @Volatile private var rerunRequested = false

    private val mediaChanges = MutableSharedFlow<Unit>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    private var observing = false

    /** Quét tăng dần. Gọi khi đang quét thì sẽ quét thêm một lượt sau khi lượt hiện tại xong. */
    fun requestSync() {
        scope.launch { runSync() }
    }

    /** Tự quét lại khi MediaStore thay đổi (thêm/xoá/sửa file), có debounce. */
    @OptIn(FlowPreview::class)
    fun startObserving() {
        if (observing) return
        observing = true
        context.contentResolver.registerContentObserver(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
            true,
            object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) {
                    mediaChanges.tryEmit(Unit)
                }
            },
        )
        scope.launch { mediaChanges.debounce(1_500).collect { runSync() } }
        // Đổi cài đặt quét (ẩn thư mục, độ dài tối thiểu) → quét lại ngay.
        scope.launch { settings.scan.drop(1).collect { runSync() } }
    }

    private suspend fun runSync() {
        if (!syncLock.tryLock()) {
            rerunRequested = true
            return
        }
        try {
            do {
                rerunRequested = false
                var changed = true
                try {
                    val report = withContext(Dispatchers.IO) {
                        val t0 = SystemClock.elapsedRealtime()
                        val entries = MediaStoreScanner.query(context, settings.scan.value)
                        val t1 = SystemClock.elapsedRealtime()
                        library.await().sync(entries, artDir.path, progressListener).also {
                            Log.i(TAG, "sync: mediastore=${t1 - t0}ms $it")
                        }
                    }
                    _scanState.value = ScanState.Finished(report)
                    changed = report.added + report.updated + report.removed + report.mediaIdChanged > 0u
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _scanState.value = ScanState.Failed(e.message ?: e.toString())
                }
                // Chỉ báo UI truy vấn lại khi thư viện thật sự đổi (kể cả khi chỉ media_id đổi:
                // URI phát nhạc phải mới). Thư viện lớn, mỗi lần tải lại tốn ~100 ms.
                if (changed) _version.update { it + 1 }
            } while (rerunRequested)
        } finally {
            syncLock.unlock()
        }
    }

    private val progressListener = object : ScanListener {
        override fun onProgress(done: UInt, total: UInt) {
            _scanState.value = ScanState.Running(done.toInt(), total.toInt())
        }
    }

    private suspend fun <T> query(block: MusicLibrary.() -> T): T =
        withContext(Dispatchers.IO) {
            val lib = library.await()
            val t0 = SystemClock.elapsedRealtime()
            lib.block().also {
                val ms = SystemClock.elapsedRealtime() - t0
                if (ms >= SLOW_QUERY_MS) Log.i(TAG, "query ${ms}ms (${(it as? List<*>)?.size ?: "-"} rows)")
            }
        }

    private companion object {
        const val TAG = "Library"
        const val SLOW_QUERY_MS = 16L
    }

    suspend fun trackCount(): Long = query { trackCount().toLong() }
    suspend fun tracks(sort: TrackSort): List<Track> = query { tracks(sort) }
    suspend fun albums(): List<AlbumSummary> = query { albums() }
    suspend fun artists(): List<ArtistSummary> = query { artists() }
    suspend fun folders(): List<FolderSummary> = query { folders() }
    suspend fun albumTracks(key: String): List<Track> = query { albumTracks(key) }
    suspend fun artistTracks(key: String): List<Track> = query { artistTracks(key) }
    suspend fun folderTracks(path: String): List<Track> = query { folderTracks(path) }
    suspend fun tracksByIds(ids: List<Long>): List<Track> = query { tracksByIds(ids) }

    // Hàng đợi phát (MusicService lưu/khôi phục qua QueueStore).
    suspend fun saveQueue(state: QueueState) = query { saveQueue(state) }
    suspend fun saveQueuePosition(index: Int, positionMs: Long) =
        query { saveQueuePosition(index.coerceAtLeast(0).toUInt(), positionMs.coerceAtLeast(0).toULong()) }
    suspend fun loadQueue(): QueueState? = query { loadQueue() }
}
