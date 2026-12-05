package dev.musicapp.ui.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.musicapp.core.AlbumSummary
import dev.musicapp.core.ArtistSummary
import dev.musicapp.core.FolderSummary
import dev.musicapp.core.PlaylistSummary
import dev.musicapp.core.Track
import dev.musicapp.core.TrackSort
import dev.musicapp.data.LibraryRepository
import dev.musicapp.data.ScanState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn

@OptIn(ExperimentalCoroutinesApi::class)
class LibraryViewModel(private val repo: LibraryRepository) : ViewModel() {

    val scanState: StateFlow<ScanState> = repo.scanState

    private val _sort = MutableStateFlow(TrackSort.TITLE)
    val sort: StateFlow<TrackSort> = _sort

    /** null = đang tải lần đầu. */
    val tracks: StateFlow<List<Track>?> =
        combine(repo.version, _sort) { _, s -> s }
            .mapLatest { s -> runCatching { repo.tracks(s) }.getOrDefault(emptyList()) }
            .asState()

    val albums: StateFlow<List<AlbumSummary>?> = load { repo.albums() }
    val artists: StateFlow<List<ArtistSummary>?> = load { repo.artists() }
    val folders: StateFlow<List<FolderSummary>?> = load { repo.folders() }
    val playlists: StateFlow<List<PlaylistSummary>?> =
        combine(repo.version, repo.collectionsVersion) { _, _ -> }
            .mapLatest { runCatching { repo.playlists() }.getOrDefault(emptyList()) }
            .asState()

    fun setSort(sort: TrackSort) {
        _sort.value = sort
    }

    fun rescan() = repo.requestSync()

    private fun <T> load(block: suspend () -> List<T>): StateFlow<List<T>?> =
        repo.version.mapLatest { runCatching { block() }.getOrDefault(emptyList()) }.asState()

    private fun <T> Flow<List<T>>.asState(): StateFlow<List<T>?> =
        stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
}
