package dev.musicapp

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import java.io.File

data class LocalTrack(
    val id: Long,
    val uri: Uri,
    val path: String,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    /** Chuỗi đã bỏ dấu (title + artist + album) để lọc nhanh trên UI. */
    val searchKey: String = "",
)

/** Đọc danh sách bài từ chỉ mục MediaStore của hệ thống (nhanh, không mở file). */
object MediaStoreSource {

    @Suppress("DEPRECATION") // DATA vẫn đọc được; cần đường dẫn để Rust mở file.
    fun load(context: Context, minDurationMs: Long = 30_000L): List<LocalTrack> {
        val collection: Uri =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
            } else {
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            }
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.DATA,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.DURATION,
        )
        val selection =
            "${MediaStore.Audio.Media.IS_MUSIC} != 0 AND ${MediaStore.Audio.Media.DURATION} >= ?"
        val args = arrayOf(minDurationMs.toString())
        val sort = "${MediaStore.Audio.Media.TITLE} COLLATE NOCASE ASC"

        val result = ArrayList<LocalTrack>()
        context.contentResolver.query(collection, projection, selection, args, sort)?.use { c ->
            val idCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            val dataCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DATA)
            val titleCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
            val artistCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
            val albumCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
            val durationCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
            while (c.moveToNext()) {
                val id = c.getLong(idCol)
                val path = c.getString(dataCol) ?: continue
                result += LocalTrack(
                    id = id,
                    uri = ContentUris.withAppendedId(collection, id),
                    path = path,
                    title = c.getString(titleCol)?.takeIf { it.isNotBlank() }
                        ?: File(path).nameWithoutExtension,
                    artist = c.getString(artistCol).orUnknown(),
                    album = c.getString(albumCol).orUnknown(),
                    durationMs = c.getLong(durationCol),
                )
            }
        }
        return result
    }

    private fun String?.orUnknown(): String =
        if (isNullOrBlank() || this == MediaStore.UNKNOWN_STRING) "Không rõ" else this
}
