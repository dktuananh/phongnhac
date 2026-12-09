package dev.musicapp.data

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import dev.musicapp.core.MediaStoreEntry

/** Lấy danh sách file nhạc từ chỉ mục MediaStore (nhanh, không mở file). */
object MediaStoreScanner {

    val collection: Uri =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        } else {
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        }

    fun contentUri(mediaId: Long): Uri = ContentUris.withAppendedId(collection, mediaId)

    @Suppress("DEPRECATION") // DATA vẫn đọc được; Rust cần đường dẫn để mở file.
    fun query(context: Context, settings: ScanSettings = ScanSettings()): List<MediaStoreEntry> {
        val minDurationMs = settings.minDurationSec * 1_000L
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.DATA,
            MediaStore.Audio.Media.SIZE,
            MediaStore.Audio.Media.DATE_MODIFIED,
            MediaStore.Audio.Media.DATE_ADDED,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
        )
        val selection =
            "${MediaStore.Audio.Media.IS_MUSIC} != 0 AND ${MediaStore.Audio.Media.DURATION} >= ?"
        val result = ArrayList<MediaStoreEntry>()
        // null = MediaStore không trả lời (đang khởi động/lỗi) — báo lỗi thay vì coi như "không có bài nào",
        // nếu không sync sẽ xoá sạch thư viện.
        val cursor = context.contentResolver.query(
            collection, projection, selection, arrayOf(minDurationMs.toString()), null,
        ) ?: throw IllegalStateException("MediaStore không trả về kết quả")
        cursor.use { c ->
            val id = c.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            val data = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DATA)
            val size = c.getColumnIndexOrThrow(MediaStore.Audio.Media.SIZE)
            val modified = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_MODIFIED)
            val added = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_ADDED)
            val duration = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
            val title = c.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
            val artist = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
            val album = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
            while (c.moveToNext()) {
                val path = c.getString(data) ?: continue
                if (settings.isExcluded(path)) continue
                result += MediaStoreEntry(
                    mediaId = c.getLong(id),
                    path = path,
                    size = c.getLong(size).toULong(),
                    modifiedS = c.getLong(modified),
                    addedS = c.getLong(added),
                    durationMs = c.getLong(duration).toULong(),
                    title = c.getString(title),
                    artist = c.getString(artist),
                    album = c.getString(album),
                )
            }
        }
        return result
    }
}
