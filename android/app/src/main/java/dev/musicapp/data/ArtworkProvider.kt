package dev.musicapp.data

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.FileNotFoundException

/**
 * Cho tiến trình khác (Android Auto, launcher) đọc ảnh bìa: `content://io.github.dktuananh.phongnhac.artwork/<đường dẫn>`.
 * Chỉ đọc, và chỉ hai loại file: ảnh trong `filesDir/artwork` (ảnh nhúng đã tách, xem artwork.rs)
 * và ảnh bìa cạnh file nhạc có tên chuẩn (cover.jpg, folder.jpg… — danh sách khớp `FOLDER_COVERS` trong artwork.rs).
 */
class ArtworkProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw SecurityException("Chỉ đọc")
        val file = allowedFile(uri.path) ?: throw FileNotFoundException(uri.toString())
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    private fun allowedFile(path: String?): File? {
        if (path.isNullOrEmpty()) return null
        val file = File(path).canonicalFile
        if (!file.isFile) return null
        // Không dùng requireContext(): chỉ có từ API 30 (minSdk 26) — crash NoSuchMethodError trên Android 8–10.
        val ctx = context ?: return null
        val artDir = File(ctx.filesDir, "artwork").canonicalFile
        val inArtDir = file.parentFile == artDir
        val isFolderCover = file.name.lowercase() in FOLDER_COVERS
        return file.takeIf { inArtDir || isFolderCover }
    }

    override fun getType(uri: Uri): String = when (uri.path?.substringAfterLast('.')?.lowercase()) {
        "png" -> "image/png"
        "webp" -> "image/webp"
        "bmp" -> "image/bmp"
        "gif" -> "image/gif"
        else -> "image/jpeg"
    }

    override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    companion object {
        const val AUTHORITY = "io.github.dktuananh.phongnhac.artwork"

        private val FOLDER_COVERS = setOf("cover.jpg", "folder.jpg", "front.jpg", "albumart.jpg", "cover.png", "folder.png")

        /** Đường dẫn ảnh bìa (từ lõi Rust) → URI đọc được từ app khác; null nếu không có ảnh. */
        fun uriFor(path: String?): Uri? =
            path?.let { Uri.Builder().scheme("content").authority(AUTHORITY).path(it).build() }
    }
}
