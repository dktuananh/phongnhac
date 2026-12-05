package dev.musicapp.ui.player

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Lyrics
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.musicapp.AppContainer
import dev.musicapp.core.Lyrics
import dev.musicapp.core.LyricsSource
import dev.musicapp.ui.components.EmptyState
import dev.musicapp.ui.components.LoadingBox
import dev.musicapp.ui.components.UNKNOWN_ARTIST

/** Trạng thái tải lời của bài đang phát. */
private sealed interface LyricsState {
    data object Loading : LyricsState
    data object None : LyricsState
    data class Loaded(val lyrics: Lyrics) : LyricsState
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LyricsScreen(container: AppContainer, onBack: () -> Unit) {
    val state by container.player.state.collectAsStateWithLifecycle()
    val now = state.nowPlaying
    val mediaId = now?.mediaId

    val lyrics by produceState<LyricsState>(LyricsState.Loading, mediaId) {
        value = LyricsState.Loading
        val id = mediaId?.toLongOrNull()
        val path = id?.let { runCatching { container.library.tracksByIds(listOf(it)) }.getOrNull()?.firstOrNull()?.path }
        val l = path?.let { runCatching { container.library.lyrics(it) }.getOrNull() }
        value = if (l == null) LyricsState.None else LyricsState.Loaded(l)
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Quay lại") }
                },
                title = {
                    androidx.compose.foundation.layout.Column {
                        Text(now?.title ?: "Lời bài hát", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            now?.artist ?: UNKNOWN_ARTIST,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
            )
        },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            when (val l = lyrics) {
                LyricsState.Loading -> LoadingBox()
                LyricsState.None -> EmptyState(
                    "Bài này chưa có lời",
                    "Đặt file .lrc cùng tên cạnh file nhạc (vd \"Bài hát.mp3\" → \"Bài hát.lrc\"), " +
                        "hoặc dùng file có lời nhúng trong tag.",
                    Icons.Default.Lyrics,
                )
                is LyricsState.Loaded -> if (l.lyrics.synced) {
                    SyncedLyrics(container, l.lyrics, mediaId.orEmpty())
                } else {
                    PlainLyrics(l.lyrics)
                }
            }
        }
    }
}

@Composable
private fun SyncedLyrics(container: AppContainer, lyrics: Lyrics, mediaId: String) {
    val controller = container.player
    val position by remember(controller) { controller.positionUpdates(200) }.collectAsStateWithLifecycle(0L)
    val lines = lyrics.lines
    // Dòng hiện tại: dòng cuối có thời điểm ≤ vị trí phát (sớm 150 ms cho kịp mắt).
    val current by remember(lines) {
        derivedStateOf {
            val p = position + 150
            lines.indexOfLast { (it.timeMs?.toLong() ?: Long.MAX_VALUE) <= p }
        }
    }
    val listState = rememberLazyListState()
    // Người dùng tự cuộn → tạm dừng tự cuộn 4 giây.
    var userScrolledAt by remember { mutableLongStateOf(0L) }
    LaunchedEffect(listState) {
        listState.interactionSource.interactions.collect {
            if (it is DragInteraction.Start || it is DragInteraction.Stop) userScrolledAt = System.currentTimeMillis()
        }
    }
    LaunchedEffect(current, mediaId) {
        if (current < 0 || System.currentTimeMillis() - userScrolledAt < 4_000) return@LaunchedEffect
        // Đưa dòng hiện tại về khoảng 1/3 màn hình.
        val info = listState.layoutInfo
        val target = info.visibleItemsInfo.firstOrNull { it.index == current }
        val anchor = info.viewportSize.height / 3
        if (target != null) {
            listState.animateScrollBy((target.offset - anchor).toFloat())
        } else {
            listState.scrollToItem(current, -anchor)
        }
    }

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 24.dp, vertical = 160.dp),
    ) {
        itemsIndexed(lines) { i, line ->
            val active = i == current
            Text(
                line.text.ifEmpty { "♪" },
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                color = when {
                    active -> MaterialTheme.colorScheme.primary
                    i < current -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { line.timeMs?.let { controller.seekTo(it.toLong()) } }
                    .padding(vertical = 10.dp),
            )
        }
        item { SourceNote(lyrics.source, synced = true) }
    }
}

@Composable
private fun PlainLyrics(lyrics: Lyrics) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 24.dp, vertical = 24.dp),
    ) {
        itemsIndexed(lyrics.lines) { _, line ->
            Text(
                line.text,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(vertical = 3.dp),
            )
        }
        item { SourceNote(lyrics.source, synced = false) }
    }
}

@Composable
private fun SourceNote(source: LyricsSource, synced: Boolean) {
    Text(
        when (source) {
            LyricsSource.LRC_FILE -> "Lời từ file .lrc cạnh bài hát"
            LyricsSource.EMBEDDED -> "Lời nhúng trong file nhạc"
        } + if (synced) " · chạm một dòng để tua tới đó" else "",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.outline,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(top = 32.dp),
    )
}
