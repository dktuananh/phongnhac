package dev.musicapp.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.musicapp.player.PlayerController
import dev.musicapp.player.QueueEntry
import dev.musicapp.ui.components.Artwork
import dev.musicapp.ui.components.EmptyState
import dev.musicapp.ui.components.UNKNOWN_ARTIST
import dev.musicapp.ui.components.formatDuration
import dev.musicapp.ui.components.formatTotalDuration
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

/** Khoá ổn định cho một bài trong hàng đợi (một bài có thể xuất hiện nhiều lần). */
private data class Keyed(val key: String, val entry: QueueEntry)

private fun keyed(queue: List<QueueEntry>): List<Keyed> {
    val seen = HashMap<String, Int>()
    return queue.map { e ->
        val n = seen.merge(e.mediaId, 1, Int::plus)!!
        Keyed("${e.mediaId}#$n", e)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QueueScreen(controller: PlayerController, onBack: () -> Unit) {
    val state by controller.state.collectAsStateWithLifecycle()
    // Bản sao cục bộ để kéo thả mượt; đồng bộ lại mỗi khi hàng đợi của player đổi.
    var items by remember { mutableStateOf(keyed(state.queue)) }
    LaunchedEffect(state.queue) { items = keyed(state.queue) }

    val listState = rememberLazyListState()
    val reorderState = rememberReorderableLazyListState(listState) { from, to ->
        items = items.toMutableList().apply { add(to.index, removeAt(from.index)) }
    }
    // Khi xáo trộn, thứ tự hiển thị khác thứ tự playlist → tắt kéo thả.
    val canReorder = !state.shuffle

    LaunchedEffect(Unit) {
        val pos = state.queue.indexOfFirst { it.index == state.currentIndex }
        if (pos > 0) listState.scrollToItem(pos)
    }

    val remainingMs = run {
        val pos = state.queue.indexOfFirst { it.index == state.currentIndex }
        state.queue.drop(pos + 1).sumOf { it.durationMs }
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Hàng đợi", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "${state.queue.size} bài · còn ${formatTotalDuration(remainingMs)}" +
                                if (state.shuffle) " · đang xáo trộn" else "",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Quay lại") }
                },
                actions = {
                    if (state.queue.size > 1) {
                        TextButton(onClick = controller::clearUpcoming) { Text("Xoá các bài khác") }
                    }
                },
            )
        },
    ) { padding ->
        if (items.isEmpty()) {
            Column(Modifier.padding(padding)) { EmptyState("Hàng đợi trống", "Chọn một bài để bắt đầu phát.") }
            return@Scaffold
        }
        LazyColumn(
            state = listState,
            modifier = Modifier.padding(padding).fillMaxSize(),
            contentPadding = WindowInsets.navigationBars.asPaddingValues(),
        ) {
            items(items, key = { it.key }) { item ->
                ReorderableItem(reorderState, key = item.key, enabled = canReorder) { isDragging ->
                    var dragFrom by remember { mutableIntStateOf(-1) }
                    QueueRow(
                        entry = item.entry,
                        isCurrent = item.entry.index == state.currentIndex,
                        isDragging = isDragging,
                        onClick = { controller.skipTo(item.entry.index) },
                        onRemove = { controller.removeAt(item.entry.index) },
                        dragHandle = if (!canReorder) null else {
                            {
                                IconButton(
                                    onClick = {},
                                    modifier = Modifier.draggableHandle(
                                        onDragStarted = { dragFrom = item.entry.index },
                                        onDragStopped = {
                                            val to = items.indexOfFirst { it.key == item.key }
                                            if (dragFrom >= 0 && to >= 0) controller.move(dragFrom, to)
                                            dragFrom = -1
                                        },
                                    ),
                                ) { Icon(Icons.Default.DragHandle, "Kéo để sắp xếp") }
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun QueueRow(
    entry: QueueEntry,
    isCurrent: Boolean,
    isDragging: Boolean,
    onClick: () -> Unit,
    onRemove: () -> Unit,
    dragHandle: (@Composable () -> Unit)?,
) {
    val bg = when {
        isDragging -> MaterialTheme.colorScheme.surfaceContainerHighest
        isCurrent -> MaterialTheme.colorScheme.secondaryContainer
        else -> MaterialTheme.colorScheme.surface
    }
    Row(
        Modifier
            .fillMaxWidth()
            .background(bg)
            .clickable(onClick = onClick)
            .padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Artwork(entry.artworkUri, Modifier.size(44.dp))
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(
                entry.title,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                fontWeight = if (isCurrent) FontWeight.SemiBold else null,
                color = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            )
            Text(
                listOfNotNull(entry.artist ?: UNKNOWN_ARTIST, entry.durationMs.takeIf { it > 0 }?.let(::formatDuration))
                    .joinToString(" · "),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (!isCurrent) {
            IconButton(onClick = onRemove) { Icon(Icons.Default.Close, "Xoá khỏi hàng đợi") }
        }
        dragHandle?.invoke()
    }
}
