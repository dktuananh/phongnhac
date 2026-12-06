package dev.musicapp

import android.content.ComponentName
import android.media.MediaMetadata
import android.media.browse.MediaBrowser
import android.media.session.MediaController
import android.os.Bundle
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.musicapp.playback.MusicService
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Duyệt thư viện như Android Auto: `android.media.browse.MediaBrowser` của hệ thống (API cũ mà Auto dùng).
 * Cần thiết bị đã có thư viện nhạc (đã cấp quyền và quét ít nhất một lần).
 *
 * .\gradlew :app:connectedDebugAndroidTest
 */
@RunWith(AndroidJUnit4::class)
class AutoBrowseTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private lateinit var browser: MediaBrowser

    @Before
    fun connect() {
        val connected = CountDownLatch(1)
        instrumentation.runOnMainSync {
            browser = MediaBrowser(
                context,
                ComponentName(context, MusicService::class.java),
                object : MediaBrowser.ConnectionCallback() {
                    override fun onConnected() = connected.countDown()
                },
                null,
            )
            browser.connect()
        }
        assertTrue("Không kết nối được MediaBrowser", connected.await(10, TimeUnit.SECONDS))
    }

    @After
    fun disconnect() {
        instrumentation.runOnMainSync {
            MediaController(context, browser.sessionToken).transportControls.pause()
            browser.disconnect()
        }
    }

    @Test
    fun browseTreeAndPlayAlbumFromSecondTrack() {
        val root = children(browser.root)
        assertEquals(listOf("playlists", "albums", "artists", "tracks"), root.map { it.mediaId })
        assertTrue(root.all { it.isBrowsable })

        val playlists = children("playlists")
        assertTrue(playlists.map { it.mediaId }.containsAll(listOf("smart:favorites", "smart:recent", "smart:most")))

        val albums = children("albums")
        assertTrue("Thư viện trống?", albums.isNotEmpty())
        // Ảnh bìa đọc được qua ArtworkProvider (tiến trình Auto đọc theo cách này).
        albums.firstNotNullOfOrNull { it.description.iconUri }?.let { uri ->
            context.contentResolver.openInputStream(uri).use { assertTrue(it!!.read() >= 0) }
        }

        val album = albums.first { children(it.mediaId!!).size >= 2 }
        val tracks = children(album.mediaId!!)
        assertTrue(tracks.all { it.isPlayable })
        val second = tracks[1].mediaId!!
        val expectedTrackId = second.substringAfterLast('|')

        // Chọn bài thứ hai → phát cả album, bắt đầu từ bài đó; hàng đợi dùng id bài trong thư viện.
        val controller = controller()
        awaitMetadata(controller, expectedTrackId) {
            controller.transportControls.playFromMediaId(second, Bundle.EMPTY)
        }
        assertEquals(tracks.size, media3QueueSize())
    }

    @Test
    fun songsTabStartsWithShuffleAndPagesLargeLists() {
        val songs = children("tracks")
        assertEquals("shuffle_all", songs.first().mediaId)
        assertTrue(songs.size > 1)
    }

    @Test
    fun searchAndVoicePlay() {
        val anyTitle = children(children("albums").first().mediaId!!).first().description.title.toString()
        val results = search(anyTitle)
        assertTrue(results.all { it.mediaMetadata.isPlayable == true })
        assertTrue("Tìm \"$anyTitle\" không ra", results.isNotEmpty())

        // "Phát nhạc trên Phòng nhạc" (query rỗng) → phát ngẫu nhiên cả thư viện.
        val controller = controller()
        awaitMetadata(controller, null) { controller.transportControls.playFromSearch("", Bundle.EMPTY) }
        assertTrue(media3QueueSize() > 1)
    }

    // ---------- Tiện ích ----------

    private fun children(parentId: String): List<MediaBrowser.MediaItem> {
        val latch = CountDownLatch(1)
        var result: List<MediaBrowser.MediaItem>? = null
        instrumentation.runOnMainSync {
            browser.subscribe(parentId, object : MediaBrowser.SubscriptionCallback() {
                override fun onChildrenLoaded(parentId: String, children: MutableList<MediaBrowser.MediaItem>) {
                    result = children
                    browser.unsubscribe(parentId)
                    latch.countDown()
                }

                override fun onError(parentId: String) = latch.countDown()
            })
        }
        assertTrue("Hết giờ chờ $parentId", latch.await(15, TimeUnit.SECONDS))
        return assertNotNull("Lỗi duyệt $parentId", result).let { result!! }
    }

    /** Tìm qua Media3 MediaBrowser (API cũ của hệ thống không có search; Auto dùng bản compat). */
    private fun search(query: String): List<androidx.media3.common.MediaItem> {
        val token = SessionToken(context, ComponentName(context, MusicService::class.java))
        val b = androidx.media3.session.MediaBrowser.Builder(context, token).buildAsync().get(10, TimeUnit.SECONDS)
        try {
            val latch = CountDownLatch(1)
            instrumentation.runOnMainSync { b.search(query, null).addListener({ latch.countDown() }, Runnable::run) }
            assertTrue(latch.await(15, TimeUnit.SECONDS))
            var items: List<androidx.media3.common.MediaItem> = emptyList()
            instrumentation.runOnMainSync { items = b.getSearchResult(query, 0, 50, null).get().value.orEmpty() }
            return items
        } finally {
            instrumentation.runOnMainSync { b.release() }
        }
    }

    private fun controller(): MediaController {
        var c: MediaController? = null
        instrumentation.runOnMainSync { c = MediaController(context, browser.sessionToken) }
        return c!!
    }

    /** Chạy [action] rồi chờ tới khi bài đang phát có id [mediaId] (null = bài bất kỳ, đổi so với trước). */
    private fun awaitMetadata(controller: MediaController, mediaId: String?, action: () -> Unit) {
        val before = controller.metadata?.getString(MediaMetadata.METADATA_KEY_MEDIA_ID)
        val latch = CountDownLatch(1)
        val callback = object : MediaController.Callback() {
            override fun onMetadataChanged(metadata: MediaMetadata?) {
                val id = metadata?.getString(MediaMetadata.METADATA_KEY_MEDIA_ID)
                if (if (mediaId != null) id == mediaId else id != null && id != before) latch.countDown()
            }
        }
        instrumentation.runOnMainSync {
            controller.registerCallback(callback)
            action()
        }
        try {
            assertTrue("Không phát được bài ${mediaId ?: "(mới)"}", latch.await(15, TimeUnit.SECONDS))
        } finally {
            instrumentation.runOnMainSync { controller.unregisterCallback(callback) }
        }
    }

    /** Số bài trong hàng đợi, đọc qua Media3 (hàng đợi không được đẩy lên session hệ thống — xem MusicService). */
    private fun media3QueueSize(): Int {
        val token = SessionToken(context, ComponentName(context, MusicService::class.java))
        val future = androidx.media3.session.MediaController.Builder(context, token).buildAsync()
        val c = future.get(10, TimeUnit.SECONDS)
        var count = 0
        instrumentation.runOnMainSync {
            count = c.mediaItemCount
            c.release()
        }
        return count
    }
}
