package dev.musicapp.data

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.util.Log
import android.util.Size
import androidx.annotation.RequiresApi
import dev.musicapp.core.MusicLibrary
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.security.MessageDigest

/**
 * Ảnh bìa dạng file cạnh nhạc (cover.jpg, folder.jpg…). Từ Android 13 app chỉ có quyền đọc file ÂM THANH:
 * lõi Rust thấy cover.jpg tồn tại nhưng không ai mở được nó (EACCES). Không xin quyền đọc ảnh
 * (chính sách Play hạn chế quyền ảnh) — thay vào đó nhờ MediaStore tạo ảnh thu nhỏ của bài
 * (MediaStore đọc bằng quyền của nó, dùng ảnh nhúng hoặc ảnh .jpg/.png trong thư mục bài),
 * lưu vào `filesDir/artwork` và trỏ các bài sang bản đó.
 */
internal object FolderCovers {
    private const val TAG = "FolderCovers"
    private const val SIZE_PX = 512

    /** Chuyển mọi ảnh bìa ngoài không đọc được. Trả về số bài đã đổi ảnh. Chạy trên luồng nền. */
    fun convertUnreadable(context: Context, library: MusicLibrary, artDir: File): Int {
        var converted = 0
        var dropped = 0
        for (cover in library.externalCovers(artDir.path)) {
            if (isReadable(cover.path)) continue
            val copy = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                thumbnail(context, cover.mediaId, cover.path, artDir)
            } else {
                null // Android 9 trở xuống: READ_EXTERNAL_STORAGE đọc được ảnh, không tới đây.
            }
            // Không lấy được ảnh: bỏ ảnh (null) để UI không thử mở file mãi.
            // Lưu ý: MediaStore trên vài máy (Galaxy S24 FE, Android 17) chỉ nhận ảnh tên chứa "albumart",
            // còn emulator nhận cả cover.jpg/folder.jpg.
            val n = library.replaceArtwork(cover.path, copy?.path).toInt()
            if (copy != null) converted += n else dropped += n
        }
        if (converted + dropped > 0) {
            Log.i(TAG, "Ảnh bìa thư mục: chuyển được cho $converted bài, không lấy được cho $dropped bài")
        }
        return converted + dropped
    }

    private fun isReadable(path: String): Boolean =
        try {
            FileInputStream(path).close()
            true
        } catch (e: IOException) {
            false
        } catch (e: SecurityException) {
            false
        }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun thumbnail(context: Context, mediaId: Long, coverPath: String, artDir: File): File? {
        val bitmap = try {
            context.contentResolver.loadThumbnail(
                MediaStoreScanner.contentUri(mediaId), Size(SIZE_PX, SIZE_PX), null,
            )
        } catch (e: Exception) {
            Log.w(TAG, "MediaStore không tạo được ảnh cho $coverPath: ${e.message}")
            return null
        }
        // Tên theo đường dẫn ảnh gốc: chạy lại thì ghi đè cùng file, không sinh bản trùng.
        val target = File(artDir, "folder-${sha1(coverPath).take(16)}.jpg")
        val tmp = File(artDir, target.name + ".tmp")
        return try {
            artDir.mkdirs()
            tmp.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
            if (!tmp.renameTo(target)) throw IOException("Không đổi tên được ${tmp.name}")
            target
        } catch (e: IOException) {
            Log.w(TAG, "Không lưu được ảnh bìa", e)
            tmp.delete()
            null
        } finally {
            bitmap.recycle()
        }
    }

    private fun sha1(s: String): String =
        MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
}
