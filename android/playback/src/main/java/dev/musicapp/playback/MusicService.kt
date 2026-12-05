package dev.musicapp.playback

import android.app.PendingIntent
import android.media.audiofx.Equalizer
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.common.MediaItem
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.guava.future
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Service phát nhạc chạy nền. Media3 tự lo: foreground notification, màn hình khoá,
 * nút tai nghe/Bluetooth, audio focus. Service còn:
 * - lưu hàng đợi + vị trí (qua [QueueStore]) và khôi phục khi tạo lại / khi hệ thống yêu cầu tiếp tục phát,
 * - hẹn giờ tắt (lệnh [PlaybackCommands.SET_SLEEP_TIMER]),
 * - ghi lượt nghe (qua [PlayHistory]) khi một bài đã phát đủ lâu,
 * - âm thanh theo [PlaybackSettings]: ReplayGain (qua âm lượng player), equalizer, tốc độ phát,
 * - tự bỏ qua bài lỗi (file bị xoá/hỏng),
 * - cây duyệt thư viện cho Android Auto (qua [MediaCatalog]), widget màn hình chính ([NowPlayingWidget]).
 */
@OptIn(UnstableApi::class) // pauseAtEndOfMediaItems
class MusicService : MediaLibraryService() {

    private var session: MediaLibrarySession? = null
    private lateinit var player: ExoPlayer
    private lateinit var store: QueueStore
    private lateinit var history: PlayHistory
    private lateinit var catalog: MediaCatalog
    private lateinit var sound: PlaybackSettings
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var saveJob: Job? = null
    private var positionTicker: Job? = null
    private var sleepJob: Job? = null
    private var restored = false
    private var consecutiveErrors = 0

    override fun onCreate() {
        super.onCreate()
        val host = application as PlaybackHost
        store = host.queueStore
        history = host.playHistory
        catalog = host.catalog
        sound = PlaybackSettings.get(this)
        player = ExoPlayer.Builder(this)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                /* handleAudioFocus = */ true,
            )
            .setHandleAudioBecomingNoisy(true) // dừng khi rút tai nghe
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
        player.addListener(playerListener)

        val builder = MediaLibrarySession.Builder(this, player, SessionCallback())
        packageManager.getLaunchIntentForPackage(packageName)?.let { launch ->
            builder.setSessionActivity(
                PendingIntent.getActivity(
                    this, 0, launch,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
            )
        }
        session = builder.build()

        // Áp dụng cài đặt âm thanh ngay và mỗi khi người dùng đổi.
        scope.launch { sound.state.collect { applySound(it) } }

        // Khôi phục hàng đợi lần trước (tạm dừng, chưa phát) để UI hiện lại bài đang nghe.
        scope.launch {
            val queue = runCatching { store.restore() }.getOrNull()
            if (queue != null && player.mediaItemCount == 0) {
                player.setMediaItems(queue.items, queue.index, queue.positionMs)
                player.shuffleModeEnabled = queue.shuffle
                player.repeatMode = queue.repeatMode
                player.prepare()
            }
            restored = true
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        saveNow(full = false)
        // Vuốt app khỏi recent khi không phát nhạc → dừng service.
        if (!player.playWhenReady || player.mediaItemCount == 0 || player.playbackState == Player.STATE_ENDED) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        saveNow(full = false)
        updateWidget(stopped = true)
        releaseEqualizer()
        session?.run {
            player.release()
            release()
        }
        session = null
        scope.cancel()
        super.onDestroy()
    }

    // ---------- Lưu hàng đợi ----------

    private val playerListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if (events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION)) {
                playCounter.newItem()
                applyVolume()
            }
            if (events.containsAny(Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_IS_PLAYING_CHANGED)) {
                playCounter.update()
            }
            if (!restored) return
            when {
                events.containsAny(
                    Player.EVENT_TIMELINE_CHANGED,
                    Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED,
                    Player.EVENT_REPEAT_MODE_CHANGED,
                ) -> scheduleSave(full = true)
                events.containsAny(
                    Player.EVENT_MEDIA_ITEM_TRANSITION,
                    Player.EVENT_IS_PLAYING_CHANGED,
                    Player.EVENT_POSITION_DISCONTINUITY,
                ) -> scheduleSave(full = false)
            }
            if (events.contains(Player.EVENT_IS_PLAYING_CHANGED)) updatePositionTicker()
            if (player.isPlaying) consecutiveErrors = 0
            if (events.containsAny(
                    Player.EVENT_MEDIA_ITEM_TRANSITION,
                    Player.EVENT_MEDIA_METADATA_CHANGED,
                    Player.EVENT_IS_PLAYING_CHANGED,
                )
            ) {
                updateWidget()
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            Log.w(TAG, "Lỗi phát bài ${player.currentMediaItem?.mediaId}: ${error.errorCodeName}")
            // Nhiều bài lỗi liên tiếp (rút thẻ nhớ, định dạng máy không phát được…): dừng thay vì nhảy qua cả hàng đợi.
            consecutiveErrors++
            if (consecutiveErrors >= MAX_CONSECUTIVE_ERRORS) {
                Log.w(TAG, "$consecutiveErrors bài lỗi liên tiếp, dừng phát")
                consecutiveErrors = 0
                return
            }
            // File bị xoá/hỏng: chuyển sang bài kế tiếp thay vì dừng hẳn.
            if (player.hasNextMediaItem()) {
                player.seekToNextMediaItem()
                player.prepare()
                player.play()
            }
        }

