package dev.musicapp.ui

import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import dev.musicapp.AppContainer
import dev.musicapp.player.PlayerController
import dev.musicapp.player.PlayerState
import dev.musicapp.ui.components.Artwork
import dev.musicapp.ui.components.LocalTrackActions
import dev.musicapp.ui.components.TrackActions
import dev.musicapp.ui.player.NowPlayingScreen
import dev.musicapp.ui.player.QueueScreen
import dev.musicapp.ui.settings.SettingsScreen
import dev.musicapp.ui.settings.SoundScreen
import dev.musicapp.ui.player.LyricsScreen
import dev.musicapp.ui.detail.DetailScreen
import dev.musicapp.ui.detail.DetailSource
import dev.musicapp.ui.library.LibraryScreen
import dev.musicapp.ui.library.SmartList
import dev.musicapp.ui.search.SearchScreen
import dev.musicapp.ui.components.AddToPlaylistDialog
import dev.musicapp.core.Track
import kotlinx.coroutines.launch

private object Routes {
    const val LIBRARY = "library"
    const val ALBUM = "album/{key}"
    const val ARTIST = "artist/{key}"
    const val FOLDER = "folder/{key}"
    const val PLAYER = "player"
    const val QUEUE = "queue"
    const val SETTINGS = "settings"
    const val SOUND = "sound"
    const val LYRICS = "lyrics"
    const val SEARCH = "search"
    const val PLAYLIST = "playlist/{id}"
    const val SMART = "smart/{key}"

    fun album(key: String) = "album/${Uri.encode(key)}"
    fun artist(key: String) = "artist/${Uri.encode(key)}"
    fun folder(path: String) = "folder/${Uri.encode(path)}"
    fun playlist(id: Long) = "playlist/$id"
    fun smart(list: SmartList) = "smart/${list.name}"
}

