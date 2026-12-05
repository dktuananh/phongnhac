package dev.musicapp

import android.app.Application
import android.content.Context
import dev.musicapp.data.LibraryRepository
import dev.musicapp.data.LibrarySettings
import dev.musicapp.playback.MediaCatalog
import dev.musicapp.playback.PlayHistory
import dev.musicapp.playback.PlaybackHost
import dev.musicapp.playback.PlaybackSettings
import dev.musicapp.playback.QueueStore
import dev.musicapp.player.LibraryCatalog
import dev.musicapp.player.LibraryQueueStore
import dev.musicapp.player.PlayerController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class MusicApp : Application(), PlaybackHost {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }

    override val queueStore: QueueStore get() = container.queueStore
    override val playHistory: PlayHistory get() = container.queueStore
    override val catalog: MediaCatalog get() = container.catalog
}

/** DI thủ công — đủ cho một người làm; đổi sang Hilt khi số phụ thuộc tăng nhiều. */
class AppContainer(app: Application) {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val settings = LibrarySettings(app)
    val library = LibraryRepository(app, appScope, settings)
    val queueStore = LibraryQueueStore(library)
    val catalog = LibraryCatalog(library)
    val player = PlayerController(app, appScope)
    val sound = PlaybackSettings.get(app)
}

val Context.appContainer: AppContainer
    get() = (applicationContext as MusicApp).container
