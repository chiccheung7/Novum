package com.novum.tv.core.capability

/**
 * 设备能力快照。
 *
 * TV 端的解码与音频输出能力差异极大（同一颗 SoC 配不同面板 / 功放，可直通的编码就不同），
 * 因此所有「这台机器能不能播」的判断都集中到这里，播放器与设备能力声明只消费快照，
 * 不在业务代码里硬编码机型或编码列表。
 *
 * @param audioPassthrough 输出链路（HDMI / 功放）真正支持直通的音频编码，如 `ac3`、`eac3`、`dts`。
 * @param supportsAudioOffload 是否支持音频 offload（压缩音频交给 DSP，省 CPU 与功耗）。
 * @param videoCodecs 设备具备硬件解码器的视频编码，如 `h264`、`hevc`、`av1`。
 * @param supportsHdr 显示端是否支持 HDR（HDR10 / HLG / Dolby Vision 任一）。
 * @param supportsDolbyVision 显示端是否支持 Dolby Vision（双层 DV 还需解码器支持，见规划逻辑）。
 * @param isLowRam 系统是否判定为低内存设备，用于下调图片缓存与预加载。
 * @param supportsHevcMain10 硬件明确支持 HEVC 10-bit；null 表示无法可靠探测，智能协商应保守声明。
 */
data class DeviceCapabilities(
    val audioPassthrough: Set<String> = emptySet(),
    val supportsAudioOffload: Boolean = false,
    val videoCodecs: Set<String> = setOf("h264"),
    val supportsHdr: Boolean = false,
    val supportsDolbyVision: Boolean = false,
    val isLowRam: Boolean = false,
    val supportsHevcMain10: Boolean? = null,
)

/**
 * 设备能力提供者。
 *
 * 抽象成接口的目的：
 * - 单元测试可以注入固定能力，验证「能力 → 声明 / 播放策略」的映射；
 * - 未来开源时换设备只需换实现，不必改播放器与数据层。
 */
interface CapabilityProvider {

    /** 当前设备能力快照；昂贵的编解码器枚举可缓存，音频路由等可变能力不能永久缓存。 */
    val capabilities: DeviceCapabilities

}
