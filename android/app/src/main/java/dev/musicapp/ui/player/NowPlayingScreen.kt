package dev.musicapp.ui.player

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Lyrics
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.layout.Box
import dev.musicapp.playback.PlaybackSettings
import dev.musicapp.ui.settings.speedLabel
import androidx.compose.material.icons.filled.BedtimeOff
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.Player
import dev.musicapp.player.PlayerController
import kotlinx.coroutines.flow.StateFlow
import dev.musicapp.player.SleepTimer
import dev.musicapp.ui.components.Artwork
import dev.musicapp.ui.components.EmptyState
import dev.musicapp.ui.components.UNKNOWN_ARTIST
import dev.musicapp.ui.components.formatDuration
import kotlin.math.abs
import kotlinx.coroutines.delay

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NowPlayingScreen(
    controller: PlayerController,
    favoriteIds: StateFlow<Set<Long>>,
    onSetFavorite: (Long, Boolean) -> Unit,
    onClose: () -> Unit,
    onOpenQueue: () -> Unit,
    onOpenAlbum: (String) -> Unit,
    onOpenArtist: (String) -> Unit,
    sound: PlaybackSettings,
    onOpenLyrics: () -> Unit,
    onOpenSound: () -> Unit,
) {
    val state by controller.state.collectAsStateWithLifecycle()
    val favorites by favoriteIds.collectAsStateWithLifecycle()
    val soundSettings by sound.state.collectAsStateWithLifecycle()
    var showSpeedMenu by remember { mutableStateOf(false) }
    var showSleepDialog by remember { mutableStateOf(false) }

    Scaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = {
            TopAppBar(
                title = { Text("Đang phát", style = MaterialTheme.typography.titleMedium) },
                navigationIcon = {
                    IconButton(onClick = onClose) { Icon(Icons.Default.KeyboardArrowDown, "Thu nhỏ") }
                },
                actions = {
                    IconButton(onClick = onOpenLyrics) { Icon(Icons.Default.Lyrics, "Lời bài hát") }
                    IconButton(onClick = onOpenSound) { Icon(Icons.Default.GraphicEq, "Âm thanh") }
                    val id = state.nowPlaying?.mediaId?.toLongOrNull()
                    if (id != null) {
                        val favorite = id in favorites
                        IconButton(onClick = { onSetFavorite(id, !favorite) }) {
                            if (favorite) {
                                Icon(Icons.Default.Favorite, "Bỏ yêu thích", tint = MaterialTheme.colorScheme.primary)
                            } else {
                                Icon(Icons.Default.FavoriteBorder, "Yêu thích")
                            }
                        }
                    }
                },
            )
        },
    ) { padding ->
        val now = state.nowPlaying
        if (now == null) {
            Column(Modifier.padding(padding)) {
                EmptyState("Chưa phát bài nào", "Chọn một bài trong thư viện để bắt đầu.")
            }
            return@Scaffold
        }
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.weight(0.2f))
            Artwork(
                now.artworkUri,
                Modifier.fillMaxWidth().widthIn(max = 420.dp).aspectRatio(1f),
                RoundedCornerShape(16.dp),
            )
            Spacer(Modifier.weight(0.3f))

            Text(
                now.title,
                style = MaterialTheme.typography.headlineSmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
            Text(
                now.artist ?: UNKNOWN_ARTIST,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .padding(top = 4.dp)
                    .clickable(enabled = now.artistKey != null) { now.artistKey?.let(onOpenArtist) },
            )
            now.album?.let { album ->
                Text(
                    album,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.clickable(enabled = now.albumKey != null) { now.albumKey?.let(onOpenAlbum) },
                )
            }

            SeekBar(controller, state.durationMs, now.mediaId)

            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ToggleIcon(
                    active = state.shuffle,
                    onClick = controller::toggleShuffle,
                    label = if (state.shuffle) "Tắt xáo trộn" else "Bật xáo trộn",
                ) { Icon(Icons.Default.Shuffle, it) }
                IconButton(onClick = controller::previous, Modifier.size(56.dp)) {
                    Icon(Icons.Default.SkipPrevious, "Bài trước", Modifier.size(36.dp))
                }
                FilledIconButton(onClick = controller::togglePlay, Modifier.size(72.dp)) {
                    if (state.isPlaying) Icon(Icons.Default.Pause, "Tạm dừng", Modifier.size(40.dp))
                    else Icon(Icons.Default.PlayArrow, "Phát", Modifier.size(40.dp))
                }
                IconButton(onClick = controller::next, Modifier.size(56.dp)) {
                    Icon(Icons.Default.SkipNext, "Bài tiếp", Modifier.size(36.dp))
                }
                ToggleIcon(
                    active = state.repeatMode != Player.REPEAT_MODE_OFF,
                    onClick = controller::cycleRepeat,
                    label = when (state.repeatMode) {
                        Player.REPEAT_MODE_ALL -> "Đang lặp tất cả"
                        Player.REPEAT_MODE_ONE -> "Đang lặp một bài"
                        else -> "Không lặp"
                    },
                ) {
                    Icon(if (state.repeatMode == Player.REPEAT_MODE_ONE) Icons.Default.RepeatOne else Icons.Default.Repeat, it)
                }
            }

            Spacer(Modifier.weight(0.3f))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = { showSleepDialog = true }) {
                    Icon(
                        if (state.sleepTimer != null) Icons.Default.Bedtime else Icons.Default.BedtimeOff,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                    )
                    Text("  " + sleepLabel(state.sleepTimer))
                }
                Box {
                    TextButton(onClick = { showSpeedMenu = true }) {
                        Icon(Icons.Default.Speed, contentDescription = "Tốc độ phát", modifier = Modifier.size(20.dp))
                        Text("  " + speedLabel(soundSettings.speed))
                    }
                    DropdownMenu(expanded = showSpeedMenu, onDismissRequest = { showSpeedMenu = false }) {
                        PlaybackSettings.SPEEDS.forEach { speed ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        speedLabel(speed),
                                        fontWeight = if (speed == soundSettings.speed) FontWeight.Bold else FontWeight.Normal,
                                    )
                                },
                                onClick = {
                                    sound.update { it.copy(speed = speed) }
                                    showSpeedMenu = false
                                },
                            )
                        }
                    }
                }
                TextButton(onClick = onOpenQueue) {
                    Icon(Icons.AutoMirrored.Filled.QueueMusic, contentDescription = null, modifier = Modifier.size(20.dp))
                    Text("  Hàng đợi (${state.queue.size})")
                }
            }
        }
    }

    if (showSleepDialog) {
        SleepTimerDialog(
            current = state.sleepTimer,
            onPick = { minutes, endOfTrack ->
                controller.setSleepTimer(minutes, endOfTrack)
                showSleepDialog = false
            },
            onDismiss = { showSleepDialog = false },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SeekBar(controller: PlayerController, durationMs: Long, mediaId: String) {
    val position by remember(controller) { controller.positionUpdates() }.collectAsStateWithLifecycle(0L)
    val slider = remember { SliderState() }
    // Khi đang kéo: hiển thị vị trí kéo, chỉ seek khi thả tay.
    var dragging by remember { mutableStateOf(false) }
    // Sau khi seek, giữ vị trí vừa chọn tới khi player báo vị trí mới (tránh thanh trượt giật lùi).
    var pendingSeek by remember(mediaId) { mutableLongStateOf(-1L) }
    if (pendingSeek >= 0 && abs(position - pendingSeek) < 1_500) pendingSeek = -1

    val duration = durationMs.coerceAtLeast(1)
    val shown = when {
        dragging -> (slider.value * duration).toLong()
        pendingSeek >= 0 -> pendingSeek
        else -> position.coerceIn(0, duration)
    }
    LaunchedEffect(shown, dragging) {
        if (!dragging) slider.value = shown / duration.toFloat()
    }

    Column(Modifier.fillMaxWidth().padding(top = 16.dp)) {
        Slider(
            state = slider,
            enabled = durationMs > 0,
            onValueChange = {
                dragging = true
                slider.value = it
            },
            onValueChangeFinished = {
                val target = (slider.value * duration).toLong()
                pendingSeek = target
                dragging = false
                controller.seekTo(target)
            },
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(formatDuration(shown), style = MaterialTheme.typography.labelMedium)
            Text(
                if (durationMs > 0) formatDuration(durationMs) else "–:––",
                style = MaterialTheme.typography.labelMedium,
            )
        }
    }
}

@Composable
private fun ToggleIcon(
    active: Boolean,
    onClick: () -> Unit,
    label: String,
    icon: @Composable (String) -> Unit,
) {
    IconButton(
        onClick = onClick,
        colors = IconButtonDefaults.iconButtonColors(
            contentColor = if (active) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
            containerColor = Color.Transparent,
        ),
    ) { icon(label) }
}

/** Nhãn nút hẹn giờ, đếm ngược mỗi giây. */
@Composable
private fun sleepLabel(timer: SleepTimer?): String {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(timer) {
        while (timer != null && timer.endMs > 0) {
            now = System.currentTimeMillis()
            delay(1_000)
        }
    }
    return when {
        timer == null -> "Hẹn giờ tắt"
        timer.endOfTrack -> "Tắt khi hết bài"
        else -> {
            val left = (timer.endMs - now).coerceAtLeast(0)
            "Tắt sau ${formatDuration(left)}"
        }
    }
}

@Composable
private fun SleepTimerDialog(
    current: SleepTimer?,
    onPick: (minutes: Int, endOfTrack: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Hẹn giờ tắt nhạc") },
        text = {
            Column {
                listOf(15, 30, 45, 60, 90).forEach { minutes ->
                    DialogOption("$minutes phút") { onPick(minutes, false) }
                }
                DialogOption("Khi hết bài đang phát") { onPick(0, true) }
            }
        },
        confirmButton = {
            if (current != null) {
                TextButton(onClick = { onPick(0, false) }) { Text("Huỷ hẹn giờ") }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Đóng") } },
    )
}

@Composable
private fun DialogOption(text: String, onClick: () -> Unit) {
    Text(
        text,
        style = MaterialTheme.typography.bodyLarge,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 12.dp),
    )
}
