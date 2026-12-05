package dev.musicapp

import android.content.Context
import android.content.Intent
import android.util.Log
import dev.musicapp.core.TrackSort
import dev.musicapp.ui.hasAudioPermission
import kotlinx.coroutines.launch

/** Phím tắt (nhấn giữ icon app, khai báo trong `res/xml/shortcuts.xml`). */
object AppShortcuts {
    const val ACTION_SHUFFLE_ALL = "dev.musicapp.action.SHUFFLE_ALL"
    const val ACTION_RESUME = "dev.musicapp.action.RESUME"

    /** Xử lý intent của phím tắt; trả true nếu là phím tắt. Chưa có quyền đọc nhạc → bỏ qua (màn cấp quyền hiện ra). */
    fun handle(context: Context, intent: Intent?): Boolean {
        val action = intent?.action ?: return false
        if (action != ACTION_SHUFFLE_ALL && action != ACTION_RESUME) return false
        if (!hasAudioPermission(context)) return true
        val container = context.appContainer
        when (action) {
            ACTION_SHUFFLE_ALL -> container.appScope.launch {
                val tracks = runCatching { container.library.tracks(TrackSort.TITLE) }
                    .onFailure { Log.w("Shortcuts", "Không tải được thư viện", it) }
                    .getOrNull().orEmpty()
                container.player.play(tracks, shuffle = true)
            }
            ACTION_RESUME -> container.player.resume()
        }
        return true
    }
}
