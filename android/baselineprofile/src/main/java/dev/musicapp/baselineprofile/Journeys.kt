package dev.musicapp.baselineprofile

import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.Until

const val PACKAGE = "io.github.dktuananh.phongnhac"

/** Thiết bị cần có thư viện nhạc; cấp quyền trước để không vướng màn xin quyền. */
fun MacrobenchmarkScope.grantPermissions() {
    device.executeShellCommand("pm grant $PACKAGE android.permission.READ_MEDIA_AUDIO")
    device.executeShellCommand("pm grant $PACKAGE android.permission.POST_NOTIFICATIONS")
}

/** Đợi danh sách bài hát hiện ra (tab Bài hát mặc định). */
fun MacrobenchmarkScope.waitForSongs() {
    device.wait(Until.hasObject(By.res("songs_list")), 15_000)
}

/** Đường đi chính: cuộn danh sách bài, đổi tab, mở Đang phát. */
fun MacrobenchmarkScope.browseLibrary() {
    waitForSongs()
    val list = device.findObject(By.res("songs_list")) ?: return
    list.setGestureMargin(device.displayWidth / 5)
    repeat(3) { list.fling(Direction.DOWN) }
    list.fling(Direction.UP)
    device.waitForIdle()
    for (tab in listOf("Album", "Nghệ sĩ", "Playlist", "Bài hát")) {
        device.findObject(By.text(tab))?.click()
        device.waitForIdle()
    }
    // Mini player → Đang phát (nếu đang có bài).
    device.findObject(By.desc("Bài tiếp"))?.let {
        device.click(device.displayWidth / 3, it.visibleCenter.y)
        device.wait(Until.hasObject(By.text("Đang phát")), 3_000)
        device.pressBack()
    }
}
