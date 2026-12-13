# Media3 播放增强与边界

更新于 2026-12-13。默认播放器保留 AndroidX Media3 1.11.1 的平台硬件解码和 SurfaceView 输出；扩展补齐已验证的兼容能力。本文不把芯片或输出链路未提供的能力算作已实现。

## 已有能力与本轮修订

| 方向 | 当前实现 | 本轮处理 |
| --- | --- | --- |
| 音视频解码 | `OffloadRenderersFactory` 开启 extension `ON` 与 decoder fallback；平台先选，FFmpeg 扩展兜底 | 保留优先级；视频软件重试只改变视频优先级，音频不抢占可工作的硬件/直通路径 |
| FFmpeg 视频 | 实际解码帧经 Media3 时钟输出到 Surface；8-bit SDR 可走 EGL/YUV，其他支持的 SDR 格式经 CPU 转 RGBA8 | 所有编码逐帧检查显式颜色矩阵，避免中途 metadata 变化沿用错误转换；独立测试见 [FFmpeg 文档](ffmpeg.md) |
| 音频直通 | 带 Context 的 `DefaultAudioSink` 按实际音轨和当前输出检测；关闭直通会拒绝压缩格式 bypass/offload，先解码 PCM | 下一次服务端协商重新读取当前音频路由；API 33+ 区分 bitstream 与 DSP offload，DTS-HD/TrueHD 也分别探测 |
| 音频 offload | 压缩音频交给设备 DSP，与 HDMI bitstream 直通是不同输出模式 | 通过真实 `AudioOffloadPreferences` 设置允许而非强制；不再仅设置会被 renderer 配置覆盖的 sink 初始值，保留普通解码回退与倍速支持约束 |
| ASS/SSA | 独立 libass 会话、Matroska extractor/parser、定制 text renderer 和透明 GL overlay；字幕沿用鉴权 DataSource | 保留已有实现；不把字幕合成改成全视频 GPU effect，避免默认增加 4K 视频处理负担 |
| 内存缓冲 | `memoryAwareLoadControl` 同时限制时间和字节，按 Java heap / 当前空闲内存 / low-RAM 控制上限 | 保留有界预算，不按高码率建议一律增大内存；并行 Range 读取与真实服务端能力校验仍沿用传输层 |
| 帧率/HDR | 刷新率由电视系统处理；仅只读当前显示模式，平台硬解优先 | 已移除应用 Window 模式切换及 Surface 帧率提示，Media3 帧率切换策略固定关闭；不新增未经验证的 HDR 色调映射 |

## 音频路由与协商

