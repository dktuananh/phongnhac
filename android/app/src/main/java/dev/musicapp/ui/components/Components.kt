package dev.musicapp.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.SubcomposeAsyncImage
import dev.musicapp.core.Track
import java.io.File
import kotlinx.coroutines.flow.StateFlow

const val UNKNOWN_ARTIST = "Nghệ sĩ không rõ"
const val UNKNOWN_ALBUM = "Album không rõ"

/** Hành động trên một bài (menu ⋮). Cung cấp ở gốc UI qua [LocalTrackActions]. */
class TrackActions(
    val playNext: (Track) -> Unit,
    val addToQueue: (Track) -> Unit,
    val openAlbum: (Track) -> Unit,
    val openArtist: (Track) -> Unit,
    val addToPlaylist: (List<Track>) -> Unit,
    val setFavorite: (Track, Boolean) -> Unit,
    val favoriteIds: StateFlow<Set<Long>>,
)

/** Mục thêm vào menu ⋮ của bài theo ngữ cảnh (vd "Xoá khỏi playlist"). */
class MenuExtra(val label: String, val onClick: () -> Unit)

val LocalTrackActions = staticCompositionLocalOf<TrackActions?> { null }

/** Ảnh bìa; `model` là đường dẫn file (String), File hoặc Uri. Không có ảnh → biểu tượng nốt nhạc. */
@Composable
fun Artwork(
    model: Any?,
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(8.dp),
    placeholderIcon: ImageVector = Icons.Default.MusicNote,
) {
    Box(
        modifier = modifier.clip(shape).background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        val placeholder = @Composable {
            Icon(
                placeholderIcon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxSize(0.45f),
            )
        }
        if (model == null) {
            placeholder()
        } else {
            SubcomposeAsyncImage(
                model = if (model is String) File(model) else model,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
                loading = { placeholder() },
                error = { placeholder() },
            )
        }
    }
}

@Composable
fun TrackRow(
    track: Track,
    isCurrent: Boolean,
    onClick: () -> Unit,
    showArtwork: Boolean = true,
    subtitle: String = listOfNotNull(track.artist ?: UNKNOWN_ARTIST, track.album).joinToString(" · "),
    menuExtras: List<MenuExtra> = emptyList(),
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showArtwork) {
            Artwork(track.artwork, Modifier.size(48.dp))
        } else {
            Text(
                track.trackNumber?.toString() ?: "–",
                modifier = Modifier.width(32.dp),
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(
                track.title,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                fontWeight = if (isCurrent) FontWeight.SemiBold else null,
                color = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            )
            Text(
                subtitle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            formatDuration(track.durationMs.toLong()),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        LocalTrackActions.current?.let { TrackMenu(track, it, menuExtras) }
        trailing?.invoke()
    }
}

@Composable
private fun TrackMenu(track: Track, actions: TrackActions, extras: List<MenuExtra>) {
    var open by remember { mutableStateOf(false) }
    val favoriteIds by actions.favoriteIds.collectAsState()
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.Default.MoreVert, "Tuỳ chọn") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            val favorite = track.id in favoriteIds
            val items = listOf(
                MenuExtra("Phát tiếp theo") { actions.playNext(track) },
                MenuExtra("Thêm vào hàng đợi") { actions.addToQueue(track) },
                MenuExtra("Thêm vào playlist…") { actions.addToPlaylist(listOf(track)) },
                MenuExtra(if (favorite) "Bỏ yêu thích" else "Yêu thích") { actions.setFavorite(track, !favorite) },
                MenuExtra("Đi tới album") { actions.openAlbum(track) },
                MenuExtra("Đi tới nghệ sĩ") { actions.openArtist(track) },
            ) + extras
            items.forEach { item ->
                DropdownMenuItem(
                    text = { Text(item.label) },
                    onClick = {
                        open = false
                        item.onClick()
                    },
                )
            }
        }
    }
}

@Composable
fun ListRow(
    title: String,
    subtitle: String,
    leading: @Composable () -> Unit,
    onClick: () -> Unit,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        leading()
        Column(Modifier.weight(1f)) {
            Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                subtitle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        trailing?.invoke()
    }
}

@Composable
fun LoadingBox() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
}

@Composable
fun EmptyState(title: String, message: String, icon: ImageVector = Icons.Default.MusicNote) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(56.dp), tint = MaterialTheme.colorScheme.outline)
        Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 16.dp))
        Text(
            message,
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 8.dp),
        )
    }
}

fun formatDuration(ms: Long): String {
    val totalSec = ms / 1000
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    val s = totalSec % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

/** "1 giờ 5 phút", "35 phút". */
fun formatTotalDuration(ms: Long): String {
    val totalMin = (ms + 30_000) / 60_000
    val h = totalMin / 60
    val m = totalMin % 60
    return when {
        h > 0 && m > 0 -> "$h giờ $m phút"
        h > 0 -> "$h giờ"
        else -> "$m phút"
    }
}
