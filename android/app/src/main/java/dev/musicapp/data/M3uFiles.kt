package dev.musicapp.data

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Đọc/ghi file `.m3u` qua Storage Access Framework. */
object M3uFiles {
    /** Kiểu MIME cho bộ chọn file: trình quản lý file gắn `.m3u` với nhiều kiểu khác nhau. */
    val OPEN_MIME_TYPES = arrayOf(
        "audio/x-mpegurl",
        "audio/mpegurl",
        "application/x-mpegurl",
        "application/vnd.apple.mpegurl",
        "audio/x-scpls",
        "text/plain",
        "application/octet-stream",
    )
    const val CREATE_MIME_TYPE = "audio/x-mpegurl"

    class Opened(val name: String, val content: String, val baseDir: String)

    suspend fun read(context: Context, uri: Uri): Opened = withContext(Dispatchers.IO) {
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: error("Không mở được file")
        val fileName = displayName(context, uri) ?: "Playlist"
        Opened(
            name = fileName.substringBeforeLast('.').ifBlank { "Playlist" },
            content = decode(bytes),
            baseDir = directoryOf(uri).orEmpty(),
        )
    }

    suspend fun write(context: Context, uri: Uri, content: String) = withContext(Dispatchers.IO) {
        context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(content.toByteArray()) }
            ?: error("Không ghi được file")
    }

    /** `.m3u8` là UTF-8; `.m3u` cũ (Winamp…) thường là Windows-1252. */
    private fun decode(bytes: ByteArray): String = try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    } catch (_: CharacterCodingException) {
        String(bytes, Charset.forName("windows-1252"))
    }

    private fun displayName(context: Context, uri: Uri): String? =
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }

    /**
     * Thư mục chứa file, nếu suy ra được (để khớp đường dẫn tương đối trong playlist).
     * Chỉ được với bộ nhớ trong qua ExternalStorageProvider ("primary:Music/x.m3u").
     */
    private fun directoryOf(uri: Uri): String? {
        if (uri.authority != "com.android.externalstorage.documents") return null
        val docId = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull() ?: return null
        val (volume, rel) = docId.split(':', limit = 2).takeIf { it.size == 2 } ?: return null
        if (volume != "primary") return null
        val root = Environment.getExternalStorageDirectory().path
        return "$root/${rel.substringBeforeLast('/', "")}".trimEnd('/')
    }
}