此前设备能力快照整份永久缓存：用户拔掉功放或切换 HDMI 音频输出后，即使下次播放，向 Emby 声明的压缩音频集合仍可能来自旧路由。现在仅缓存昂贵的视频 decoder 枚举及固定设备信息，每次能力快照重新读取音频支持。正在播放时的输出重检测由 Media3 自身带 Context 的 AudioSink 处理；不再给它写死 `AudioCapabilities`。固定版本中该 builder 参数仅在没有 Context 时使用。[Media3 1.11.1 AudioSink builder](https://github.com/androidx/media/blob/1.11.1/libraries/exoplayer/src/main/java/androidx/media3/exoplayer/audio/DefaultAudioSink.java)

当前探测使用 48kHz、5.1 声道作为代表格式；这只能生成保守的协商提示，不能证明所有 profile、采样率、声道数都能直通。API 29–32 的 `isDirectPlaybackSupported` 不能区分所有直通/offload 情况，遵循 TV surround 探测方式；API 33+ 用 bitstream 能力位作区分。DSP offload 单独读取，不能因“可直通 DTS”就宣布存在 DSP 解码能力。DTS 与 DTS-HD 在 Emby 声明中使用同一个 DTS 家族名，最终实际编码和声道支持由 Media3 检查。[Android AudioManager](https://developer.android.com/reference/android/media/AudioManager#getDirectPlaybackSupport(android.media.AudioFormat,%20android.media.AudioAttributes))、[Media3 音频能力实现](https://github.com/androidx/media/blob/1.11.1/libraries/exoplayer/src/main/java/androidx/media3/exoplayer/audio/AudioCapabilities.java)

`AudioOffloadPreferences` 在固定版本中默认禁用，renderer 会把 track selector 的配置重新写入 sink。修订后的工厂通过播放器 track-selection 参数设置 `ENABLED`，不使用 `REQUIRED`；没有符合条件的 DSP 轨道时仍可普通解码。固定版本的 track selector 还要求没有已选的视频等非音频 renderer，因而普通电影/剧集不会因这个偏好就变成 DSP offload；HDMI 直通是独立模式，不受这个 audio-only 限制。倍速支持作为 offload 约束，缺少该能力的 DSP 即便在纯音频播放也不会被选中，因此这里仅表示“允许符合条件的 offload”，不代表设备已经运行它或视频播放能提速。直通和 offload 都不经过 PCM 延迟处理器；普通 16-bit PCM 保留项目的音画延迟处理。[TrackSelectionParameters](https://github.com/androidx/media/blob/1.11.1/libraries/common/src/main/java/androidx/media3/common/TrackSelectionParameters.java)、[MediaCodecAudioRenderer](https://github.com/androidx/media/blob/1.11.1/libraries/exoplayer/src/main/java/androidx/media3/exoplayer/audio/MediaCodecAudioRenderer.java)、[DefaultTrackSelector 的 offload 门控](https://github.com/androidx/media/blob/1.11.1/libraries/exoplayer/src/main/java/androidx/media3/exoplayer/trackselection/DefaultTrackSelector.java)

本轮 `core:data` 定向 11 项测试（新增音频路由 7 项与既有 HEVC 4 项）已通过，零失败、错误或跳过。覆盖路由能力加入/移除、固定视频枚举仅执行一次、直通开关、API 33 bitstream/offload 位区分、单编码 vendor 查询失败隔离；播放器工厂另增加真正的 offload track-selection 参数和语言偏好保留用例，需随整包回归验证。实机功放热插拔、DTS-HD/TrueHD bitstream 和 DSP 输出仍需按实际链路验收，不能由 JVM 测试推定。

## 对参考方案的取舍

- FFmpeg 音频扩展已经接入。格式覆盖由实际 decoder 构建、MIME/profile 与协商决定，没有“95%”之类覆盖率证据。视频扩展也不等于桌面 FFmpeg 全格式全特性支持。[Media3 扩展说明](https://github.com/androidx/media/tree/1.11.1/libraries/decoder_ffmpeg)
- 音频直通依赖设备、系统音频策略与 HDMI/回音壁能力；不把 AC3、E-AC3、DTS、DTS-HD、TrueHD 列表整体强制声明为支持。拔掉输出设备后下一次协商不会继续沿用旧声明。
- 2026-12-13 起，按实机反馈移除播放器自适应刷新率功能及设置入口。应用不再主动设置 Window 显示模式或调用 `Surface.setFrameRate()`，Media3 内建帧率请求策略也设为 `OFF`；输出刷新率交由电视系统处理。旧版偏好字段仅保留数据兼容，不影响播放。弹幕按系统实际提供的显示帧回调推进，详见 [弹幕修复记录](danmu-performance-2026-12-13.md)。
- HDR10、HDR10+、HLG、Dolby Vision 的正确解码与显示仍取决于平台与设备。Transform/Effect 的 tone mapping 有版本、路径和设备限制；把 HDR 当 SDR 会出现发灰，不能作为转换方案。当前不默认启用全帧 GPU effect 或超分，保持平台硬件解码路径；本播放器不请求服务器转码。[Media3 HDR 播放支持](https://developer.android.com/media/media3/exoplayer/supported-formats#hdr_video_playback)、[官方 tone mapping 范围](https://developer.android.com/media/media3/transformer/tone-mapping)
- 当前客户端以 Emby HTTP(S) 播放地址为入口。新增 SMB/NFS/FTP 是新的媒体入口与凭据模型；现阶段不为扩展协议引入额外库或第二套网络栈。

后续优先收集同片源同区间的首帧时间、输出/解码丢帧、缓冲时长、CPU/PSS 与实际输出格式。HDR/DV、ASS 动画和音频 bitstream 分开验收；普通 SDR 出图不能替代这些结果。
