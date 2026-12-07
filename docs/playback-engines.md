# Media3 播放架构

播放器使用单一 AndroidX Media3/ExoPlayer 实例与 Compose UI。媒体请求由 Media3 `OkHttpDataSource` 承载；平台硬件解码器优先，经过审计且与工程 Media3 版本对齐的 FFmpeg 扩展只作为本机软件解码回退。

Emby `PlaybackInfo` 请求显式启用 DirectPlay/DirectStream 并关闭转码。播放地址依次使用服务端返回的直连或转封装地址，缺失时回落标准静态流；播放中切换版本或线路仍保持本地播放策略。客户端不请求服务器编码、HLS 转码或烧录字幕。

Media3 Tracks 负责本地音视频轨选择。普通字幕走 Media3 渲染，ASS/SSA 走独立 libass 图层，字幕网络请求沿用当前鉴权数据源。可选字幕失败不会终止视频播放。软件视频解码只在已识别的硬件解码失败后尝试一次；不支持的 HDR/Dolby Vision 转换不会伪装成成功。

当前依赖取舍：

- 已使用 `media3-datasource-okhttp` 与 `media3-ui-compose`，和现有 OkHttp/Compose 架构一致。
- 保留自建并审计的 Media3 FFmpeg 扩展；不接入 Jellyfin 的 GPL-3.0 FFmpeg decoder，其固定 Media3 版本也与本项目 1.11.1 不一致。
- 不增加 `media3-cast`、`media3-effect` 或 `media3-transformer`。目前没有 Cast 远程播放、视频特效、导出或转码功能需求；它们不会提升普通本地播放的解码能力。
- 不添加第二个播放器内核或第二套媒体网络层。

构建和许可材料见 [FFmpeg 音视频扩展](ffmpeg.md)、[libass 字幕渲染](libass.md) 与[第三方声明](third-party-notices.md)。电视验收按[播放验证清单](tv-playback-validation.md)记录实际首帧、字幕、缓冲、音频输出及设备边界。