@Composable
fun MusicAppRoot(container: AppContainer) {
    val context = LocalContext.current
    var granted by remember { mutableStateOf(hasAudioPermission(context)) }
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { granted = hasAudioPermission(context) }

    LaunchedEffect(granted) {
        container.player.connect()
        if (granted) {
            container.library.startObserving()
            container.library.requestSync()
        }
    }

    if (!granted) {
        PermissionScreen { launcher.launch(requiredPermissions()) }
        return
    }

    val nav = rememberNavController()
    val player by container.player.state.collectAsStateWithLifecycle()
    val keyArg = listOf(navArgument("key") { type = NavType.StringType })

    val route = nav.currentBackStackEntryAsState().value?.destination?.route
    var addToPlaylist by remember { mutableStateOf<List<Track>?>(null) }
    LaunchedEffect(Unit) { container.library.loadFavorites() }
    val trackActions = remember(nav) {
        TrackActions(
            playNext = {
                container.player.playNext(listOf(it))
                Toast.makeText(context, "Sẽ phát tiếp theo", Toast.LENGTH_SHORT).show()
            },
            addToQueue = {
                container.player.addToQueue(listOf(it))
                Toast.makeText(context, "Đã thêm vào hàng đợi", Toast.LENGTH_SHORT).show()
            },
            openAlbum = { nav.navigate(Routes.album(it.albumKey)) },
            openArtist = { nav.navigate(Routes.artist(it.artistKey)) },
            addToPlaylist = { addToPlaylist = it },
            setFavorite = { track, favorite ->
                container.appScope.launch { runCatching { container.library.setFavorite(track.id, favorite) } }
                Toast.makeText(
                    context,
                    if (favorite) "Đã thêm vào Yêu thích" else "Đã bỏ khỏi Yêu thích",
                    Toast.LENGTH_SHORT,
                ).show()
            },
            favoriteIds = container.library.favoriteIds,
        )
    }

    CompositionLocalProvider(LocalTrackActions provides trackActions) {
        Column(Modifier.fillMaxSize()) {
            NavHost(nav, startDestination = Routes.LIBRARY, modifier = Modifier.weight(1f)) {
                composable(Routes.LIBRARY) {
                    LibraryScreen(
                        container = container,
                        onOpenAlbum = { nav.navigate(Routes.album(it)) },
                        onOpenArtist = { nav.navigate(Routes.artist(it)) },
                        onOpenFolder = { nav.navigate(Routes.folder(it)) },
                        onOpenSettings = { nav.navigate(Routes.SETTINGS) },
                        onOpenSearch = { nav.navigate(Routes.SEARCH) },
                        onOpenPlaylist = { nav.navigate(Routes.playlist(it)) },
                        onOpenSmartList = { nav.navigate(Routes.smart(it)) },
                    )
                }
                composable(Routes.SEARCH) {
                    SearchScreen(
                        container = container,
                        onBack = { nav.popBackStack() },
                        onOpenAlbum = { nav.navigate(Routes.album(it)) },
                        onOpenArtist = { nav.navigate(Routes.artist(it)) },
                    )
                }
                composable(Routes.PLAYLIST, listOf(navArgument("id") { type = NavType.LongType })) { entry ->
                    val id = entry.arguments?.getLong("id") ?: 0L
                    DetailScreen(container, DetailSource.Playlist(id), onBack = { nav.popBackStack() })
                }
                composable(Routes.SMART, keyArg) { entry ->
                    val source = when (runCatching { SmartList.valueOf(entry.key()) }.getOrNull()) {
                        SmartList.RECENT -> DetailSource.Recent
                        SmartList.MOST_PLAYED -> DetailSource.MostPlayed
                        else -> DetailSource.Favorites
                    }
                    DetailScreen(container, source, onBack = { nav.popBackStack() })
                }
                composable(Routes.ALBUM, keyArg) { entry ->
                    DetailScreen(container, DetailSource.Album(entry.key()), onBack = { nav.popBackStack() })
                }
                composable(Routes.ARTIST, keyArg) { entry ->
                    DetailScreen(container, DetailSource.Artist(entry.key()), onBack = { nav.popBackStack() })
                }
                composable(Routes.FOLDER, keyArg) { entry ->
                    DetailScreen(container, DetailSource.Folder(entry.key()), onBack = { nav.popBackStack() })
                }
                composable(Routes.PLAYER) {
                    NowPlayingScreen(
                        controller = container.player,
                        favoriteIds = container.library.favoriteIds,
                        onSetFavorite = { id, fav ->
                            container.appScope.launch { runCatching { container.library.setFavorite(id, fav) } }
                        },
                        onClose = { nav.popBackStack() },
                        onOpenQueue = { nav.navigate(Routes.QUEUE) },
                        sound = container.sound,
                        onOpenLyrics = { nav.navigate(Routes.LYRICS) },
                        onOpenSound = { nav.navigate(Routes.SOUND) },
                        onOpenAlbum = { nav.navigate(Routes.album(it)) },
                        onOpenArtist = { nav.navigate(Routes.artist(it)) },
                    )
                }
                composable(Routes.SETTINGS) {
                    SettingsScreen(
                        container,
                        onBack = { nav.popBackStack() },
                        onOpenSound = { nav.navigate(Routes.SOUND) },
                    )
                }
                composable(Routes.SOUND) {
                    SoundScreen(container.sound, onBack = { nav.popBackStack() })
                }
                composable(Routes.LYRICS) {
                    LyricsScreen(container, onBack = { nav.popBackStack() })
                }
                composable(Routes.QUEUE) {
                    QueueScreen(container.player, onBack = { nav.popBackStack() })
                }
            }
            addToPlaylist?.let { tracks ->
                AddToPlaylistDialog(container, tracks) { addToPlaylist = null }
            }
            if (route != Routes.PLAYER && route != Routes.QUEUE) {
                MiniPlayer(player, container.player) {
                    nav.navigate(Routes.PLAYER) { launchSingleTop = true }
                }
            }
        }
    }
}

private fun androidx.navigation.NavBackStackEntry.key(): String =
    arguments?.getString("key").orEmpty()

@Composable
private fun MiniPlayer(state: PlayerState, controller: PlayerController, onOpen: () -> Unit) {
    val now = state.nowPlaying
    if (now == null) {
        Spacer(Modifier.navigationBarsPadding())
        return
    }
    Surface(tonalElevation = 3.dp) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onOpen)
                .navigationBarsPadding()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Artwork(now.artworkUri, Modifier.size(44.dp))
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(now.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                now.artist?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            IconButton(onClick = controller::previous) { Icon(Icons.Default.SkipPrevious, "Bài trước") }
            IconButton(onClick = controller::togglePlay) {
                if (state.isPlaying) Icon(Icons.Default.Pause, "Tạm dừng")
                else Icon(Icons.Default.PlayArrow, "Phát")
            }
            IconButton(onClick = controller::next) { Icon(Icons.Default.SkipNext, "Bài tiếp") }
        }
    }
}

@Composable
private fun PermissionScreen(onRequest: () -> Unit) {
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().padding(32.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            Icons.Default.LibraryMusic,
            contentDescription = null,
            modifier = Modifier.size(72.dp),
            tint = MaterialTheme.colorScheme.primary,
        )
        Text("Cho phép đọc nhạc trên máy", style = MaterialTheme.typography.titleLarge)
        Text(
            "App chỉ đọc các file nhạc có sẵn trên máy để phát offline. Không có gì được gửi lên mạng.",
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Button(onClick = onRequest) { Text("Cấp quyền") }
    }
}
