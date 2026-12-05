package dev.musicapp.ui.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.musicapp.AppContainer
import dev.musicapp.core.AlbumSummary
import dev.musicapp.core.TrackSort
import dev.musicapp.data.ScanState
import dev.musicapp.ui.components.Artwork
import dev.musicapp.ui.components.EmptyState
import dev.musicapp.ui.components.ListRow
import dev.musicapp.ui.components.LoadingBox
import dev.musicapp.ui.components.TrackRow
import dev.musicapp.ui.components.UNKNOWN_ALBUM
import dev.musicapp.ui.components.UNKNOWN_ARTIST
import kotlinx.coroutines.launch

private val TABS = listOf("Bài hát", "Album", "Nghệ sĩ", "Thư mục")

private val SORT_LABELS = listOf(
    TrackSort.TITLE to "Tên bài",
    TrackSort.ARTIST to "Nghệ sĩ",
    TrackSort.ALBUM to "Album",
    TrackSort.RECENTLY_ADDED to "Mới thêm",
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    container: AppContainer,
    onOpenAlbum: (String) -> Unit,
    onOpenArtist: (String) -> Unit,
    onOpenFolder: (String) -> Unit,
) {
    val vm: LibraryViewModel = viewModel { LibraryViewModel(container.library) }
    val pager = rememberPagerState { TABS.size }
    val scope = rememberCoroutineScope()
    val scan by vm.scanState.collectAsStateWithLifecycle()

    Scaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = {
            Column {
                TopAppBar(
                    title = { Text("Thư viện") },
                    actions = {
                        if (pager.currentPage == 0) SortMenu(vm)
                        IconButton(onClick = vm::rescan) { Icon(Icons.Default.Refresh, "Quét lại") }
                    },
                )
                ScanBanner(scan)
                PrimaryTabRow(selectedTabIndex = pager.currentPage) {
                    TABS.forEachIndexed { i, title ->
                        Tab(
                            selected = pager.currentPage == i,
                            onClick = { scope.launch { pager.animateScrollToPage(i) } },
                            text = { Text(title) },
                        )
                    }
                }
            }
        },
    ) { padding ->
        HorizontalPager(
            state = pager,
            modifier = Modifier.padding(padding).fillMaxSize(),
            beyondViewportPageCount = 1,
        ) { page ->
            when (page) {
                0 -> SongsPage(vm, container)
                1 -> AlbumsPage(vm, onOpenAlbum)
                2 -> ArtistsPage(vm, onOpenArtist)
                else -> FoldersPage(vm, onOpenFolder)
            }
        }
    }
}

@Composable
private fun SortMenu(vm: LibraryViewModel) {
    var open by remember { mutableStateOf(false) }
    val current by vm.sort.collectAsStateWithLifecycle()
    IconButton(onClick = { open = true }) { Icon(Icons.AutoMirrored.Filled.Sort, "Sắp xếp") }
    DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
        SORT_LABELS.forEach { (sort, label) ->
            DropdownMenuItem(
                text = { Text(label) },
                leadingIcon = { RadioButton(selected = sort == current, onClick = null) },
                onClick = {
                    vm.setSort(sort)
                    open = false
                },
            )
        }
    }
}

@Composable
private fun ScanBanner(scan: ScanState) {
    when (scan) {
        is ScanState.Running -> if (scan.total > 0) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                LinearProgressIndicator(
                    progress = { scan.done.toFloat() / scan.total },
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    "Đang quét ${scan.done}/${scan.total} bài…",
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
        is ScanState.Failed -> Text(
            "Quét lỗi: ${scan.message}",
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
        else -> Unit
    }
}

@Composable
private fun SongsPage(vm: LibraryViewModel, container: AppContainer) {
    val tracks by vm.tracks.collectAsStateWithLifecycle()
    val player by container.player.state.collectAsStateWithLifecycle()
    val list = tracks ?: return LoadingBox()
    if (list.isEmpty()) return NoMusic()
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 8.dp)) {
        item {
            FilledTonalButton(
                onClick = { container.player.play(list, shuffle = true) },
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                Icon(Icons.Default.Shuffle, contentDescription = null, modifier = Modifier.size(18.dp))
                Text("  Phát ngẫu nhiên ${list.size} bài")
            }
        }
        itemsIndexed(list, key = { _, t -> t.id }) { index, track ->
            TrackRow(
                track = track,
                isCurrent = player.nowPlaying?.mediaId == track.id.toString(),
                onClick = { container.player.play(list, index) },
            )
        }
    }
}

@Composable
private fun AlbumsPage(vm: LibraryViewModel, onOpen: (String) -> Unit) {
    val albums by vm.albums.collectAsStateWithLifecycle()
    val list = albums ?: return LoadingBox()
    if (list.isEmpty()) return NoMusic()
    LazyVerticalGrid(
        columns = GridCells.Adaptive(152.dp),
        contentPadding = PaddingValues(12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        items(list, key = { it.key }) { album -> AlbumCard(album) { onOpen(album.key) } }
    }
}

@Composable
private fun AlbumCard(album: AlbumSummary, onClick: () -> Unit) {
    Column(Modifier.clickable(onClick = onClick)) {
        Artwork(
            album.artwork,
            Modifier.fillMaxWidth().aspectRatio(1f),
            placeholderIcon = Icons.Default.Album,
        )
        Text(
            album.title ?: UNKNOWN_ALBUM,
            style = MaterialTheme.typography.titleSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp),
        )
        Text(
            album.artist ?: UNKNOWN_ARTIST,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ArtistsPage(vm: LibraryViewModel, onOpen: (String) -> Unit) {
    val artists by vm.artists.collectAsStateWithLifecycle()
    val list = artists ?: return LoadingBox()
    if (list.isEmpty()) return NoMusic()
    LazyColumn(Modifier.fillMaxSize()) {
        items(list, key = { it.key }) { artist ->
            ListRow(
                title = artist.name ?: UNKNOWN_ARTIST,
                subtitle = "${artist.albumCount} album · ${artist.trackCount} bài",
                leading = {
                    Artwork(artist.artwork, Modifier.size(48.dp), CircleShape, Icons.Default.Person)
                },
                onClick = { onOpen(artist.key) },
            )
        }
    }
}

@Composable
private fun FoldersPage(vm: LibraryViewModel, onOpen: (String) -> Unit) {
    val folders by vm.folders.collectAsStateWithLifecycle()
    val list = folders ?: return LoadingBox()
    if (list.isEmpty()) return NoMusic()
    LazyColumn(Modifier.fillMaxSize()) {
        items(list, key = { it.path }) { folder ->
            ListRow(
                title = folder.name,
                subtitle = "${folder.trackCount} bài · ${folder.path}",
                leading = { Artwork(null, Modifier.size(48.dp), placeholderIcon = Icons.Default.Folder) },
                onClick = { onOpen(folder.path) },
            )
        }
    }
}

@Composable
private fun NoMusic() = EmptyState(
    title = "Chưa có bài hát nào",
    message = "Chép nhạc vào thư mục Music trên máy, rồi bấm nút Quét lại.",
)
