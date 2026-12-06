package dev.musicapp.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract

/**
 * Thư mục người dùng cấp quyền đọc qua SAF (Storage Access Framework) — để đọc ảnh bìa cover.jpg/folder.jpg
 * mà quyền "đọc file âm thanh" không cho mở (Android 13+). Chỉ nhận thư mục của ExternalStorageProvider
 * (bộ nhớ máy, thẻ nhớ): mã tài liệu ở đó là đường dẫn ("primary:Music/Album/cover.jpg") nên đổi qua lại được.
 */
internal object SafFolders {
    private const val AUTHORITY = "com.android.externalstorage.documents"

    /** Đường dẫn tuyệt đối của thư mục được cấp (vd. /storage/emulated/0/Music); null nếu không suy ra được. */
    fun pathOf(tree: Uri): String? {
        if (tree.authority != AUTHORITY) return null
        val docId = runCatching { DocumentsContract.getTreeDocumentId(tree) }.getOrNull() ?: return null
        val (volume, rel) = docId.split(':', limit = 2).takeIf { it.size == 2 } ?: return null
        val root = if (volume == "primary") Environment.getExternalStorageDirectory().path else "/storage/$volume"
        return "$root/$rel".trimEnd('/')
    }

    /** Thư mục Music của bộ nhớ máy — nơi bộ chọn thư mục mở ra (người dùng chỉ việc bấm "Dùng thư mục này"). */
    fun musicFolderHint(): Uri = DocumentsContract.buildDocumentUri(AUTHORITY, "primary:${Environment.DIRECTORY_MUSIC}")

    /** Tên dễ đọc: "Bộ nhớ máy › Music", "Thẻ nhớ 1234-ABCD › Music". */
    fun displayName(tree: Uri): String {
        val docId = runCatching { DocumentsContract.getTreeDocumentId(tree) }.getOrNull() ?: return tree.toString()
        val (volume, rel) = docId.split(':', limit = 2).takeIf { it.size == 2 } ?: return docId
        val root = if (volume == "primary") "Bộ nhớ máy" else "Thẻ nhớ $volume"
        return if (rel.isEmpty()) root else "$root › ${rel.replace("/", " › ")}"
    }

    /** Giữ quyền đọc thư mục qua các lần khởi động lại. */
    fun takePermission(context: Context, tree: Uri) =
        context.contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)

    fun releasePermission(context: Context, tree: Uri) {
        runCatching {
            context.contentResolver.releasePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    /** Các thư mục trong [saved] còn quyền đọc (quyền mất khi cài lại app — cài đặt thì được sao lưu). */
    fun granted(context: Context, saved: Set<String>): List<Uri> {
        val held = context.contentResolver.persistedUriPermissions.filter { it.isReadPermission }.map { it.uri }.toSet()
        return saved.map(Uri::parse).filter { it in held }
    }

    /** URI SAF của file [path] nếu nó nằm trong một thư mục đã cấp quyền. */
    fun documentUri(trees: List<Uri>, path: String): Uri? {
        for (tree in trees) {
            val base = pathOf(tree) ?: continue
            if (!path.startsWith("$base/")) continue
            val treeDocId = DocumentsContract.getTreeDocumentId(tree)
            val rel = path.removePrefix("$base/")
            val docId = if (treeDocId.endsWith(':')) treeDocId + rel else "$treeDocId/$rel"
            return DocumentsContract.buildDocumentUriUsingTree(tree, docId)
        }
        return null
    }
}
