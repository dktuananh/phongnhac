package dev.musicapp.playback

import android.content.ComponentName
import android.content.Context
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import kotlinx.coroutines.guava.await

object PlayerConnection {
    /** Kết nối tới [MusicService]. Gọi trên main thread; nhớ `release()` khi xong. */
    suspend fun connect(context: Context): MediaController {
        val token = SessionToken(context, ComponentName(context, MusicService::class.java))
        return MediaController.Builder(context, token).buildAsync().await()
    }
}
