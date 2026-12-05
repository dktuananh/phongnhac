package dev.musicapp.playback

import android.content.Context
import android.content.SharedPreferences
import android.os.Bundle
import kotlin.math.log10
import kotlin.math.min
import kotlin.math.pow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ReplayGainMode { OFF, TRACK, ALBUM }

/** Cài đặt âm thanh: UI ghi, [MusicService] đọc (cùng tiến trình, chung một đối tượng). */
data class SoundSettings(
    val replayGain: ReplayGainMode = ReplayGainMode.OFF,
    /** Tăng/giảm thêm (dB) khi ReplayGain bật; bài không có tag dùng [noTagGainDb]. */
    val noTagGainDb: Float = -6f,
    val speed: Float = 1f,
    val eqEnabled: Boolean = false,
    /** Chỉ số trong [EqPreset.ALL]; -1 = tuỳ chỉnh ([eqCustom]). */
    val eqPreset: Int = 0,
    /** Mức (dB) của 5 dải [EqPreset.BANDS_HZ] khi tuỳ chỉnh. */
    val eqCustom: List<Float> = List(EqPreset.BANDS_HZ.size) { 0f },
) {
    /** Đường cong EQ đang dùng (dB theo 5 dải). */
    val eqLevels: List<Float> get() = if (eqPreset in EqPreset.ALL.indices) EqPreset.ALL[eqPreset].levels else eqCustom
}

/** Preset EQ theo 5 dải chuẩn; service nội suy sang các dải của thiết bị. */
data class EqPreset(val name: String, val levels: List<Float>) {
    companion object {
        val BANDS_HZ = listOf(60, 230, 910, 3_600, 14_000)
        const val MAX_DB = 12f

        val ALL = listOf(
            EqPreset("Phẳng", listOf(0f, 0f, 0f, 0f, 0f)),
            EqPreset("Bass mạnh", listOf(6f, 4f, 0f, 0f, 0f)),
            EqPreset("Giọng hát", listOf(-2f, 0f, 3f, 3f, 1f)),
            EqPreset("Trong trẻo", listOf(0f, 0f, 0f, 3f, 5f)),
            EqPreset("Pop", listOf(-1f, 2f, 4f, 2f, -1f)),
            EqPreset("Rock", listOf(4f, 2f, -2f, 2f, 4f)),
            EqPreset("Jazz", listOf(3f, 1f, -1f, 1f, 3f)),
            EqPreset("Cổ điển", listOf(4f, 2f, -1f, 2f, 3f)),
            EqPreset("Nhạc điện tử", listOf(5f, 3f, 0f, 2f, 4f)),
            EqPreset("Tai nghe nhỏ", listOf(4f, 2f, 0f, 1f, 2f)),
        )

        /** Mức (dB) của đường cong tại tần số [hz], nội suy tuyến tính theo log tần số. */
        fun levelAt(levels: List<Float>, hz: Double): Float {
            val x = log10(hz.coerceAtLeast(1.0))
            val xs = BANDS_HZ.map { log10(it.toDouble()) }
            if (x <= xs.first()) return levels.first()
            if (x >= xs.last()) return levels.last()
            val i = xs.indexOfLast { it <= x }
            val t = ((x - xs[i]) / (xs[i + 1] - xs[i])).toFloat()
            return levels[i] + (levels[i + 1] - levels[i]) * t
        }
    }
}