        override fun onAudioSessionIdChanged(audioSessionId: Int) {
            releaseEqualizer()
            applyEqualizer(sound.state.value)
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) {
                // Hẹn giờ "hết bài này" đã dừng xong.
                clearSleepTimer()
            }
        }
    }

    /** Gộp nhiều sự kiện liên tiếp thành một lần lưu; lưu đầy đủ nếu có bất kỳ sự kiện nào cần. */
    private fun scheduleSave(full: Boolean) {
        pendingFull = pendingFull || full
        saveJob?.cancel()
        saveJob = scope.launch {
            delay(400)
            val needFull = pendingFull
            pendingFull = false
            saveNow(needFull)
        }
    }
    private var pendingFull = false

    private fun saveNow(full: Boolean) {
        if (!restored) return
        val index = player.currentMediaItemIndex
        val position = player.currentPosition
        if (full) {
            val snapshot = QueueSnapshot(
                mediaIds = List(player.mediaItemCount) { player.getMediaItemAt(it).mediaId },
                index = index,
                positionMs = position,
                shuffle = player.shuffleModeEnabled,
                repeatMode = player.repeatMode,
            )
            scope.launch { persist { store.save(snapshot) } }
        } else {
            scope.launch { persist { store.savePosition(index, position) } }
        }
    }

    private suspend fun persist(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Log.w(TAG, "Không lưu được hàng đợi/lượt nghe", e)
        }
    }

    private fun updatePositionTicker() {
        positionTicker?.cancel()
        if (!player.isPlaying) return
        positionTicker = scope.launch {
            while (isActive) {
                delay(15_000)
                saveNow(full = false)
            }
        }
    }

    // ---------- Widget ----------

    private var widgetJob: Job? = null

    /** Vẽ lại widget (giải mã ảnh bìa ngoài main thread). [stopped]: service sắp dừng. */
    private fun updateWidget(stopped: Boolean = false) {
        val md = player.mediaMetadata
        val state = WidgetState(
            title = md.title?.toString(),
            artist = md.artist?.toString(),
            isPlaying = !stopped && player.isPlaying,
            artworkPath = NowPlayingWidget.artworkPath(md.artworkUri),
        )
        val app = applicationContext
        if (stopped) {
            // scope sắp bị huỷ: chạy trên luồng riêng.
            Thread { NowPlayingWidget.update(app, state) }.start()
            return
        }
        widgetJob?.cancel()
        widgetJob = scope.launch(Dispatchers.IO) {
            delay(100) // gộp chuyển bài + đổi trạng thái phát liền nhau
            NowPlayingWidget.update(app, state)
        }
    }

    // ---------- Đếm lượt nghe ----------

    /** Cộng dồn thời gian thực sự phát của bài hiện tại; đủ ngưỡng thì ghi một lượt (mỗi lần phát một lượt). */
    private val playCounter = object {
        private var listenedMs = 0L
        private var playingSince = 0L
        private var counted = false
        private var job: Job? = null

        fun newItem() {
            listenedMs = 0
            playingSince = 0
            counted = false
        }

        fun update() {
            val now = SystemClock.elapsedRealtime()
            if (player.isPlaying && playingSince == 0L) {
                playingSince = now
            } else if (!player.isPlaying && playingSince != 0L) {
                listenedMs += now - playingSince
                playingSince = 0
            }
            job?.cancel()
            if (!player.isPlaying || counted) return
            job = scope.launch {
                while (!counted) {
                    val elapsed = listenedMs + (SystemClock.elapsedRealtime() - playingSince)
                    val need = threshold() - elapsed
                    if (need > 0) {
                        delay(need)
                        continue
                    }
                    counted = true
                    val id = player.currentMediaItem?.mediaId ?: break
                    persist { history.recordPlay(id) }
                }
            }
        }

        private fun threshold(): Long {
            val d = player.duration
            return if (d == C.TIME_UNSET || d <= 0) PLAY_THRESHOLD_MS else minOf(PLAY_THRESHOLD_MS, d / 2)
        }
    }

    // ---------- Âm thanh ----------

    /** Hệ số làm nhỏ dần khi hẹn giờ tắt (1 = bình thường); nhân với ReplayGain. */
    private var fadeFactor = 1f
    private var equalizer: Equalizer? = null

    private fun applySound(s: SoundSettings) {
        applyVolume()
        if (player.playbackParameters.speed != s.speed) player.playbackParameters = PlaybackParameters(s.speed)
        applyEqualizer(s)
    }

    private fun applyVolume() {
        val tags = ReplayGainTags.from(player.currentMediaItem?.mediaMetadata?.extras)
        player.volume = tags.volume(sound.state.value) * fadeFactor
    }

    private fun applyEqualizer(s: SoundSettings) {
        if (!s.eqEnabled) {
            equalizer?.enabled = false
            return
        }
        val eq = equalizer ?: createEqualizer() ?: return
        try {
            val (min, max) = eq.bandLevelRange.let { it[0].toInt() to it[1].toInt() }
            for (band in 0 until eq.numberOfBands) {
                val hz = eq.getCenterFreq(band.toShort()) / 1000.0 // milliHz → Hz
                val mb = (EqPreset.levelAt(s.eqLevels, hz) * 100).toInt().coerceIn(min, max)
                eq.setBandLevel(band.toShort(), mb.toShort())
            }
            eq.enabled = true
        } catch (e: RuntimeException) {
            Log.w(TAG, "Không chỉnh được equalizer", e)
        }
    }

    private fun createEqualizer(): Equalizer? {
        val sessionId = player.audioSessionId
        if (sessionId == C.AUDIO_SESSION_ID_UNSET) return null
        return try {
            Equalizer(0, sessionId).also { equalizer = it }
        } catch (e: RuntimeException) {
            // Vài máy/emulator không có hiệu ứng equalizer.
            Log.w(TAG, "Thiết bị không hỗ trợ equalizer", e)
            null
        }
    }

    private fun releaseEqualizer() {
        equalizer?.release()
        equalizer = null
    }

    // ---------- Hẹn giờ tắt ----------

    private fun setSleepTimer(minutes: Int, endOfTrack: Boolean) {
        sleepJob?.cancel()
        player.pauseAtEndOfMediaItems = false
        when {
            endOfTrack -> {
                player.pauseAtEndOfMediaItems = true
                publishSleepState(endMs = 0, endOfTrack = true)
            }
            minutes > 0 -> {
                val endMs = System.currentTimeMillis() + minutes * 60_000L
                publishSleepState(endMs, endOfTrack = false)
                sleepJob = scope.launch {
                    delay(minutes * 60_000L - FADE_MS)
                    fadeOutAndPause()
                    clearSleepTimer()
                }
            }
            else -> publishSleepState(endMs = 0, endOfTrack = false)
        }
    }

    private fun clearSleepTimer() {
        sleepJob?.cancel()
        sleepJob = null
        player.pauseAtEndOfMediaItems = false
        publishSleepState(endMs = 0, endOfTrack = false)
    }

    private suspend fun fadeOutAndPause() {
        val steps = 20
        for (i in steps downTo 1) {
            fadeFactor = i / steps.toFloat()
            applyVolume()
            delay(FADE_MS / steps)
        }
        player.pause()
        fadeFactor = 1f
        applyVolume()
    }

    private fun publishSleepState(endMs: Long, endOfTrack: Boolean) {
        session?.setSessionExtras(
            Bundle().apply {
                putLong(PlaybackCommands.EXTRA_SLEEP_END_MS, endMs)
                putBoolean(PlaybackCommands.EXTRA_SLEEP_END_OF_TRACK, endOfTrack)
            }
        )
    }

    // ---------- Session callback ----------

    private inner class SessionCallback : MediaLibrarySession.Callback {
        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): MediaSession.ConnectionResult {
            val commands = MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS.buildUpon()
                .add(SessionCommand(PlaybackCommands.SET_SLEEP_TIMER, Bundle.EMPTY))
                .build()
            // Controller của notification quyết định những gì phát lên MediaSession của hệ thống.
            // Không cho nó đọc timeline → hàng đợi (có thể 10.000+ bài) không bị gửi qua binder:
            // tiến trình Bluetooth (AVRCP) đọc cả hàng đợi đó và hết bộ nhớ (đã gặp trên emulator).
            val playerCommands = if (session.isMediaNotificationController(controller)) {
                MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS.buildUpon()
                    .remove(Player.COMMAND_GET_TIMELINE)
                    .build()
            } else {
                MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS
            }
            return MediaSession.ConnectionResult.accept(commands, playerCommands)
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            if (customCommand.customAction == PlaybackCommands.SET_SLEEP_TIMER) {
                setSleepTimer(
                    minutes = args.getInt(PlaybackCommands.ARG_MINUTES, 0),
                    endOfTrack = args.getBoolean(PlaybackCommands.ARG_END_OF_TRACK, false),
                )
                return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            }
            return super.onCustomCommand(session, controller, customCommand, args)
        }

        // ----- Duyệt thư viện (Android Auto) -----

        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<MediaItem>> =
            Futures.immediateFuture(LibraryResult.ofItem(catalog.root(), params))

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = scope.future {
            val children = catalog.children(parentId)
                ?: return@future LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
            LibraryResult.ofItemList(children.page(page, pageSize), params)
        }

        override fun onGetItem(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            mediaId: String,
        ): ListenableFuture<LibraryResult<MediaItem>> = scope.future {
            catalog.item(mediaId)?.let { LibraryResult.ofItem(it, null) }
                ?: LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
        }

        override fun onSearch(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<Void>> = scope.future {
            val results = catalog.search(query)
            lastSearch = query to results
            session.notifySearchResultChanged(browser, query, results.size, params)
            LibraryResult.ofVoid()
        }

        override fun onGetSearchResult(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = scope.future {
            val results = lastSearch?.takeIf { it.first == query }?.second ?: catalog.search(query)
            LibraryResult.ofItemList(results.page(page, pageSize), params)
        }

        /** Trình duyệt (Auto, lệnh giọng nói) chỉ gửi mediaId/searchQuery: đổi thành hàng đợi có URI. */
        override fun onSetMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
            startIndex: Int,
            startPositionMs: Long,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            if (mediaItems.all { it.localConfiguration != null }) {
                return super.onSetMediaItems(mediaSession, controller, mediaItems, startIndex, startPositionMs)
            }
            return scope.future {
                if (mediaItems.size == 1) {
                    catalog.resolve(mediaItems[0]) ?: throw UnsupportedOperationException("Không tìm thấy ${mediaItems[0].mediaId}")
                } else {
                    MediaSession.MediaItemsWithStartPosition(resolveAll(mediaItems), startIndex, startPositionMs)
                }
            }
        }

        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> {
            if (mediaItems.all { it.localConfiguration != null }) return Futures.immediateFuture(mediaItems)
            return scope.future { resolveAll(mediaItems).toMutableList() }
        }

        /** Hệ thống (nút Bluetooth, bảng điều khiển media) yêu cầu tiếp tục phát khi hàng đợi trống. */
        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            isForPlayback: Boolean,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = scope.future {
            val queue = store.restore() ?: throw UnsupportedOperationException("Không có hàng đợi đã lưu")
            player.shuffleModeEnabled = queue.shuffle
            player.repeatMode = queue.repeatMode
            MediaSession.MediaItemsWithStartPosition(queue.items, queue.index, queue.positionMs)
        }
    }

    private var lastSearch: Pair<String, List<MediaItem>>? = null

    private suspend fun resolveAll(items: List<MediaItem>): List<MediaItem> = items.flatMap { item ->
        if (item.localConfiguration != null) listOf(item) else catalog.resolve(item)?.mediaItems.orEmpty()
    }

    private fun <T> List<T>.page(page: Int, pageSize: Int): ImmutableList<T> {
        if (page < 0 || pageSize <= 0 || pageSize == Int.MAX_VALUE) return ImmutableList.copyOf(this)
        val from = page.toLong() * pageSize
        if (from >= size) return ImmutableList.of()
        return ImmutableList.copyOf(subList(from.toInt(), minOf(size.toLong(), from + pageSize).toInt()))
    }

    private companion object {
        const val TAG = "MusicService"
        const val FADE_MS = 5_000L
        const val PLAY_THRESHOLD_MS = 30_000L
        const val MAX_CONSECUTIVE_ERRORS = 5
    }
}
