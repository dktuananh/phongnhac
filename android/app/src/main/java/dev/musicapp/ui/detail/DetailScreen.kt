package dev.musicapp.ui.detail

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.automirrored.filled.TrendingUp
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.musicapp.AppContainer
import dev.musicapp.core.Track
import dev.musicapp.data.LibraryRepository
import dev.musicapp.data.M3uFiles
import dev.musicapp.ui.player.RepeatButton
import dev.musicapp.ui.components.Artwork
import dev.musicapp.ui.components.EmptyState
import dev.musicapp.ui.components.LoadingBox
import dev.musicapp.ui.components.LocalTrackActions
import dev.musicapp.ui.components.MenuExtra
import dev.musicapp.ui.components.PlaylistNameDialog
import dev.musicapp.ui.components.TrackRow
import dev.musicapp.ui.components.UNKNOWN_ALBUM
import dev.musicapp.ui.components.UNKNOWN_ARTIST
import dev.musicapp.ui.components.formatTotalDuration
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

sealed interface DetailSource {
    data class Album(val key: String) : DetailSource
    data class Artist(val key: String) : DetailSource
    data class Folder(val path: String) : DetailSource
    data class Playlist(val id: Long) : DetailSource
    data object Favorites : DetailSource
    data object Recent : DetailSource
    data object MostPlayed : DetailSource

    /** Danh sách phụ thuộc playlist/yêu thích/lịch sử (tải lại khi chúng đổi). */
    val isCollection: Boolean get() = this is Playlist || this is Favorites || this is Recent || this is MostPlayed
}

/** Một dòng; `position` là vị trí lưu trong playlist (chỉ có với [DetailSource.Playlist]). */
data class DetailRow(val track: Track, val position: UInt? = null)

data class DetailData(val rows: List<DetailRow>, val title: String?) {
    val tracks: List<Track> = rows.map { it.track }
}

@OptIn(ExperimentalCoroutinesApi::class)
class DetailViewModel(private val repo: LibraryRepository, private val source: DetailSource) : ViewModel() {
    private val trigger = if (source.isCollection) {
        combine(repo.version, repo.collectionsVersion) { a, b -> a to b }
    } else {
        repo.version
    }

