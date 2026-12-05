package dev.musicapp.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.musicapp.BenchmarkResult
import dev.musicapp.LocalTrack
import dev.musicapp.Phase0State
import dev.musicapp.Phase0ViewModel
import java.util.Locale

@Composable
fun Phase0Screen(vm: Phase0ViewModel) {
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        vm.onPermissionResult(result[audioPermission] == true || hasAudioPermission(context))
    }
    LaunchedEffect(Unit) {
        if (hasAudioPermission(context)) vm.onPermissionResult(true)
        else permissionLauncher.launch(requiredPermissions())
    }

    val visible = remember(state.tracks, state.queryTokens) {
        if (state.queryTokens.isEmpty()) state.tracks
        else state.tracks.filter { t -> state.queryTokens.all { t.searchKey.contains(it) } }
    }

    Scaffold(
        bottomBar = {
            NowPlayingBar(state, onPrevious = vm::previous, onToggle = vm::togglePlay, onNext = vm::next)
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                Column {
                    Text("Giai đoạn 0 — thử nghiệm", style = MaterialTheme.typography.headlineSmall)
                    Text("Rust core: ${state.coreVersion}", style = MaterialTheme.typography.bodyMedium)
                }
            }
            item {
                Actions(
                    state = state,
                    onGrant = { permissionLauncher.launch(requiredPermissions()) },
                    onScan = vm::loadMediaStore,
                    onBenchmark = vm::runBenchmark,
                    onSave = vm::saveToDb,
                )
            }
            state.benchmark?.let { b -> item { BenchmarkCard(b) } }
            state.dbResult?.let { msg -> item { InfoCard(msg) } }
            state.error?.let { msg -> item { InfoCard(msg, isError = true) } }
            item {
                OutlinedTextField(
                    value = state.query,
                    onValueChange = vm::onQueryChange,
                    label = { Text("Tìm bài (gõ không dấu cũng được)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            item {
                Text(
                    "${visible.size} / ${state.tracks.size} bài" +
                        (state.mediaStoreMs?.let { " · MediaStore $it ms" } ?: ""),
                    style = MaterialTheme.typography.labelMedium,
                )
            }
            items(visible, key = { it.id }) { track ->
                TrackRow(track) { vm.play(track, visible) }
            }
        }
    }
}

@Composable
private fun Actions(
    state: Phase0State,
    onGrant: () -> Unit,
    onScan: () -> Unit,
    onBenchmark: () -> Unit,
    onSave: () -> Unit,
) {
    val idle = state.busy == null
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (!state.hasPermission) {
            Button(onClick = onGrant, modifier = Modifier.fillMaxWidth()) { Text("Cấp quyền đọc nhạc") }
        }
        OutlinedButton(onClick = onScan, enabled = idle && state.hasPermission, modifier = Modifier.fillMaxWidth()) {
            Text("1. Quét MediaStore")
        }
        OutlinedButton(onClick = onBenchmark, enabled = idle && state.tracks.isNotEmpty(), modifier = Modifier.fillMaxWidth()) {
            Text("2. Benchmark đọc tag: Rust vs Android")
        }
        OutlinedButton(onClick = onSave, enabled = idle && state.benchmark != null, modifier = Modifier.fillMaxWidth()) {
            Text("3. Ghi vào SQLite (Rust)")
        }
        state.busy?.let { label ->
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            Text(label, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun BenchmarkCard(b: BenchmarkResult) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("Kết quả đọc tag", style = MaterialTheme.typography.titleMedium)
            Text("Rust (lofty, ${b.rustThreads} luồng): ${b.files} file trong ${b.rustMs} ms → ${fmt(b.rustPerFileMs)} ms/file")
            Text("  thành công ${b.rustOk} · lỗi ${b.rustFailed}")
            b.firstFailure?.let { Text("  lỗi đầu tiên: $it", style = MaterialTheme.typography.bodySmall) }
            Text("MediaMetadataRetriever (1 luồng, ${b.retrieverFiles} file mẫu): ${b.retrieverMs} ms → ${fmt(b.retrieverPerFileMs)} ms/file")
            if (b.rustMs > 0 && b.retrieverPerFileMs > 0) {
                val ratio = b.retrieverPerFileMs / b.rustPerFileMs
                Text("Rust nhanh hơn ≈ ${fmt(ratio)}× (tính theo thời gian thực, gồm cả lợi thế đa luồng)")
            }
        }
    }
}

@Composable
private fun InfoCard(message: String, isError: Boolean = false) {
    val colors = if (isError) {
        CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
    } else {
        CardDefaults.cardColors()
    }
    Card(modifier = Modifier.fillMaxWidth(), colors = colors) {
        Text(message, modifier = Modifier.padding(12.dp))
    }
}

@Composable
private fun TrackRow(track: LocalTrack, onClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(track.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                "${track.artist} · ${track.album}",
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        Text(formatDuration(track.durationMs), style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun NowPlayingBar(
    state: Phase0State,
    onPrevious: () -> Unit,
    onToggle: () -> Unit,
    onNext: () -> Unit,
) {
    Surface(tonalElevation = 3.dp) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                state.nowPlaying
                    ?: if (state.playerReady) "Chưa phát bài nào" else "Đang kết nối MusicService…",
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            TextButton(onClick = onPrevious, enabled = state.playerReady) { Text("⏮") }
            FilledTonalButton(onClick = onToggle, enabled = state.playerReady) {
                Text(if (state.isPlaying) "⏸" else "▶")
            }
            TextButton(onClick = onNext, enabled = state.playerReady) { Text("⏭") }
        }
    }
}

private fun fmt(value: Double): String = String.format(Locale.US, "%.2f", value)

private fun formatDuration(ms: Long): String {
    val totalSec = ms / 1000
    return "%d:%02d".format(totalSec / 60, totalSec % 60)
}
