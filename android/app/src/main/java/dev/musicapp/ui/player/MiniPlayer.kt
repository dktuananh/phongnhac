package dev.musicapp.ui.player

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.musicapp.player.PlayerController
import dev.musicapp.player.PlayerState
import dev.musicapp.ui.components.Artwork
import dev.musicapp.ui.components.formatDuration
import kotlin.math.abs

/**
 * Mini player ở đáy màn hình: thanh tiến trình mảnh ở mép trên, trong một dải chạm cao [SEEK_STRIP]
 * (thanh 3 dp quá nhỏ để chạm trúng): chạm một điểm trên dải → tua tới đó; kéo dọc dải → tua theo ngón tay.
 * Chạm phần còn lại → mở Đang phát. Nhấn giữ rồi kéo ngang → tua tương đối (kéo hết bề ngang = cả bài).
 * Mọi kiểu tua: thả tay mới seek.
 */
@Composable
fun MiniPlayer(state: PlayerState, controller: PlayerController, onOpen: () -> Unit) {
    val now = state.nowPlaying
    if (now == null) {
        Spacer(Modifier.navigationBarsPadding())
        return
    }
    val position by remember(controller) { controller.positionUpdates(250) }.collectAsStateWithLifecycle(0L)
    val duration = state.durationMs
    val haptic = LocalHapticFeedback.current

    // Đang tua: phân số vị trí kéo (null = không tua).
    var scrub by remember { mutableStateOf<Float?>(null) }
    // Sau khi seek, giữ vị trí vừa chọn tới khi player báo vị trí mới (tránh thanh giật lùi).
    var pendingSeek by remember(now.mediaId) { mutableLongStateOf(-1L) }
    if (pendingSeek >= 0 && abs(position - pendingSeek) < 1_500) pendingSeek = -1

    val shownMs = when {
        scrub != null -> (scrub!! * duration).toLong()
        pendingSeek >= 0 -> pendingSeek
        else -> position
    }.coerceIn(0, duration.coerceAtLeast(0))
    val fraction = if (duration > 0) shownMs / duration.toFloat() else 0f

    val currentOnOpen by rememberUpdatedState(onOpen)
    val currentDuration by rememberUpdatedState(duration)
    val currentFraction by rememberUpdatedState(fraction)

    val barHeight by animateDpAsState(if (scrub != null) 6.dp else 3.dp, label = "bar")

    Surface(tonalElevation = 3.dp) {
        Column(
            Modifier
                .pointerInput(Unit) {
                    awaitEachGesture {
                        // Nút ⏮ ⏯ ⏭ tự xử lý chạm của chúng (đã tiêu thụ) → bỏ qua.
                        val down = awaitFirstDown()
                        val longPress = awaitLongPressOrCancellation(down.id)
                        if (longPress == null) {
                            val up = currentEvent.changes.firstOrNull { it.id == down.id }
                            if (up != null && !up.pressed && !up.isConsumed) {
                                up.consume()
                                currentOnOpen()
                            }
                            return@awaitEachGesture
                        }
                        if (currentDuration <= 0) return@awaitEachGesture
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        val startX = longPress.position.x
                        val startFraction = currentFraction
                        scrub = startFraction
                        longPress.consume()
                        val finished = drag(longPress.id) { change ->
                            scrub = (startFraction + (change.position.x - startX) / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                            change.consume()
                        }
                        val target = scrub
                        scrub = null
                        if (finished && target != null) {
                            val ms = (target * currentDuration).toLong()
                            pendingSeek = ms
                            controller.seekTo(ms)
                        }
                    }
                }
                .semantics(mergeDescendants = false) {
                    onClick(label = "Mở màn Đang phát") { currentOnOpen(); true }
                },
        ) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(SEEK_STRIP)
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            val down = awaitFirstDown()
                            if (currentDuration <= 0) return@awaitEachGesture
                            down.consume() // không để chạm này thành "mở Đang phát"
                            val width = size.width.coerceAtLeast(1)
                            scrub = (down.position.x / width).coerceIn(0f, 1f)
                            val finished = drag(down.id) { change ->
                                scrub = (change.position.x / width).coerceIn(0f, 1f)
                                change.consume()
                            }
                            val target = scrub
                            scrub = null
                            if (finished && target != null) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                val ms = (target * currentDuration).toLong()
                                pendingSeek = ms
                                controller.seekTo(ms)
                            }
                        }
                    },
            ) {
                LinearProgressIndicator(
                    progress = { fraction },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(barHeight)
                        .semantics {
                            contentDescription = "Tiến trình bài hát"
                            progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f)
                            // TalkBack: vuốt lên/xuống để tua.
                            setProgress { v ->
                                if (duration <= 0) return@setProgress false
                                controller.seekTo((v.coerceIn(0f, 1f) * duration).toLong())
                                true
                            }
                        },
                    strokeCap = StrokeCap.Butt,
                    gapSize = 0.dp,
                    drawStopIndicator = {},
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(start = 12.dp, end = 12.dp, top = 0.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Artwork(now.artworkUri, Modifier.size(44.dp))
                AnimatedContent(
                    targetState = scrub != null,
                    transitionSpec = { fadeIn() togetherWith fadeOut() },
                    modifier = Modifier.weight(1f).padding(horizontal = 12.dp),
                    label = "mini-info",
                ) { scrubbing ->
                    if (scrubbing) {
                        Column {
                            Text(
                                "${formatDuration(shownMs)} / ${formatDuration(duration)}",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                            )
                            Text(
                                "Thả tay để phát từ đây",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    } else {
                        Column {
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
}

/** Chiều cao dải chạm quanh thanh tiến trình (thanh vẽ ở mép trên của dải). */
private val SEEK_STRIP = 18.dp
