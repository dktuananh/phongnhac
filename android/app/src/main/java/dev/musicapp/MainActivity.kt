package dev.musicapp

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import dev.musicapp.ui.MusicAppRoot
import dev.musicapp.ui.MusicTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = appContainer
        // Chỉ lần mở đầu: xoay màn hình (tạo lại activity) không được phát lại phím tắt.
        if (savedInstanceState == null) AppShortcuts.handle(this, intent)
        setContent {
            MusicTheme {
                // testTag → resource-id để UiAutomator (module baselineprofile) tìm được phần tử Compose.
                Box(Modifier.semantics { testTagsAsResourceId = true }) {
                    MusicAppRoot(container)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        AppShortcuts.handle(this, intent)
    }
}
