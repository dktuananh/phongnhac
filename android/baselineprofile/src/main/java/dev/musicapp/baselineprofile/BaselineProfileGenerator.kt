package dev.musicapp.baselineprofile

import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Sinh `app/src/release/generated/baselineProfiles/baseline-prof.txt`:
 * .\gradlew :app:generateBaselineProfile   (cần emulator có thư viện nhạc; ANDROID_SERIAL chọn thiết bị)
 */
@RunWith(AndroidJUnit4::class)
class BaselineProfileGenerator {
    @get:Rule
    val rule = BaselineProfileRule()

    @Test
    fun generate() = rule.collect(packageName = PACKAGE, includeInStartupProfile = true) {
        grantPermissions()
        pressHome()
        startActivityAndWait()
        browseLibrary()
    }
}
