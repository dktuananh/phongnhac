package dev.musicapp.playback

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Log
import android.view.KeyEvent
import android.widget.RemoteViews
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaButtonReceiver

/** Nội dung widget; [MusicService] lưu lại để vẽ lại sau khi khởi động máy/đổi launcher. */
data class WidgetState(
    val title: String?,
    val artist: String?,
    val isPlaying: Boolean,
    /** Đường dẫn file ảnh bìa (trong `filesDir/artwork`), null = không có. */
    val artworkPath: String?,
)

/**
 * Widget "Đang phát" (RemoteViews). Nút gửi phím media (xem [playPauseIntent], [serviceKeyIntent]):
 * service chưa chạy thì nút ▶ khởi động service và tiếp tục hàng đợi đã lưu.
 */
class NowPlayingWidget : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        manager.updateAppWidget(ids, render(context, load(context)))
    }

    companion object {
        private const val TAG = "NowPlayingWidget"
        private const val PREFS = "widget"
        private const val ART_PX = 192

        /** Vẽ lại mọi widget đang đặt trên màn hình; không có widget nào thì không làm gì. Gọi ngoài main thread. */
        fun update(context: Context, state: WidgetState) {
            save(context, state)
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, NowPlayingWidget::class.java))
            if (ids.isEmpty()) return
            try {
                manager.updateAppWidget(ids, render(context, state))
            } catch (e: RuntimeException) {
                Log.w(TAG, "Không cập nhật được widget", e)
            }
        }

        fun hasWidgets(context: Context): Boolean =
            AppWidgetManager.getInstance(context)
                .getAppWidgetIds(ComponentName(context, NowPlayingWidget::class.java))
                .isNotEmpty()

        private fun render(context: Context, state: WidgetState?): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_now_playing)
            if (state?.title != null) {
                views.setTextViewText(R.id.widget_title, state.title)
                views.setTextViewText(R.id.widget_artist, state.artist.orEmpty())
            } else {
                views.setTextViewText(R.id.widget_title, context.getString(R.string.widget_idle_title))
                views.setTextViewText(R.id.widget_artist, context.getString(R.string.widget_idle_subtitle))
            }
            val art = state?.artworkPath?.let(::decodeArtwork)
            if (art != null) {
                views.setImageViewBitmap(R.id.widget_artwork, art)
                views.setViewPadding(R.id.widget_artwork, 0, 0, 0, 0)
            } else {
                views.setImageViewResource(R.id.widget_artwork, R.drawable.ic_widget_note)
                val pad = (12 * context.resources.displayMetrics.density).toInt()
                views.setViewPadding(R.id.widget_artwork, pad, pad, pad, pad)
            }
            val playing = state?.isPlaying == true
            views.setImageViewResource(
                R.id.widget_play_pause,
                if (playing) R.drawable.ic_widget_pause else R.drawable.ic_widget_play,
            )
            views.setContentDescription(
                R.id.widget_play_pause,
                context.getString(if (playing) R.string.widget_pause else R.string.widget_play),
            )

            views.setOnClickPendingIntent(R.id.widget_play_pause, playPauseIntent(context))
            views.setOnClickPendingIntent(R.id.widget_next, serviceKeyIntent(context, KeyEvent.KEYCODE_MEDIA_NEXT))
            views.setOnClickPendingIntent(R.id.widget_prev, serviceKeyIntent(context, KeyEvent.KEYCODE_MEDIA_PREVIOUS))
            context.packageManager.getLaunchIntentForPackage(context.packageName)?.let { launch ->
                views.setOnClickPendingIntent(
                    R.id.widget_root,
                    PendingIntent.getActivity(context, 0, launch, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT),
                )
            }
            return views
        }

        /**
         * ▶/⏸ qua [MediaButtonReceiver]: khởi động được service khi nó chưa chạy (tiếp tục hàng đợi đã lưu).
         * Receiver này bỏ qua mọi phím khác ▶, nên ⏮/⏭ dùng [serviceKeyIntent].
         */
        @OptIn(UnstableApi::class) // MediaButtonReceiver
        private fun playPauseIntent(context: Context): PendingIntent {
            val intent = Intent(Intent.ACTION_MEDIA_BUTTON)
                .setComponent(ComponentName(context, MediaButtonReceiver::class.java))
                .putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE))
            return PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }

        /** Gửi phím thẳng vào [MusicService] (như nút trên notification của Media3); service chưa chạy thì không làm gì. */
        private fun serviceKeyIntent(context: Context, keyCode: Int): PendingIntent {
            val intent = Intent(Intent.ACTION_MEDIA_BUTTON)
                .setComponent(ComponentName(context, MusicService::class.java))
                .putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
            return PendingIntent.getService(context, keyCode, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }

        /** Ảnh bìa thu nhỏ (RemoteViews gửi bitmap qua binder — giữ nhỏ). */
        private fun decodeArtwork(path: String): Bitmap? = try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= ART_PX && bounds.outHeight / (sample * 2) >= ART_PX) sample *= 2
            BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
        } catch (e: Exception) {
            null
        }

        /** Ảnh bìa của MediaItem là `file://…` (xem `Track.toMediaItem`). */
        fun artworkPath(uri: Uri?): String? = uri?.takeIf { it.scheme == "file" }?.path

        private fun save(context: Context, s: WidgetState) =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString("title", s.title)
                .putString("artist", s.artist)
                .putString("artwork", s.artworkPath)
                // Service dừng → gọi update(isPlaying = false), nên giá trị lưu khớp thực tế.
                .putBoolean("playing", s.isPlaying)
                .apply()

        private fun load(context: Context): WidgetState? {
            val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val title = p.getString("title", null) ?: return null
            return WidgetState(title, p.getString("artist", null), p.getBoolean("playing", false), p.getString("artwork", null))
        }
    }
}
