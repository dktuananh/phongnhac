package dev.musicapp.ui.components

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.musicapp.AppContainer
import dev.musicapp.core.PlaylistSummary
import dev.musicapp.core.Track
import kotlinx.coroutines.launch

/** Hộp thoại nhập tên playlist (tạo mới / đổi tên). */
@Composable
fun PlaylistNameDialog(
    title: String,
    initial: String = "",
    confirmLabel: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var value by remember { mutableStateOf(TextFieldValue(initial, TextRange(0, initial.length))) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val valid = value.text.isNotBlank()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = value,
                onValueChange = { value = it },
                label = { Text("Tên playlist") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Sentences,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(onDone = { if (valid) onConfirm(value.text.trim()) }),
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
            )
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(value.text.trim()) }, enabled = valid) { Text(confirmLabel) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Huỷ") } },
    )
}

/** Chọn playlist để thêm [tracks] vào, hoặc tạo playlist mới. */
@Composable
fun AddToPlaylistDialog(container: AppContainer, tracks: List<Track>, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val library = container.library
    var creating by remember { mutableStateOf(false) }
    val playlists by produceState<List<PlaylistSummary>?>(null) {
        value = runCatching { library.playlists() }.getOrDefault(emptyList())
    }
    val ids = tracks.map { it.id }

    fun add(id: Long, name: String) {
        // appScope: hộp thoại đóng ngay, việc ghi vẫn chạy tiếp.
        container.appScope.launch {
            val added = runCatching { library.addToPlaylist(id, ids) }.getOrDefault(0)
            val msg = when {
                added == 0 -> "Đã có sẵn trong \"$name\""
                added == 1 && ids.size == 1 -> "Đã thêm vào \"$name\""
                else -> "Đã thêm $added bài vào \"$name\""
            }
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
        }
        onDismiss()
    }

    if (creating) {
        PlaylistNameDialog(
            title = "Playlist mới",
            confirmLabel = "Tạo",
            onConfirm = { name ->
                container.appScope.launch {
                    val id = runCatching { library.createPlaylist(name) }.getOrNull() ?: return@launch
                    add(id, name)
                }
            },
            onDismiss = onDismiss,
        )
        return
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (tracks.size == 1) "Thêm vào playlist" else "Thêm ${tracks.size} bài vào playlist") },
        text = {
            LazyColumn(Modifier.heightIn(max = 360.dp)) {
                item {
                    DialogRow(Icons.AutoMirrored.Filled.PlaylistAdd, "Playlist mới…") { creating = true }
                }
                items(playlists.orEmpty(), key = { it.id }) { p ->
                    DialogRow(Icons.AutoMirrored.Filled.QueueMusic, p.name, "${p.trackCount} bài") { add(p.id, p.name) }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Huỷ") } },
    )
}

@Composable
private fun DialogRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String? = null,
    onClick: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(24.dp), tint = MaterialTheme.colorScheme.primary)
        Text(
            title,
            modifier = Modifier.weight(1f).padding(horizontal = 16.dp),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        subtitle?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
