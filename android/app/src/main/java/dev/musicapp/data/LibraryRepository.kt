package dev.musicapp.data

import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import dev.musicapp.core.AlbumSummary
import dev.musicapp.core.ArtistSummary
import dev.musicapp.core.FolderSummary
import dev.musicapp.core.Lyrics
import dev.musicapp.core.M3uImport
import dev.musicapp.core.readLyrics
import dev.musicapp.core.MusicLibrary
import dev.musicapp.core.PlaylistItem
import dev.musicapp.core.PlaylistSummary
import dev.musicapp.core.QueueState
import dev.musicapp.core.ScanListener
import dev.musicapp.core.SearchResults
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
 * Playlist/yêu thích/lịch sử đổi → [collectionsVersion] tăng (không đổi danh sách bài).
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

    private val _collectionsVersion = MutableStateFlow(0)
    val collectionsVersion: StateFlow<Int> = _collectionsVersion.asStateFlow()

    /** Id các bài yêu thích, cập nhật sau mỗi lần đổi hoặc sync. */
    private val _favoriteIds = MutableStateFlow<Set<Long>>(emptySet())
    val favoriteIds: StateFlow<Set<Long>> = _favoriteIds.asStateFlow()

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
                    val (report, coversChanged) = withContext(Dispatchers.IO) {
                        val t0 = SystemClock.elapsedRealtime()
                        val entries = MediaStoreScanner.query(context, settings.scan.value)
                        val t1 = SystemClock.elapsedRealtime()
                        val lib = library.await()
                        val report = lib.sync(entries, artDir.path, progressListener)
                        Log.i(TAG, "sync: mediastore=${t1 - t0}ms $report")
                        // cover.jpg mà Android 13+ không cho mở → nhờ MediaStore tạo bản đọc được.
                        report to FolderCovers.convertUnreadable(context, lib, artDir, settings.coverTrees.value)
                    }
                    _scanState.value = ScanState.Finished(report)
                    changed = coversChanged > 0 ||
                        report.added + report.updated + report.removed + report.mediaIdChanged > 0u
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _scanState.value = ScanState.Failed(e.message ?: e.toString())
                }
                // Chỉ báo UI truy vấn lại khi thư viện thật sự đổi (kể cả khi chỉ media_id đổi:
                // URI phát nhạc phải mới). Thư viện lớn, mỗi lần tải lại tốn ~100 ms.
                if (changed) {
                    _version.update { it + 1 }
                    refreshFavorites()
                }
            } while (rerunRequested)
        } finally {
            syncLock.unlock()
        }
    }

    /**
     * Người dùng chọn thư mục nhạc (SAF) để app đọc được cover.jpg/folder.jpg trong đó: giữ quyền,
     * đánh dấu đọc lại các bài chưa có ảnh trong thư mục, rồi quét lại. Trả về false nếu thư mục không hợp lệ
     * (không phải bộ nhớ máy/thẻ nhớ).
     */
    suspend fun grantCoverFolder(tree: Uri): Boolean {
        val path = SafFolders.pathOf(tree) ?: return false
        SafFolders.takePermission(context, tree)
        settings.addCoverTree(tree.toString())
        val marked = query { rereadArtless(path) }
        Log.i(TAG, "Cấp quyền ảnh bìa: $path, đọc lại $marked bài chưa có ảnh")
        runSync()
        return true
    }

    fun revokeCoverFolder(tree: Uri) {
        SafFolders.releasePermission(context, tree)
        settings.removeCoverTree(tree.toString())
    }

    private suspend fun refreshFavorites() {
        runCatching { _favoriteIds.value = query { favoriteIds() }.toSet() }
    }

    /** Thao tác ghi playlist/yêu thích/lịch sử: chạy rồi báo UI. */
    private suspend fun <T> mutate(block: MusicLibrary.() -> T): T =
        query(block).also { _collectionsVersion.update { v -> v + 1 } }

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
    suspend fun artistName(key: String): String? = query { artistName(key) }
    suspend fun folderTracks(path: String): List<Track> = query { folderTracks(path) }
    suspend fun tracksByIds(ids: List<Long>): List<Track> = query { tracksByIds(ids) }

    // Hàng đợi phát (MusicService lưu/khôi phục qua QueueStore).
    suspend fun saveQueue(state: QueueState) = query { saveQueue(state) }
    suspend fun saveQueuePosition(index: Int, positionMs: Long) =
        query { saveQueuePosition(index.coerceAtLeast(0).toUInt(), positionMs.coerceAtLeast(0).toULong()) }
    suspend fun loadQueue(): QueueState? = query { loadQueue() }

    /** Lời bài của file (đọc file .lrc/tag, không qua DB). */
    suspend fun lyrics(path: String): Lyrics? = withContext(Dispatchers.IO) { readLyrics(path) }

    // Tìm kiếm.
    suspend fun searchAll(text: String, limit: Int = 50): SearchResults = query { searchAll(text, limit.toUInt()) }

    // Playlist.
    suspend fun playlists(): List<PlaylistSummary> = query { playlists() }
    suspend fun playlistItems(id: Long): List<PlaylistItem> = query { playlistItems(id) }
    suspend fun createPlaylist(name: String): Long = mutate { createPlaylist(name) }
    suspend fun renamePlaylist(id: Long, name: String) = mutate { renamePlaylist(id, name) }
    suspend fun deletePlaylist(id: Long) = mutate { deletePlaylist(id) }
    suspend fun addToPlaylist(id: Long, trackIds: List<Long>): Int = mutate { addToPlaylist(id, trackIds).toInt() }
    suspend fun removeFromPlaylist(id: Long, position: UInt) = mutate { removeFromPlaylist(id, position) }
    suspend fun moveInPlaylist(id: Long, from: UInt, to: UInt) = mutate { moveInPlaylist(id, from, to) }
    suspend fun exportM3u(id: Long): String = query { exportM3u(id) }
    suspend fun importM3u(name: String, content: String, baseDir: String): M3uImport =
        mutate { importM3u(name, content, baseDir) }

    // Yêu thích & lịch sử.
    suspend fun setFavorite(trackId: Long, favorite: Boolean) {
        mutate { setFavorite(trackId, favorite) }
        _favoriteIds.update { if (favorite) it + trackId else it - trackId }
    }
    suspend fun loadFavorites() = refreshFavorites()
    suspend fun favoriteTracks(): List<Track> = query { favoriteTracks() }
    suspend fun recentTracks(limit: Int = 100): List<Track> = query { recentTracks(limit.toUInt()) }
    suspend fun mostPlayed(limit: Int = 100): List<Track> = query { mostPlayed(limit.toUInt()) }
    suspend fun recordPlay(trackId: Long) = mutate { recordPlay(trackId) }
    suspend fun clearHistory() = mutate { clearHistory() }
}