    val data: StateFlow<DetailData?> = trigger
        .mapLatest { runCatching { load() }.getOrDefault(DetailData(emptyList(), null)) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private suspend fun load(): DetailData = when (source) {
        is DetailSource.Album -> DetailData(repo.albumTracks(source.key).map(::DetailRow), null)
        is DetailSource.Artist -> DetailData(
            repo.artistTracks(source.key).map(::DetailRow),
            repo.artistName(source.key),
        )
        is DetailSource.Folder -> DetailData(repo.folderTracks(source.path).map(::DetailRow), null)
        is DetailSource.Playlist -> DetailData(
            repo.playlistItems(source.id).map { DetailRow(it.track, it.position) },
            repo.playlists().firstOrNull { it.id == source.id }?.name,
        )
        DetailSource.Favorites -> DetailData(repo.favoriteTracks().map(::DetailRow), null)
        DetailSource.Recent -> DetailData(repo.recentTracks().map(::DetailRow), null)
        DetailSource.MostPlayed -> DetailData(repo.mostPlayed().map(::DetailRow), null)
    }

    fun removeAt(position: UInt) = launch { repo.removeFromPlaylist(playlistId(), position) }
    fun move(from: UInt, to: UInt) = launch { repo.moveInPlaylist(playlistId(), from, to) }
    fun rename(name: String) = launch { repo.renamePlaylist(playlistId(), name) }
    fun delete(onDone: () -> Unit) = viewModelScope.launch {
        runCatching { repo.deletePlaylist(playlistId()) }
        onDone()
    }

    suspend fun exportM3u(): String = repo.exportM3u(playlistId())

    private fun playlistId() = (source as DetailSource.Playlist).id
    private fun launch(block: suspend () -> Unit) = viewModelScope.launch { runCatching { block() } }
}

private data class Header(val title: String, val subtitle: String, val shape: androidx.compose.ui.graphics.Shape, val icon: ImageVector)

private fun header(source: DetailSource, data: DetailData): Header {
    val tracks = data.tracks
    val first = tracks.firstOrNull()
    val stats = "${tracks.size} bài · ${formatTotalDuration(tracks.sumOf { it.durationMs.toLong() })}"
    val square = RoundedCornerShape(12.dp)
    return when (source) {
        is DetailSource.Album -> Header(
            first?.album ?: UNKNOWN_ALBUM,
            listOfNotNull(first?.albumArtist ?: first?.artist ?: UNKNOWN_ARTIST, first?.year?.toString(), stats)
                .joinToString(" · "),
            square,
            Icons.Default.Album,
        )
        is DetailSource.Artist -> Header(
            data.title ?: UNKNOWN_ARTIST,
            "${tracks.map { it.albumKey }.distinct().size} album · $stats",
            CircleShape,
            Icons.Default.Person,
        )
        is DetailSource.Folder -> Header(File(source.path).name, "$stats\n${source.path}", square, Icons.Default.Folder)
        is DetailSource.Playlist -> Header(data.title ?: "Playlist", stats, square, Icons.AutoMirrored.Filled.QueueMusic)
        DetailSource.Favorites -> Header("Yêu thích", stats, square, Icons.Default.Favorite)
        DetailSource.Recent -> Header("Nghe gần đây", stats, square, Icons.Default.History)
        DetailSource.MostPlayed -> Header("Nghe nhiều", stats, square, Icons.AutoMirrored.Filled.TrendingUp)
    }
}

private fun emptyText(source: DetailSource): Pair<String, String> = when (source) {
    is DetailSource.Playlist -> "Playlist trống" to "Thêm bài bằng menu ⋮ → Thêm vào playlist… ở bất kỳ bài nào."
    DetailSource.Favorites -> "Chưa có bài yêu thích" to "Bấm ⋮ → Yêu thích trên một bài, hoặc trái tim ở màn Đang phát."
    DetailSource.Recent -> "Chưa nghe bài nào" to "Bài đã phát quá 30 giây sẽ hiện ở đây."
    DetailSource.MostPlayed -> "Chưa đủ dữ liệu" to "Bài nghe từ 2 lần trở lên sẽ hiện ở đây."
    else -> "Không còn bài nào" to "Các file có thể đã bị xoá hoặc di chuyển."
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DetailScreen(container: AppContainer, source: DetailSource, onBack: () -> Unit) {
    val vm: DetailViewModel = viewModel(key = source.toString()) {
        DetailViewModel(container.library, source)
    }
    val data by vm.data.collectAsStateWithLifecycle()
    val player by container.player.state.collectAsStateWithLifecycle()
    val actions = LocalTrackActions.current
    val d = data
    val head = d?.let { header(source, it) }
    val isPlaylist = source is DetailSource.Playlist

    Scaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = {
            TopAppBar(
                title = { Text(head?.title.orEmpty(), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Quay lại") }
                },
                actions = {
                    if (d != null && d.rows.isNotEmpty() && !isPlaylist && actions != null) {
                        IconButton(onClick = { actions.addToPlaylist(d.tracks) }) {
                            Icon(Icons.AutoMirrored.Filled.PlaylistAdd, "Thêm tất cả vào playlist")
                        }
                    }
                    if (isPlaylist && d != null) PlaylistMenu(container, vm, d, onDeleted = onBack)
                },
            )
        },
    ) { padding ->
        when {
            d == null -> LoadingBox()
            d.rows.isEmpty() -> Box(Modifier.padding(padding)) {
                val (title, message) = emptyText(source)
                EmptyState(title, message, head!!.icon)
            }
            isPlaylist -> PlaylistList(container, vm, d, head!!, Modifier.padding(padding))
            else -> LazyColumn(
                Modifier.padding(padding).fillMaxSize(),
                contentPadding = PaddingValues(bottom = 8.dp),
            ) {
                item { DetailHeader(source, head!!, d.tracks, container) }
                itemsIndexed(d.tracks, key = { _, t -> t.id }) { index, track ->
                    TrackRow(
                        track = track,
                        isCurrent = player.nowPlaying?.mediaId == track.id.toString(),
                        onClick = { container.player.play(d.tracks, index) },
                        showArtwork = source !is DetailSource.Album,
                        subtitle = when (source) {
                            is DetailSource.Album -> track.artist ?: UNKNOWN_ARTIST
                            is DetailSource.Artist -> listOfNotNull(track.album ?: UNKNOWN_ALBUM, track.artist)
                                .joinToString(" · ")
                            else -> listOfNotNull(track.artist ?: UNKNOWN_ARTIST, track.album).joinToString(" · ")
                        },
                    )
                }
            }
        }
    }
}

/** Playlist: kéo thả để sắp xếp, menu ⋮ có "Xoá khỏi playlist". */
@Composable
private fun PlaylistList(container: AppContainer, vm: DetailViewModel, data: DetailData, head: Header, modifier: Modifier) {
    val player by container.player.state.collectAsStateWithLifecycle()
    // Bản sao cục bộ để kéo mượt; đồng bộ lại sau mỗi lần dữ liệu đổi.
    var rows by remember { mutableStateOf(data.rows) }
    LaunchedEffect(data.rows) { rows = data.rows }
    val listState = rememberLazyListState()
    val reorder = rememberReorderableLazyListState(listState) { from, to ->
        // Tìm theo key (phần tử đầu LazyColumn là header, không kéo được).
        val a = rows.indexOfFirst { it.position?.toLong() == from.key }
        val b = rows.indexOfFirst { it.position?.toLong() == to.key }
        if (a >= 0 && b >= 0) rows = rows.toMutableList().apply { add(b, removeAt(a)) }
    }
    LazyColumn(
        modifier.fillMaxSize(),
        state = listState,
        contentPadding = PaddingValues(bottom = 8.dp),
    ) {
        item(key = "header") { DetailHeader(DetailSource.Playlist(0), head, data.tracks, container) }
        itemsIndexed(rows, key = { _, r -> r.position!!.toLong() }) { index, row ->
            ReorderableItem(reorder, key = row.position!!.toLong()) { isDragging ->
                Surface(tonalElevation = if (isDragging) 4.dp else 0.dp) {
                    TrackRow(
                        track = row.track,
                        isCurrent = player.nowPlaying?.mediaId == row.track.id.toString(),
                        onClick = { container.player.play(rows.map { it.track }, index) },
                        menuExtras = listOf(MenuExtra("Xoá khỏi playlist") { vm.removeAt(row.position) }),
                        trailing = {
                            IconButton(
                                onClick = {},
                                modifier = Modifier.draggableHandle(
                                    onDragStopped = {
                                        // Vị trí đích = vị trí lưu của dòng đang đứng ở chỗ thả (trong dữ liệu gốc).
                                        val to = rows.indexOfFirst { it.position == row.position }
                                        val target = data.rows.getOrNull(to)?.position
                                        if (target != null && target != row.position) vm.move(row.position, target)
                                    },
                                ),
                            ) { Icon(Icons.Default.DragHandle, "Kéo để sắp xếp") }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun PlaylistMenu(container: AppContainer, vm: DetailViewModel, data: DetailData, onDeleted: () -> Unit) {
    val context = LocalContext.current
    var open by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val name = data.title ?: "Playlist"
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(M3uFiles.CREATE_MIME_TYPE)
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        container.appScope.launch {
            val msg = runCatching {
                M3uFiles.write(context, uri, vm.exportM3u())
                "Đã xuất \"$name\" (${data.rows.size} bài)"
            }.getOrElse { "Không xuất được: ${it.message}" }
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
        }
    }

    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.Default.MoreVert, "Tuỳ chọn playlist") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text("Đổi tên") }, onClick = { open = false; renaming = true })
            DropdownMenuItem(
                text = { Text("Xuất file .m3u8") },
                onClick = {
                    open = false
                    exportLauncher.launch("${safeFileName(name)}.m3u8")
                },
            )
            DropdownMenuItem(text = { Text("Xoá playlist") }, onClick = { open = false; confirmDelete = true })
        }
    }
    if (renaming) {
        PlaylistNameDialog(
            title = "Đổi tên playlist",
            initial = name,
            confirmLabel = "Lưu",
            onConfirm = { vm.rename(it); renaming = false },
            onDismiss = { renaming = false },
        )
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Xoá playlist \"$name\"?") },
            text = { Text("Chỉ xoá danh sách, các file nhạc vẫn còn trên máy.") },
            confirmButton = {
                TextButton(onClick = { confirmDelete = false; vm.delete(onDeleted) }) { Text("Xoá") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Huỷ") } },
        )
    }
}

private fun safeFileName(name: String) = name.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().ifEmpty { "playlist" }

@Composable
private fun DetailHeader(source: DetailSource, head: Header, tracks: List<Track>, container: AppContainer) {
    Column(
        Modifier.fillMaxWidth().padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val artwork = if (source is DetailSource.Folder) null else tracks.firstNotNullOfOrNull { it.artwork }
        Artwork(artwork, Modifier.size(200.dp), head.shape, head.icon)
        Text(
            head.title,
            style = MaterialTheme.typography.headlineSmall,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 12.dp),
        )
        Text(
            head.subtitle,
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val player by container.player.state.collectAsStateWithLifecycle()
        Row(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(top = 12.dp),
        ) {
            Button(onClick = { container.player.play(tracks) }) {
                Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                Text("  Phát tất cả")
            }
            FilledTonalButton(onClick = { container.player.play(tracks, shuffle = true) }) {
                Icon(Icons.Default.Shuffle, contentDescription = null, modifier = Modifier.size(18.dp))
                Text("  Ngẫu nhiên")
            }
            // Chế độ lặp chung của trình phát: chọn trước rồi bấm Phát (lặp cả danh sách này / lặp một bài).
            RepeatButton(player.repeatMode, container.player::cycleRepeat)
        }
    }
}
