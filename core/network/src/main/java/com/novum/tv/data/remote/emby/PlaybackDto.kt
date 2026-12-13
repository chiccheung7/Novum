package com.novum.tv.data.remote.emby

import kotlinx.serialization.Serializable

/** PlaybackInfo contract with all server encoding explicitly disabled. */
@Serializable
data class PlaybackInfoRequestDto(
    val MediaSourceId: String? = null,
    val StartTimeTicks: Long? = null,
    // Null defaults ensure explicit booleans are emitted when Json.encodeDefaults is disabled.
    val EnableDirectPlay: Boolean? = null,
    val EnableDirectStream: Boolean? = null,
    val EnableTranscoding: Boolean? = null,
    val IsPlayback: Boolean? = null,
)

/**
 * 播放信息响应。
 *
 * @param MediaSources 可播放的媒体源，通常一个条目对应多个版本。
 * @param PlaySessionId 播放会话 id，进度上报时服务端用它归并会话。
 */
@Serializable
data class PlaybackInfoDto(
    val MediaSources: List<MediaSourceDto> = emptyList(),
    val PlaySessionId: String? = null,
)

/**
 * 媒体源。
 *
 * `DirectStreamUrl` 由服务端下发，可能是托管商自定义路径；不能假设为 Emby 标准路径。
 *
 * @param Id 媒体源 id。
 * @param Container 封装格式。
 * @param SupportsDirectPlay 是否支持原样直连。
 * @param SupportsDirectStream 是否支持转封装直连。
 * @param DirectStreamUrl 直连地址（相对路径，带 api_key）。
 * @param MediaStreams 音视频与字幕轨。
 * @param RunTimeTicks 时长（ticks）。
 */
@Serializable
data class MediaSourceDto(
    val Id: String? = null,
    /** 版本名（多版本条目服务端下发，如「4K HDR」「1080p」）；可能为空。 */
    val Name: String? = null,
    val Container: String? = null,
    val Protocol: String? = null,
    val SupportsDirectPlay: Boolean = false,
    val SupportsDirectStream: Boolean = false,
    val DirectStreamUrl: String? = null,
    val MediaStreams: List<MediaStreamDto> = emptyList(),
    val RunTimeTicks: Long? = null,
    /** 文件大小（字节），多版本「文件大小优先」策略用；可能为空。 */
    val Size: Long? = null,
    /** 文件路径；服务端可能不下发。 */
    val Path: String? = null,
    /** 服务端明确选择的字幕轨；-1 表示默认关闭，缺失时不推定索引。 */
    val DefaultSubtitleStreamIndex: Int? = null,
)

/**
 * 单条媒体轨。
 *
 * @param Type `Video` / `Audio` / `Subtitle`。
 * @param Index 轨序号，切换轨道时使用。
 * @param Codec 编码，如 `h264` / `aac` / `subrip`。
 * @param Language 语言标签。
 * @param DisplayTitle 服务端给的展示名。
 * @param IsDefault 是否默认轨。
 * @param IsExternal 是否外挂字幕。
 * @param DeliveryUrl 外挂字幕地址。
 * @param Width 视频宽度（像素）。
 * @param Height 视频高度（像素）。
 * @param BitRate 码率（bps）。
 * @param FrameRate 帧率。
 * @param VideoRange HDR 标识（`HDR` / `SDR`）。
 * @param VideoRangeType 精细 HDR 类型（`HDR10` / `HLG` / `DOVI` / `DOVIWithHDR10` …）。
 * @param Channels 声道数。
 * @param Profile 编码 Profile（`Dolby Atmos` 等）。
 */
@Serializable
data class MediaStreamDto(
    val Type: String? = null,
    val Index: Int? = null,
    val Codec: String? = null,
    val Language: String? = null,
    val DisplayTitle: String? = null,
    /** 轨道名（部分服务端用 Title 承载「Hong Kong/Forced/SDH」等版本信息）。 */
    val Title: String? = null,
    val IsDefault: Boolean = false,
    val IsExternal: Boolean = false,
    val DeliveryUrl: String? = null,
    val Width: Int? = null,
    val Height: Int? = null,
    val BitRate: Long? = null,
    val FrameRate: Float? = null,
    val AverageFrameRate: Float? = null,
    val RealFrameRate: Float? = null,
    val BitDepth: Int? = null,
    val VideoRange: String? = null,
    val VideoRangeType: String? = null,
    val Channels: Int? = null,
    /** 编码 Profile（`Dolby Atmos` 等），Hero 杜比全景声标志用。 */
    val Profile: String? = null,
    val CodecTag: String? = null,
    val DvProfile: Int? = null,
)

/**
 * 播放进度上报体。
 *
 * @param ItemId 条目 id。
 * @param PositionTicks 当前位置（ticks）。
 * @param IsPaused 是否暂停。
 * @param CanSeek 是否允许拖动。
 * @param PlayMethod `DirectPlay` / `DirectStream`。
 * @param PlaySessionId PlaybackInfo 返回的会话 id，服务端据此把进度归并到本次播放。
 */
@Serializable
data class PlaybackProgressDto(
    val ItemId: String,
    val PositionTicks: Long,
    // Required constructor arguments keep false/true and DirectPlay on the wire even with encodeDefaults=false.
    val IsPaused: Boolean,
    val CanSeek: Boolean,
    val PlayMethod: String,
    val PlaySessionId: String? = null,
)
