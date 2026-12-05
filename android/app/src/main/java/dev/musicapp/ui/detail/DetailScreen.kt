package dev.musicapp.ui.detail

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.musicapp.AppContainer
import dev.musicapp.core.Track
import dev.musicapp.data.LibraryRepository
import dev.musicapp.ui.components.Artwork
import dev.musicapp.ui.components.EmptyState
import dev.musicapp.ui.components.LoadingBox
import dev.musicapp.ui.components.TrackRow
import dev.musicapp.ui.components.UNKNOWN_ALBUM
import dev.musicapp.ui.components.UNKNOWN_ARTIST
import dev.musicapp.ui.components.formatTotalDuration
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn

sealed interface DetailSource {
    val key: String

    data class Album(override val key: String) : DetailSource
    data class Artist(override val key: String) : DetailSource
    data class Folder(override val key: String) : DetailSource
}

@OptIn(ExperimentalCoroutinesApi::class)
class DetailViewModel(repo: LibraryRepository, source: DetailSource) : ViewModel() {
    val tracks: StateFlow<List<Track>?> = repo.version
        .mapLatest {
            runCatching {
                when (source) {
                    is DetailSource.Album -> repo.albumTracks(source.key)
                    is DetailSource.Artist -> repo.artistTracks(source.key)
                    is DetailSource.Folder -> repo.folderTracks(source.key)
                }
            }.getOrDefault(emptyList())
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
}

private data class Header(val title: String, val subtitle: String)

private fun header(source: DetailSource, tracks: List<Track>): Header {
    val first = tracks.firstOrNull()
    val stats = "${tracks.size} bài · ${formatTotalDuration(tracks.sumOf { it.durationMs.toLong() })}"
    return when (source) {
        is DetailSource.Album -> Header(
            first?.album ?: UNKNOWN_ALBUM,
            listOfNotNull(first?.albumArtist ?: first?.artist ?: UNKNOWN_ARTIST, first?.year?.toString(), stats)
                .joinToString(" · "),
        )
        is DetailSource.Artist -> Header(
            first?.artist ?: UNKNOWN_ARTIST,
            "${tracks.map { it.albumKey }.distinct().size} album · $stats",
        )
        is DetailSource.Folder -> Header(File(source.key).name, "$stats\n${source.key}")
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DetailScreen(container: AppContainer, source: DetailSource, onBack: () -> Unit) {
    val vm: DetailViewModel = viewModel(key = source.toString()) {
        DetailViewModel(container.library, source)
    }
    val tracks by vm.tracks.collectAsStateWithLifecycle()
    val player by container.player.state.collectAsStateWithLifecycle()
    val list = tracks
    val head = list?.let { header(source, it) }

    Scaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = {
            TopAppBar(
                title = { Text(head?.title.orEmpty(), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Quay lại") }
                },
            )
        },
    ) { padding ->
        when {
            list == null -> LoadingBox()
            list.isEmpty() -> EmptyState("Không còn bài nào", "Các file có thể đã bị xoá hoặc di chuyển.")
            else -> LazyColumn(
                Modifier.padding(padding).fillMaxSize(),
                contentPadding = PaddingValues(bottom = 8.dp),
            ) {
                item {
                    DetailHeader(
                        source = source,
                        head = head!!,
                        artwork = list.firstNotNullOfOrNull { it.artwork },
                        onPlay = { container.player.play(list) },
                        onShuffle = { container.player.play(list, shuffle = true) },
                    )
                }
                itemsIndexed(list, key = { _, t -> t.id }) { index, track ->
                    TrackRow(
                        track = track,
                        isCurrent = player.nowPlaying?.mediaId == track.id.toString(),
                        onClick = { container.player.play(list, index) },
                        showArtwork = source !is DetailSource.Album,
                        subtitle = when (source) {
                            is DetailSource.Album -> track.artist ?: UNKNOWN_ARTIST
                            is DetailSource.Artist -> track.album ?: UNKNOWN_ALBUM
                            is DetailSource.Folder -> listOfNotNull(track.artist ?: UNKNOWN_ARTIST, track.album)
                                .joinToString(" · ")
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun DetailHeader(
    source: DetailSource,
    head: Header,
    artwork: String?,
    onPlay: () -> Unit,
    onShuffle: () -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val (shape, icon) = when (source) {
            is DetailSource.Album -> RoundedCornerShape(12.dp) to Icons.Default.Album
            is DetailSource.Artist -> CircleShape to Icons.Default.Person
            is DetailSource.Folder -> RoundedCornerShape(12.dp) to Icons.Default.Folder
        }
        Artwork(
            if (source is DetailSource.Folder) null else artwork,
            Modifier.size(200.dp),
            shape,
            icon,
        )
        Text(
            head.title,
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.padding(top = 12.dp),
        )
        Text(
            head.subtitle,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.padding(top = 12.dp),
        ) {
            Button(onClick = onPlay) {
                Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                Text("  Phát tất cả")
            }
            FilledTonalButton(onClick = onShuffle) {
                Icon(Icons.Default.Shuffle, contentDescription = null, modifier = Modifier.size(18.dp))
                Text("  Ngẫu nhiên")
            }
        }
    }
}
