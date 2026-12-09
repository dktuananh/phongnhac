package dev.musicapp.data

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.util.Log
import android.util.Size
import androidx.annotation.RequiresApi
import dev.musicapp.core.MusicLibrary
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.OutputStream
import java.security.MessageDigest

/**
 * Ảnh bìa dạng file cạnh nhạc (cover.jpg, folder.jpg…). Từ Android 13 app chỉ có quyền đọc file ÂM THANH:
 * lõi Rust thấy cover.jpg tồn tại nhưng không ai mở được nó (EACCES). Không xin quyền đọc ảnh
 * (chính sách Play hạn chế quyền ảnh). Thay vào đó, theo thứ tự:
 * 1. đọc đúng file đó qua SAF nếu người dùng đã cấp quyền thư mục chứa nó ([SafFolders], màn Cài đặt);
 * 2. nhờ MediaStore tạo ảnh thu nhỏ của bài (MediaStore đọc bằng quyền của nó — nhưng tuỳ máy:
 *    Galaxy S24 FE/Android 17 chỉ nhận ảnh tên chứa "albumart", emulator nhận cả cover.jpg/folder.jpg).
 * Ảnh lấy được lưu vào `filesDir/artwork` và các bài trỏ sang bản đó.
 */
internal object FolderCovers {
    private const val TAG = "FolderCovers"
    private const val SIZE_PX = 512

    /** Chuyển mọi ảnh bìa ngoài không đọc được. Trả về số bài đã đổi ảnh. Chạy trên luồng nền. */
    fun convertUnreadable(context: Context, library: MusicLibrary, artDir: File, coverTrees: Set<String>): Int {
        val covers = library.externalCovers(artDir.path).filterNot { isReadable(it.path) }
        if (covers.isEmpty()) return 0
        val trees = SafFolders.granted(context, coverTrees)
        var converted = 0
        var dropped = 0
        for (cover in covers) {
            val copy = fromSaf(context, trees, cover.path, artDir)
                ?: if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    thumbnail(context, cover.mediaId, cover.path, artDir)
                } else {
                    null // Android 9 trở xuống: READ_EXTERNAL_STORAGE đọc được ảnh, không tới đây.
                }
            // Không lấy được ảnh: bỏ ảnh (null) để UI không thử mở file mãi. Cấp quyền thư mục sau đó
            // → LibraryRepository.grantCoverFolder đánh dấu đọc lại các bài chưa có ảnh.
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

    /** Chép nguyên file ảnh qua SAF (null nếu không có quyền thư mục chứa nó hoặc đọc lỗi). */
    private fun fromSaf(context: Context, trees: List<Uri>, coverPath: String, artDir: File): File? {
        val uri = SafFolders.documentUri(trees, coverPath) ?: return null
        val ext = coverPath.substringAfterLast('.', "jpg").lowercase()
        return write(artDir, targetName(coverPath, ext)) { out ->
            context.contentResolver.openInputStream(uri)?.use { it.copyTo(out) }
                ?: throw IOException("Không mở được $uri")
        }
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
        return try {
            write(artDir, targetName(coverPath, "jpg")) { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        } finally {
            bitmap.recycle()
        }
    }

    /** Tên theo đường dẫn ảnh gốc: chạy lại thì ghi đè cùng file, không sinh bản trùng. */
    private fun targetName(coverPath: String, ext: String) = "folder-${sha1(coverPath).take(16)}.$ext"

    /** Ghi ra file tạm rồi đổi tên (không để lại file ghi dở). Lỗi → null. */
    private fun write(artDir: File, name: String, body: (OutputStream) -> Unit): File? {
        val target = File(artDir, name)
        val tmp = File(artDir, "$name.tmp")
        return try {
            artDir.mkdirs()
            tmp.outputStream().use(body)
            if (!tmp.renameTo(target)) throw IOException("Không đổi tên được ${tmp.name}")
            target
        } catch (e: Exception) {
            Log.w(TAG, "Không lưu được ảnh bìa $name", e)
            tmp.delete()
            null
        }
    }

    private fun sha1(s: String): String =
        MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
}
