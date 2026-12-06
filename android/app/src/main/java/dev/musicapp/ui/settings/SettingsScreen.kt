package dev.musicapp.ui.settings

import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Image
import androidx.compose.foundation.clickable
import androidx.compose.material3.ListItem
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.FolderOff
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.musicapp.AppContainer
import dev.musicapp.BuildConfig
import dev.musicapp.core.coreVersion
import dev.musicapp.data.SafFolders
import dev.musicapp.data.ScanSettings
import dev.musicapp.data.ScanState
import java.io.File
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(container: AppContainer, onBack: () -> Unit, onOpenSound: () -> Unit) {
    val library = container.library
    val settings by library.settings.scan.collectAsStateWithLifecycle()
    val scan by library.scanState.collectAsStateWithLifecycle()
    val version by library.version.collectAsStateWithLifecycle()
    var trackCount by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(version) { trackCount = runCatching { library.trackCount() }.getOrNull() }

    Scaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = {
            TopAppBar(
                title = { Text("Cài đặt") },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Quay lại") }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            Modifier.padding(padding).fillMaxSize(),
            contentPadding = WindowInsets.navigationBars.asPaddingValues(),
        ) {
            item { SectionTitle("Thư viện") }
            item {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                    Text(
                        trackCount?.let { "$it bài trong thư viện" } ?: "Đang đếm…",
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    Text(
                        scanSummary(scan),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FilledTonalButton(
                        onClick = library::requestSync,
                        enabled = scan !is ScanState.Running,
                        modifier = Modifier.padding(top = 8.dp),
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        Text("  Quét lại thư viện")
                    }
                }
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                item { SectionTitle("Ảnh bìa trong thư mục") }
                item { CoverFoldersSection(container) }
            }

            item { SectionTitle("Phát nhạc") }
            item {
                ListItem(
                    headlineContent = { Text("Âm thanh") },
                    supportingContent = { Text("Equalizer, cân bằng âm lượng, tốc độ phát") },
                    leadingContent = { Icon(Icons.Default.GraphicEq, contentDescription = null) },
                    modifier = Modifier.clickable(onClick = onOpenSound),
                )
            }

            item { SectionTitle("Bỏ qua file ngắn hơn") }
            item {
                Text(
                    "Lọc nhạc chuông, âm báo, tin nhắn thoại.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }
            items(ScanSettings.MIN_DURATION_CHOICES) { sec ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .selectable(
                            selected = settings.minDurationSec == sec,
                            role = Role.RadioButton,
                            onClick = { library.settings.setMinDuration(sec) },
                        )
                        .padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = settings.minDurationSec == sec, onClick = null, modifier = Modifier.padding(8.dp))
                    Text(if (sec == 0) "Không lọc" else "$sec giây")
                }
            }

            item { SectionTitle("Thư mục đã ẩn") }
            if (settings.excludedFolders.isEmpty()) {
                item {
                    Text(
                        "Chưa ẩn thư mục nào. Ẩn bằng menu ⋮ ở tab Thư mục.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
            } else {
                items(settings.excludedFolders.sorted(), key = { it }) { path ->
                    Row(
                        Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Default.FolderOff, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                            Text(File(path).name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                path,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        TextButton(onClick = { library.settings.includeFolder(path) }) { Text("Hiện lại") }
                    }
                }
            }

            item { SectionTitle("Lịch sử nghe") }
            item {
                Column(Modifier.padding(horizontal = 16.dp)) {
                    Text(
                        "Dùng cho \"Nghe gần đây\" và \"Nghe nhiều\". Chỉ lưu trên máy.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    var confirm by remember { mutableStateOf(false) }
                    OutlinedButton(onClick = { confirm = true }, modifier = Modifier.padding(top = 8.dp)) {
                        Text("Xoá lịch sử nghe")
                    }
                    if (confirm) {
                        AlertDialog(
                            onDismissRequest = { confirm = false },
                            title = { Text("Xoá lịch sử nghe?") },
                            text = { Text("\"Nghe gần đây\" và \"Nghe nhiều\" sẽ trống. Playlist và Yêu thích giữ nguyên.") },
                            confirmButton = {
                                TextButton(onClick = {
                                    confirm = false
                                    container.appScope.launch { runCatching { library.clearHistory() } }
                                }) { Text("Xoá") }
                            },
                            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Huỷ") } },
                        )
                    }
                }
            }

            item { HorizontalDivider(Modifier.padding(top = 16.dp)) }
            item {
                Text(
                    "Phiên bản ${BuildConfig.VERSION_NAME} · lõi ${coreVersion()}\n" +
                        "Chỉ đọc nhạc trên máy, không kết nối mạng.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp),
                )
            }
        }
    }
}

/**
 * Android 13+ chỉ cho app đọc file nhạc, không đọc được ảnh cover.jpg/folder.jpg đặt cạnh nhạc.
 * Người dùng chọn thư mục nhạc (SAF) một lần để app đọc các ảnh đó.
 */
@Composable
private fun CoverFoldersSection(container: AppContainer) {
    val context = LocalContext.current
    val library = container.library
    val saved by library.settings.coverTrees.collectAsStateWithLifecycle()
    // Chỉ hiện thư mục còn quyền (cài lại app thì quyền mất, còn cài đặt được khôi phục từ sao lưu).
    val folders = remember(saved) { SafFolders.granted(context, saved) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree == null) return@rememberLauncherForActivityResult
        container.appScope.launch {
            val ok = runCatching { library.grantCoverFolder(tree) }.getOrDefault(false)
            if (!ok) {
                Toast.makeText(context, "Hãy chọn thư mục trên bộ nhớ máy hoặc thẻ nhớ", Toast.LENGTH_LONG).show()
            }
        }
    }
    Column(Modifier.padding(horizontal = 16.dp)) {
        Text(
            "Android chỉ cho app đọc file nhạc. Để hiện ảnh cover.jpg, folder.jpg đặt cạnh nhạc, " +
                "hãy chọn thư mục chứa nhạc (thường là Music). App chỉ đọc, không sửa gì.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        folders.forEach { tree ->
            Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Image, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    SafFolders.displayName(tree),
                    modifier = Modifier.weight(1f).padding(horizontal = 12.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                TextButton(onClick = { library.revokeCoverFolder(tree) }) { Text("Bỏ") }
            }
        }
        OutlinedButton(onClick = { pick.launch(SafFolders.musicFolderHint()) }, modifier = Modifier.padding(top = 8.dp)) {
            Text(if (folders.isEmpty()) "Chọn thư mục nhạc" else "Thêm thư mục")
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 4.dp),
    )
}

private fun scanSummary(scan: ScanState): String = when (scan) {
    ScanState.Idle -> "Chưa quét trong lần mở app này."
    is ScanState.Running -> "Đang quét ${scan.done}/${scan.total}…"
    is ScanState.Failed -> "Lần quét gần nhất lỗi: ${scan.message}"
    is ScanState.Finished -> with(scan.report) {
        buildString {
            append("Lần quét gần nhất: ${elapsedMs} ms")
            val changes = listOfNotNull(
                added.takeIf { it > 0u }?.let { "thêm $it" },
                updated.takeIf { it > 0u }?.let { "cập nhật $it" },
                removed.takeIf { it > 0u }?.let { "bỏ $it" },
            )
            append(if (changes.isEmpty()) ", không có thay đổi." else ", " + changes.joinToString(", ") + ".")
            if (tagFailures > 0u) append(" $tagFailures file không đọc được tag.")
        }
    }
}
