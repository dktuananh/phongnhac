package dev.musicapp.ui.library

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.automirrored.filled.TrendingUp
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.History
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.musicapp.AppContainer
import dev.musicapp.data.M3uFiles
import dev.musicapp.ui.components.Artwork
import dev.musicapp.ui.components.ListRow
import dev.musicapp.ui.components.LoadingBox
import dev.musicapp.ui.components.PlaylistNameDialog
import dev.musicapp.ui.components.formatTotalDuration
import kotlinx.coroutines.launch

/** Danh sách tự động (không lưu như playlist). */
enum class SmartList(val title: String, val subtitle: String, val icon: ImageVector) {
    FAVORITES("Yêu thích", "Bài bạn đã đánh dấu", Icons.Default.Favorite),
    RECENT("Nghe gần đây", "100 bài nghe gần nhất", Icons.Default.History),
    MOST_PLAYED("Nghe nhiều", "Bài nghe từ 2 lần trở lên", Icons.AutoMirrored.Filled.TrendingUp),
}

@Composable
internal fun PlaylistsPage(
    vm: LibraryViewModel,
    container: AppContainer,
    onOpenPlaylist: (Long) -> Unit,
    onOpenSmart: (SmartList) -> Unit,
) {
    val context = LocalContext.current
    val playlists by vm.playlists.collectAsStateWithLifecycle()
    var creating by remember { mutableStateOf(false) }
    val library = container.library

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        container.appScope.launch {
            runCatching {
                val file = M3uFiles.read(context, uri)
                library.importM3u(file.name, file.content, file.baseDir) to file.name
            }.onSuccess { (result, name) ->
                val missing = result.missing.size
                val msg = buildString {
                    append("Đã nhập \"$name\": ${result.matched} bài")
                    if (missing > 0) append(", $missing bài không có trên máy")
                }
                Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                onOpenPlaylist(result.playlistId)
            }.onFailure {
                Toast.makeText(context, "Không nhập được: ${it.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    val list = playlists ?: return LoadingBox()
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 8.dp)) {
        items(SmartList.entries, key = { it.name }) { smart ->
            ListRow(
                title = smart.title,
                subtitle = smart.subtitle,
                leading = { Artwork(null, Modifier.size(48.dp), placeholderIcon = smart.icon) },
                onClick = { onOpenSmart(smart) },
            )
        }
        item(key = "actions") {
            Row(
                Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                FilledTonalButton(onClick = { creating = true }) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text("  Playlist mới")
                }
                OutlinedButton(onClick = { importLauncher.launch(M3uFiles.OPEN_MIME_TYPES) }) {
                    Icon(Icons.Default.FileOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text("  Nhập .m3u")
                }
            }
        }
        if (list.isEmpty()) {
            item(key = "empty") {
                Text(
                    "Chưa có playlist nào. Tạo mới, nhập file .m3u, hoặc chọn ⋮ → Thêm vào playlist… trên một bài.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }
        items(list, key = { "p:" + it.id }) { p ->
            ListRow(
                title = p.name,
                subtitle = "${p.trackCount} bài · ${formatTotalDuration(p.durationMs.toLong())}",
                leading = {
                    Artwork(p.artwork, Modifier.size(48.dp), placeholderIcon = Icons.AutoMirrored.Filled.QueueMusic)
                },
                onClick = { onOpenPlaylist(p.id) },
            )
        }
    }

    if (creating) {
        PlaylistNameDialog(
            title = "Playlist mới",
            confirmLabel = "Tạo",
            onConfirm = { name ->
                creating = false
                container.appScope.launch {
                    runCatching { library.createPlaylist(name) }.onSuccess(onOpenPlaylist)
                }
            },
            onDismiss = { creating = false },
        )
    }
}
