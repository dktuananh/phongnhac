package dev.musicapp.ui.search

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.musicapp.AppContainer
import dev.musicapp.core.SearchResults
import dev.musicapp.data.LibraryRepository
import dev.musicapp.ui.components.Artwork
import dev.musicapp.ui.components.EmptyState
import dev.musicapp.ui.components.ListRow
import dev.musicapp.ui.components.TrackRow
import dev.musicapp.ui.components.UNKNOWN_ALBUM
import dev.musicapp.ui.components.UNKNOWN_ARTIST
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn

private const val LIMIT = 50
private const val PREVIEW = 4

@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
class SearchViewModel(repo: LibraryRepository) : ViewModel() {
    val query = MutableStateFlow("")

    /** null = chưa gõ gì. */
    val results: StateFlow<SearchResults?> =
        combine(query.debounce { if (it.isBlank()) 0 else 150 }, repo.version) { q, _ -> q.trim() }
            .mapLatest { q ->
                if (q.isEmpty()) null
                else runCatching { repo.searchAll(q, LIMIT) }.getOrNull()
            }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchScreen(
    container: AppContainer,
    onBack: () -> Unit,
    onOpenAlbum: (String) -> Unit,
    onOpenArtist: (String) -> Unit,
) {
    val vm: SearchViewModel = viewModel { SearchViewModel(container.library) }
    val query by vm.query.collectAsStateWithLifecycle()
    val results by vm.results.collectAsStateWithLifecycle()
    val player by container.player.state.collectAsStateWithLifecycle()
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) { if (query.isEmpty()) focus.requestFocus() }
    // Mỗi nhóm hiện vài kết quả đầu, bấm "Xem tất cả" để mở rộng.
    var expanded by remember { mutableStateOf(setOf<String>()) }
    LaunchedEffect(query) { expanded = emptySet() }

    Scaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Quay lại") }
                },
                title = {
                    TextField(
                        value = query,
                        onValueChange = { vm.query.value = it },
                        placeholder = { Text("Bài hát, album, nghệ sĩ") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
                        trailingIcon = {
                            if (query.isNotEmpty()) {
                                IconButton(onClick = { vm.query.value = "" }) { Icon(Icons.Default.Close, "Xoá") }
                            }
                        },
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = Color.Transparent,
                            unfocusedContainerColor = Color.Transparent,
                            focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent,
                        ),
                        modifier = Modifier.fillMaxWidth().focusRequester(focus),
                    )
                },
            )
        },
    ) { padding ->
        val r = results
        val modifier = Modifier.padding(padding).fillMaxSize().imePadding()
        when {
            query.isBlank() -> Hint(modifier, "Tìm trong thư viện", "Gõ không dấu cũng được: \"son tung\", \"bai ca\".")
            r == null -> Unit // đang tìm lần đầu
            r.tracks.isEmpty() && r.albums.isEmpty() && r.artists.isEmpty() ->
                Hint(modifier, "Không tìm thấy", "Không có bài, album hay nghệ sĩ nào khớp \"${query.trim()}\".")
            else -> LazyColumn(modifier, contentPadding = PaddingValues(bottom = 8.dp)) {
                section("artists", "Nghệ sĩ", r.artists, expanded) { expanded = expanded + it }
                    ?.let { list ->
                        items(list, key = { "ar:" + it.key }) { a ->
                            ListRow(
                                title = a.name ?: UNKNOWN_ARTIST,
                                subtitle = "${a.albumCount} album · ${a.trackCount} bài",
                                leading = { Artwork(a.artwork, Modifier.size(48.dp), CircleShape, Icons.Default.Person) },
                                onClick = { onOpenArtist(a.key) },
                            )
                        }
                    }
                section("albums", "Album", r.albums, expanded) { expanded = expanded + it }
                    ?.let { list ->
                        items(list, key = { "al:" + it.key }) { a ->
                            ListRow(
                                title = a.title ?: UNKNOWN_ALBUM,
                                subtitle = "${a.artist ?: UNKNOWN_ARTIST} · ${a.trackCount} bài",
                                leading = { Artwork(a.artwork, Modifier.size(48.dp), placeholderIcon = Icons.Default.Album) },
                                onClick = { onOpenAlbum(a.key) },
                            )
                        }
                    }
                section("tracks", "Bài hát", r.tracks, expanded, preview = 8) { expanded = expanded + it }
                    ?.let { list ->
                        itemsIndexed(list, key = { _, t -> "t:" + t.id }) { i, t ->
                            TrackRow(
                                track = t,
                                isCurrent = player.nowPlaying?.mediaId == t.id.toString(),
                                onClick = {
                                    keyboard?.hide()
                                    container.player.play(r.tracks, i)
                                },
                            )
                        }
                    }
            }
        }
    }
}

/** Thêm tiêu đề nhóm (và nút "Xem tất cả" nếu dài); trả về phần danh sách cần hiện, null nếu nhóm rỗng. */
private fun <T> LazyListScope.section(
    id: String,
    title: String,
    list: List<T>,
    expanded: Set<String>,
    preview: Int = PREVIEW,
    onExpand: (String) -> Unit,
): List<T>? {
    if (list.isEmpty()) return null
    val showAll = id in expanded || list.size <= preview
    item(key = "h:$id") {
        androidx.compose.foundation.layout.Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 12.dp),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
        ) {
            Text(
                title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.weight(1f),
            )
            if (!showAll) {
                val more = if (list.size >= LIMIT) "$LIMIT+" else list.size.toString()
                TextButton(onClick = { onExpand(id) }) { Text("Xem tất cả ($more)") }
            }
        }
    }
    return if (showAll) list else list.take(preview)
}

@Composable
private fun Hint(modifier: Modifier, title: String, message: String) {
    androidx.compose.foundation.layout.Box(modifier) { EmptyState(title, message, Icons.Default.Search) }
}