/** ReplayGain của một bài (đọc từ extras của MediaItem). */
data class ReplayGainTags(val trackGain: Float?, val trackPeak: Float?, val albumGain: Float?, val albumPeak: Float?) {
    /**
     * Hệ số âm lượng (0..1). ExoPlayer không khuếch đại quá 1 nên gain dương bị chặn ở 1;
     * đỉnh (peak) giới hạn thêm để không méo tiếng.
     */
    fun volume(settings: SoundSettings): Float {
        val (gain, peak) = when (settings.replayGain) {
            ReplayGainMode.OFF -> return 1f
            ReplayGainMode.TRACK -> (trackGain ?: albumGain) to (trackPeak ?: albumPeak)
            ReplayGainMode.ALBUM -> (albumGain ?: trackGain) to (albumPeak ?: trackPeak)
        }
        var factor = 10f.pow((gain ?: settings.noTagGainDb) / 20f)
        if (peak != null && peak > 0f) factor = min(factor, 1f / peak)
        return factor.coerceIn(0f, 1f)
    }

    fun toBundle(into: Bundle) {
        trackGain?.let { into.putFloat(EXTRA_RG_TRACK_GAIN, it) }
        trackPeak?.let { into.putFloat(EXTRA_RG_TRACK_PEAK, it) }
        albumGain?.let { into.putFloat(EXTRA_RG_ALBUM_GAIN, it) }
        albumPeak?.let { into.putFloat(EXTRA_RG_ALBUM_PEAK, it) }
    }

    companion object {
        const val EXTRA_RG_TRACK_GAIN = "rg_track_gain"
        const val EXTRA_RG_TRACK_PEAK = "rg_track_peak"
        const val EXTRA_RG_ALBUM_GAIN = "rg_album_gain"
        const val EXTRA_RG_ALBUM_PEAK = "rg_album_peak"

        fun from(extras: Bundle?): ReplayGainTags {
            fun f(key: String) = extras?.takeIf { it.containsKey(key) }?.getFloat(key)
            return ReplayGainTags(f(EXTRA_RG_TRACK_GAIN), f(EXTRA_RG_TRACK_PEAK), f(EXTRA_RG_ALBUM_GAIN), f(EXTRA_RG_ALBUM_PEAK))
        }
    }
}

/** Lưu [SoundSettings] trong SharedPreferences, phát ra qua [state]. */
class PlaybackSettings private constructor(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("playback", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(load())
    val state: StateFlow<SoundSettings> = _state.asStateFlow()

    fun update(transform: (SoundSettings) -> SoundSettings) {
        val next = transform(_state.value)
        _state.value = next
        prefs.edit()
            .putString(KEY_RG, next.replayGain.name)
            .putFloat(KEY_SPEED, next.speed)
            .putBoolean(KEY_EQ_ON, next.eqEnabled)
            .putInt(KEY_EQ_PRESET, next.eqPreset)
            .putString(KEY_EQ_CUSTOM, next.eqCustom.joinToString(","))
            .apply()
    }

    private fun load(): SoundSettings {
        val d = SoundSettings()
        return SoundSettings(
            replayGain = runCatching { ReplayGainMode.valueOf(prefs.getString(KEY_RG, null)!!) }.getOrDefault(d.replayGain),
            speed = prefs.getFloat(KEY_SPEED, d.speed),
            eqEnabled = prefs.getBoolean(KEY_EQ_ON, d.eqEnabled),
            eqPreset = prefs.getInt(KEY_EQ_PRESET, d.eqPreset),
            eqCustom = prefs.getString(KEY_EQ_CUSTOM, null)
                ?.split(',')?.mapNotNull { it.toFloatOrNull() }
                ?.takeIf { it.size == EqPreset.BANDS_HZ.size }
                ?: d.eqCustom,
        )
    }

    companion object {
        private const val KEY_RG = "replay_gain"
        private const val KEY_SPEED = "speed"
        private const val KEY_EQ_ON = "eq_enabled"
        private const val KEY_EQ_PRESET = "eq_preset"
        private const val KEY_EQ_CUSTOM = "eq_custom"

        val SPEEDS = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f)

        @Volatile private var instance: PlaybackSettings? = null

        fun get(context: Context): PlaybackSettings =
            instance ?: synchronized(this) {
                instance ?: PlaybackSettings(context.applicationContext).also { instance = it }
            }
    }
}
