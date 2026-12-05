package dev.musicapp.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.musicapp.playback.EqPreset
import dev.musicapp.playback.PlaybackSettings
import dev.musicapp.playback.ReplayGainMode
import kotlin.math.roundToInt

/** Màn Âm thanh: tốc độ phát, cân bằng âm lượng (ReplayGain), equalizer. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SoundScreen(sound: PlaybackSettings, onBack: () -> Unit) {
    val s by sound.state.collectAsStateWithLifecycle()

    Scaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = {
            TopAppBar(
                title = { Text("Âm thanh") },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Quay lại") }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            Modifier.padding(padding).fillMaxSize(),
            contentPadding = WindowInsets.navigationBars.asPaddingValues(),
        ) {
            item { Title("Tốc độ phát") }
            item {
                FlowRow(
                    Modifier.padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PlaybackSettings.SPEEDS.forEach { speed ->
                        FilterChip(
                            selected = s.speed == speed,
                            onClick = { sound.update { it.copy(speed = speed) } },
                            label = { Text(speedLabel(speed)) },
                        )
                    }
                }
                Hint("Giữ nguyên cao độ giọng. Hợp cho sách nói, podcast.")
            }

            item { Title("Cân bằng âm lượng (ReplayGain)") }
            item {
                Hint("Dùng tag ReplayGain trong file để các bài to nhỏ đều nhau. Bài không có tag được giảm 6 dB.")
            }
            val modes = listOf(
                ReplayGainMode.OFF to "Tắt",
                ReplayGainMode.TRACK to "Theo từng bài",
                ReplayGainMode.ALBUM to "Theo album (giữ chênh lệch giữa các bài trong album)",
            )
            modes.forEach { (mode, label) ->
                item {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .selectable(
                                selected = s.replayGain == mode,
                                role = Role.RadioButton,
                                onClick = { sound.update { it.copy(replayGain = mode) } },
                            )
                            .padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = s.replayGain == mode, onClick = null, modifier = Modifier.padding(8.dp))
                        Text(label)
                    }
                }
            }

            item {
                Row(
                    Modifier.fillMaxWidth().padding(end = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) { Title("Equalizer") }
                    Switch(
                        checked = s.eqEnabled,
                        onCheckedChange = { on -> sound.update { it.copy(eqEnabled = on) } },
                        modifier = Modifier.padding(top = 16.dp),
                    )
                }
            }
            item {
                FlowRow(
                    Modifier.padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    EqPreset.ALL.forEachIndexed { i, preset ->
                        FilterChip(
                            selected = s.eqPreset == i,
                            enabled = s.eqEnabled,
                            onClick = { sound.update { it.copy(eqPreset = i) } },
                            label = { Text(preset.name) },
                        )
                    }
                    FilterChip(
                        selected = s.eqPreset == -1,
                        enabled = s.eqEnabled,
                        onClick = { sound.update { it.copy(eqPreset = -1) } },
                        label = { Text("Tuỳ chỉnh") },
                    )
                }
            }
            EqPreset.BANDS_HZ.forEachIndexed { band, hz ->
                item {
                    val level = s.eqLevels[band]
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(hzLabel(hz), Modifier.width(64.dp), style = MaterialTheme.typography.labelLarge)
                        Slider(
                            value = level,
                            enabled = s.eqEnabled,
                            onValueChange = { v ->
                                // Kéo thanh → chuyển sang "Tuỳ chỉnh", bắt đầu từ đường cong đang dùng.
                                sound.update {
                                    val levels = it.eqLevels.toMutableList().also { l -> l[band] = v.roundToInt().toFloat() }
                                    it.copy(eqPreset = -1, eqCustom = levels)
                                }
                            },
                            valueRange = -EqPreset.MAX_DB..EqPreset.MAX_DB,
                            steps = (EqPreset.MAX_DB * 2).toInt() - 1,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            dbLabel(level),
                            Modifier.width(56.dp),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            item {
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Hint(
                        "Tăng mạnh nhiều dải có thể làm méo tiếng ở âm lượng lớn.",
                        Modifier.weight(1f),
                    )
                    TextButton(
                        enabled = s.eqEnabled,
                        onClick = { sound.update { it.copy(eqPreset = 0, eqCustom = List(EqPreset.BANDS_HZ.size) { 0f }) } },
                    ) { Text("Đặt lại") }
                }
            }
        }
    }
}

@Composable
private fun Title(text: String) = Text(
    text,
    style = MaterialTheme.typography.titleSmall,
    color = MaterialTheme.colorScheme.primary,
    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 4.dp),
)

@Composable
private fun Hint(text: String, modifier: Modifier = Modifier) = Text(
    text,
    style = MaterialTheme.typography.bodySmall,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier = modifier.padding(horizontal = 16.dp, vertical = 4.dp),
)

fun speedLabel(speed: Float): String =
    (if (speed == speed.roundToInt().toFloat()) speed.roundToInt().toString() else speed.toString().replace('.', ',')) + "×"

private fun hzLabel(hz: Int) = if (hz >= 1000) "${(hz / 100) / 10.0}".replace(".0", "").replace('.', ',') + " kHz" else "$hz Hz"

private fun dbLabel(db: Float) = when {
    db > 0 -> "+${db.roundToInt()} dB"
    else -> "${db.roundToInt()} dB"
}
