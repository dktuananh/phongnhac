package dev.musicapp.data

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Cài đặt quét thư viện. Đổi cài đặt → [LibraryRepository] tự quét lại. */
data class ScanSettings(
    /** Bỏ qua file ngắn hơn (giây): nhạc chuông, âm báo, tin nhắn thoại. */
    val minDurationSec: Int = DEFAULT_MIN_DURATION_SEC,
    /** Thư mục bị ẩn (đường dẫn tuyệt đối); ẩn luôn cả thư mục con. */
    val excludedFolders: Set<String> = emptySet(),
) {
    fun isExcluded(path: String): Boolean =
        excludedFolders.any { path == it || path.startsWith(it.trimEnd('/') + "/") }

    companion object {
        const val DEFAULT_MIN_DURATION_SEC = 30
        val MIN_DURATION_CHOICES = listOf(0, 10, 30, 60)
    }
}

class LibrarySettings(context: Context) {
    private val prefs = context.getSharedPreferences("library_settings", Context.MODE_PRIVATE)

    private val _scan = MutableStateFlow(load())
    val scan: StateFlow<ScanSettings> = _scan.asStateFlow()

    /** Thư mục đã cấp quyền đọc qua SAF để lấy ảnh bìa cover.jpg/folder.jpg (URI cây thư mục). */
    private val _coverTrees = MutableStateFlow(prefs.getStringSet(KEY_COVER_TREES, emptySet())!!.toSet())
    val coverTrees: StateFlow<Set<String>> = _coverTrees.asStateFlow()

    fun addCoverTree(uri: String) = updateCoverTrees(_coverTrees.value + uri)
    fun removeCoverTree(uri: String) = updateCoverTrees(_coverTrees.value - uri)

    private fun updateCoverTrees(next: Set<String>) {
        prefs.edit { putStringSet(KEY_COVER_TREES, next) }
        _coverTrees.value = next
    }

    fun setMinDuration(seconds: Int) = update { it.copy(minDurationSec = seconds) }
    fun excludeFolder(path: String) = update { it.copy(excludedFolders = it.excludedFolders + path) }
    fun includeFolder(path: String) = update { it.copy(excludedFolders = it.excludedFolders - path) }

    private fun update(change: (ScanSettings) -> ScanSettings) {
        val next = change(_scan.value)
        if (next == _scan.value) return
        prefs.edit {
            putInt(KEY_MIN_DURATION, next.minDurationSec)
            putStringSet(KEY_EXCLUDED, next.excludedFolders)
        }
        _scan.value = next
    }

    private fun load() = ScanSettings(
        minDurationSec = prefs.getInt(KEY_MIN_DURATION, ScanSettings.DEFAULT_MIN_DURATION_SEC),
        excludedFolders = prefs.getStringSet(KEY_EXCLUDED, emptySet())!!.toSet(),
    )

    private companion object {
        const val KEY_MIN_DURATION = "min_duration_sec"
        const val KEY_EXCLUDED = "excluded_folders"
        const val KEY_COVER_TREES = "cover_trees"
    }
}
