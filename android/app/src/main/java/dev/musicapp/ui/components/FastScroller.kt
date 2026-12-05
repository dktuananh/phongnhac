package dev.musicapp.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.Normalizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Mục lục A–Z: mỗi chữ cái và vị trí phần tử đầu tiên mang chữ đó. */
class SectionIndex(val letters: List<Char>, private val firstIndex: List<Int>) {
    fun indexOf(letterPos: Int): Int = firstIndex[letterPos.coerceIn(letters.indices)]
    val isUseful: Boolean get() = letters.size >= 2
}

/** Chữ cái mục lục: bỏ dấu, `Đ` → `D`; không phải chữ cái Latin → `#`. */
fun sectionLetter(text: String?): Char {
    val first = text?.trimStart()?.firstOrNull() ?: return '#'
    if (first == 'đ' || first == 'Đ') return 'D'
    val base = Normalizer.normalize(first.toString(), Normalizer.Form.NFD).first().uppercaseChar()
    return if (base in 'A'..'Z') base else '#'
}

/**
 * Tính mục lục ở luồng nền (danh sách hàng chục nghìn bài). `offset`: số phần tử đứng trước
 * danh sách trong LazyColumn (vd nút "Phát ngẫu nhiên"). Danh sách phải đã sắp theo [label].
 */
@Composable
fun <T> rememberSectionIndex(items: List<T>, offset: Int = 0, label: (T) -> String?): State<SectionIndex?> =
    produceState<SectionIndex?>(null, items, offset) {
        value = withContext(Dispatchers.Default) {
            val letters = ArrayList<Char>()
            val first = ArrayList<Int>()
            items.forEachIndexed { i, item ->
                val c = sectionLetter(label(item))
                if (c !in letters) {
                    letters += c
                    first += i + offset
                }
            }
            SectionIndex(letters, first)
        }
    }

/** Cột chữ cái bên phải danh sách: chạm/kéo để nhảy tới mục. */
@Composable
fun FastScroller(
    index: SectionIndex,
    onJump: suspend (itemIndex: Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    var active by remember { mutableStateOf<Char?>(null) }
    var height by remember { mutableIntStateOf(1) }
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()

    fun select(y: Float) {
        val pos = (y / height * index.letters.size).toInt().coerceIn(index.letters.indices)
        val letter = index.letters[pos]
        if (letter != active) {
            active = letter
            haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
            val target = index.indexOf(pos)
            scope.launch { onJump(target) }
        }
    }

    Box(modifier.fillMaxHeight(), contentAlignment = Alignment.CenterEnd) {
        active?.let { letter ->
            Box(
                Modifier
                    .offset(x = (-56).dp)
                    .size(64.dp)
                    .background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    letter.toString(),
                    fontSize = 32.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
        }
        Column(
            Modifier
                .width(24.dp)
                .padding(vertical = 8.dp)
                .onSizeChanged { height = it.height.coerceAtLeast(1) }
                .pointerInput(index) {
                    detectTapGestures(
                        onPress = { offset ->
                            select(offset.y)
                            tryAwaitRelease()
                            active = null
                        },
                    )
                }
                .pointerInput(index) {
                    detectVerticalDragGestures(
                        onDragStart = { select(it.y) },
                        onDragEnd = { active = null },
                        onDragCancel = { active = null },
                    ) { change, _ -> select(change.position.y) }
                },
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            index.letters.forEach { c ->
                Text(
                    c.toString(),
                    modifier = Modifier.weight(1f, fill = false),
                    fontSize = 11.sp,
                    fontWeight = if (c == active) FontWeight.Bold else FontWeight.Medium,
                    color = if (c == active) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
