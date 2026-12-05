package com.novum.tv.data.settings

/** 使用名称持久化；不要调整已有值的拼写或使用 ordinal 存储。 */
enum class PlaybackMode {
    LocalDirect,
    Auto,
    ForceTranscode,
}

enum class PlayerEngineType {
    Media3,
    Mpv;

    companion object {
        /** Persisted names are stable; removed LibVlc and unknown names safely use Media3. */
        fun fromStoredName(value: String?): PlayerEngineType = entries.firstOrNull { it.name == value } ?: Media3
    }
}

/** Persist names, not ordinals. Auto tries direct MediaCodec output before copy-back. */
enum class MpvDecodeMode {
    Auto,
    Copy,
    Software,
}

/** Output path is independent from the GPU decoder preference; persisted names stay stable. */
enum class MpvVideoOutput {
    Gpu,
    DirectExperimental,
}

/** 遥控器档位，两处设置入口使用同一组 bps 值。 */
val STREAMING_BITRATE_STEPS: List<Long> = listOf(
    8_000_000L, 20_000_000L, 40_000_000L, 80_000_000L, 140_000_000L,
)

const val MIN_STREAMING_BITRATE = 1_000_000L
const val MAX_STREAMING_BITRATE = 200_000_000L

/** 全局设置与播放抽屉共用的单次快进/快退步长，单位秒。 */
val SEEK_STEP_STEPS: List<Int> = listOf(5, 10, 15, 30, 60)
const val DEFAULT_SEEK_STEP_SECONDS = 10
const val MIN_SEEK_STEP_SECONDS = 3
const val MAX_SEEK_STEP_SECONDS = 60

/** 兼容旧版自定义秒数，同时保证毫秒换算和长按加速始终有界。 */
fun Int.clampedSeekStepSeconds(): Int = coerceIn(MIN_SEEK_STEP_SECONDS, MAX_SEEK_STEP_SECONDS)
