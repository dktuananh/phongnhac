package dev.musicapp.playback

import org.junit.Assert.assertEquals
import org.junit.Test

class SoundSettingsTest {
    private val tags = ReplayGainTags(trackGain = -6.02f, trackPeak = null, albumGain = -3f, albumPeak = 0.8f)

    @Test
    fun replayGainOffKeepsFullVolume() {
        assertEquals(1f, tags.volume(SoundSettings(replayGain = ReplayGainMode.OFF)), 1e-4f)
    }

    @Test
    fun trackAndAlbumModesUseTheirGain() {
        assertEquals(0.5f, tags.volume(SoundSettings(replayGain = ReplayGainMode.TRACK)), 1e-3f)
        assertEquals(0.708f, tags.volume(SoundSettings(replayGain = ReplayGainMode.ALBUM)), 1e-3f)
    }

    @Test
    fun peakAndCeilingLimitVolume() {
        // +6 dB không khuếch đại được quá 1; đỉnh 1.6 giới hạn còn 1/1.6.
        val loud = ReplayGainTags(trackGain = 6f, trackPeak = 1.6f, albumGain = null, albumPeak = null)
        assertEquals(0.625f, loud.volume(SoundSettings(replayGain = ReplayGainMode.TRACK)), 1e-4f)
        val quiet = ReplayGainTags(trackGain = 6f, trackPeak = 0.2f, albumGain = null, albumPeak = null)
        assertEquals(1f, quiet.volume(SoundSettings(replayGain = ReplayGainMode.ALBUM)), 1e-4f)
    }

    @Test
    fun untaggedTrackUsesDefaultGain() {
        val none = ReplayGainTags(null, null, null, null)
        assertEquals(0.501f, none.volume(SoundSettings(replayGain = ReplayGainMode.TRACK, noTagGainDb = -6f)), 1e-3f)
    }

    @Test
    fun eqCurveInterpolatesOnLogFrequency() {
        val levels = listOf(10f, 0f, 0f, 0f, -10f)
        assertEquals(10f, EqPreset.levelAt(levels, 31.0), 1e-4f) // dưới dải đầu
        assertEquals(10f, EqPreset.levelAt(levels, 60.0), 1e-4f)
        assertEquals(0f, EqPreset.levelAt(levels, 910.0), 1e-4f)
        assertEquals(-10f, EqPreset.levelAt(levels, 16_000.0), 1e-4f)
        // Giữa 60 và 230 Hz theo log: sqrt(60*230) ≈ 117 Hz → 5 dB.
        assertEquals(5f, EqPreset.levelAt(levels, 117.47), 0.05f)
    }

    @Test
    fun presetsHaveFiveBandsWithinRange() {
        EqPreset.ALL.forEach { p ->
            assertEquals(p.name, EqPreset.BANDS_HZ.size, p.levels.size)
            p.levels.forEach { assert(it in -EqPreset.MAX_DB..EqPreset.MAX_DB) }
        }
    }
}
