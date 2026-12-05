package dev.musicapp

import android.app.Application
import android.content.Context
import dev.musicapp.data.LibraryRepository
import dev.musicapp.player.PlayerController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class MusicApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}

/** DI thủ công — đủ cho một người làm; đổi sang Hilt khi số phụ thuộc tăng nhiều. */
class AppContainer(app: Application) {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val library = LibraryRepository(app, appScope)
    val player = PlayerController(app, appScope)
}

val Context.appContainer: AppContainer
    get() = (applicationContext as MusicApp).container
