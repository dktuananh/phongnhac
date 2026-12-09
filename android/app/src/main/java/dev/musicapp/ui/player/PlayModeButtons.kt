package dev.musicapp.ui.player

import android.widget.Toast
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.FilledTonalIconToggleButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.media3.common.Player
import dev.musicapp.player.nextRepeatMode

/**
 * Nút lặp: mỗi lần chạm chuyển Tắt → Lặp danh sách → Lặp một bài → Tắt. Đang bật thì có nền màu
 * (không chỉ đổi màu biểu tượng), biểu tượng 🔂 cho lặp một bài, và báo chế độ mới bằng một dòng thông báo.
 */
@Composable
fun RepeatButton(repeatMode: Int, onCycle: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    PlayModeToggle(
        checked = repeatMode != Player.REPEAT_MODE_OFF,
        onClick = {
            onCycle()
            // Trạng thái player cập nhật bất đồng bộ — báo theo chế độ kế tiếp tính sẵn.
            Toast.makeText(context, repeatMessage(nextRepeatMode(repeatMode)), Toast.LENGTH_SHORT).show()
        },
        modifier = modifier,
    ) {
        Icon(
            if (repeatMode == Player.REPEAT_MODE_ONE) Icons.Default.RepeatOne else Icons.Default.Repeat,
            contentDescription = when (repeatMode) {
                Player.REPEAT_MODE_ALL -> "Lặp lại danh sách (chạm để chuyển sang lặp một bài)"
                Player.REPEAT_MODE_ONE -> "Lặp lại một bài (chạm để tắt lặp)"
                else -> "Không lặp (chạm để lặp lại danh sách)"
            },
        )
    }
}

/** Nút xáo trộn, cùng kiểu với [RepeatButton]. */
@Composable
fun ShuffleButton(shuffle: Boolean, onToggle: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    PlayModeToggle(
        checked = shuffle,
        onClick = {
            onToggle()
            Toast.makeText(context, if (shuffle) "Tắt xáo trộn" else "Xáo trộn", Toast.LENGTH_SHORT).show()
        },
        modifier = modifier,
    ) {
        Icon(Icons.Default.Shuffle, contentDescription = if (shuffle) "Đang xáo trộn (chạm để tắt)" else "Xáo trộn")
    }
}

private fun repeatMessage(mode: Int) = when (mode) {
    Player.REPEAT_MODE_ALL -> "Lặp lại danh sách"
    Player.REPEAT_MODE_ONE -> "Lặp lại một bài"
    else -> "Tắt lặp"
}

@Composable
private fun PlayModeToggle(
    checked: Boolean,
    onClick: () -> Unit,
    modifier: Modifier,
    icon: @Composable () -> Unit,
) {
    FilledTonalIconToggleButton(
        checked = checked,
        onCheckedChange = { onClick() },
        modifier = modifier,
        colors = IconButtonDefaults.filledTonalIconToggleButtonColors(
            // Tắt: không nền, biểu tượng nhạt. Bật: nền màu nhấn đậm.
            containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0f),
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            checkedContainerColor = MaterialTheme.colorScheme.primaryContainer,
            checkedContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        ),
        content = icon,
    )
}
