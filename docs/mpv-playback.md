# MPV 解码与卡顿排查

Novum 使用固定的 [mpv-android 2026-09-17](https://github.com/mpv-android/mpv-android/releases/tag/2026-09-17) 原生库。
上游应用版本为 `fdf74f6830c47dbaa8a22ac79726e8303f1db5af`，内含 mpv 版本为
`0b7ed670f7c353dd3dd4f8ae0fc788a181a15aa6`。本说明针对这些版本，不能直接套用其他版本的默认值。

## 解码选择

| 选项 | 实际 `hwdec` 配置 | 用途 |
| --- | --- | --- |
| 自动（默认） | Android 8.0 / API 26 及以上：`mediacodec,mediacodec-copy`；API 24/25：`mediacodec-copy` | 先尝试 GPU 硬件缓冲互操作，失败后尝试 copy-back |
| 兼容 | `mediacodec-copy` | 保留旧解码路径，供自动模式黑屏、花屏或颜色异常时切换 |
| 软件 | `no` | 禁用硬件解码，供格式兼容和故障对照；高分辨率媒体可能无法实时播放 |

自动与兼容模式都允许 mpv 在硬件初始化或解码失败后回退到软件。选中的设置不能证明硬件解码已生效，须看播放中的 `hwdec-current`。

自动模式遵循固定上游 [MPVView 的解码顺序和常用格式白名单](https://github.com/mpv-android/mpv-android/blob/fdf74f6830c47dbaa8a22ac79726e8303f1db5af/app/src/main/java/is/xyz/mpv/MPVView.kt)：
`h264,hevc,mpeg4,mpeg2video,vp8,vp9,av1`。白名单允许尝试硬解，不代表每台电视都支持这些编码的所有 profile、位深、分辨率与帧率。

输出继续使用 `vo=gpu`、`gpu-context=android`、OpenGL ES。默认双线性缩放、关闭插帧；额外画质选项由用户开启。
原来固定的 `mediacodec-copy` 会把解码结果复制回系统内存，再送至 GPU，可能增加高分辨率媒体的内存传输负担。
`mediacodec` 的 GPU 互操作可避免这条 copy-back 路径；仍需经过 GPU 渲染，不等同于系统播放器的原生视频直出。

依据为固定 mpv [hwdec 手册](https://github.com/mpv-player/mpv/blob/0b7ed670f7c353dd3dd4f8ae0fc788a181a15aa6/DOCS/man/options.rst)
及 [Android AImageReader 实现](https://github.com/mpv-player/mpv/blob/0b7ed670f7c353dd3dd4f8ae0fc788a181a15aa6/video/out/hwdec/hwdec_aimagereader.c)。
后者使用 API 26 引入的 AImageReader / AHardwareBuffer 接口，因此旧系统保留 copy-back。

## 诊断读法

MPV 诊断在文件载入后最多每 500 ms 采样一次；停止、换片与释放后清空。缺失读数显示为不可用，不能当作零。
字段含义遵循固定 mpv [属性手册](https://github.com/mpv-player/mpv/blob/0b7ed670f7c353dd3dd4f8ae0fc788a181a15aa6/DOCS/man/input.rst)。

| 读数 | 能说明什么 |
| --- | --- |
| `hwdec-current` | `mediacodec` / `mediacodec-copy` 表示实际硬解路径，`no` 表示软件解码；不可用时无法判断 |
| `current-vo` | 当前视频输出；正常有图时预期为 `gpu`，Surface 销毁期间可能为 `null` 或不可用 |
| `container-fps` | 容器声明的片源帧率，可能错误；不能作为实际渲染帧率 |
| `frame-drop-count` / `decoder-frame-drop-count` | 输出端与解码端累计丢帧，分别观察一段时间内的增量；跳转或坏帧也可能影响计数 |
| `demuxer-cache-duration` | 解复用缓存大致还可播放多久；该估计可能不可靠或不可用 |
| `paused-for-cache` | 是否正在因等待缓存而暂停 |
| `cache-buffering-state` | 缓冲到恢复播放门槛的进度，范围 0–100；并非整部影片下载百分比 |

同一片段先关闭额外画质，比较自动与兼容模式。缓存充足且输出丢帧持续增长时，重点检查解码/拷贝/渲染路径；
`paused-for-cache=true` 且缓存下降时，再检查吞吐、服务器或线路。两者都只是定位线索，不能单凭一项读数确定原因。
缓存仍保持前向 32 MiB、后向 8 MiB，鉴权流量继续经过受保护本地代理；没有据此扩大缓存或绕开代理。

## 设置同步与内核切换

全局设置与播放抽屉共用 DataStore 的 `mpv_decode_mode`，按枚举名称保存，缺失或未知值回落到自动。
播放页持续观察解码路径；改档沿现有播放器重建流程保留进度、播放/暂停意图及轨道选择，不重新请求播放计划。
当前使用其他内核时，修改 MPV 专用参数不触发该内核的重建。

跨内核原生回归还发现 LibVLC 3.7.8 的 Surface 重建竞态：AWindow 先关闭视频轨，
快速重新绑定时旧输出数量尚未归零，晚到的 `Vout=0` 又不会恢复视频轨，导致有效 Surface 一直无帧。
现由实际 Surface 就绪回调与 `Vout=0` 共同触发幂等恢复；仅媒体仍活动、绑定就绪且视频轨关闭时启用。
停止、结束与释放均禁止恢复，不重启媒体，也不修改音轨或字幕选择。

## 验证边界

单元测试只能验证选项映射、SDK 门槛、诊断过滤与生命周期逻辑；模拟器软件出图也不能证明电视的硬件路径正常。
雷鸟鹤 7 2024 款 75 寸等具体设备，仍需用相同片源分别检查实际解码路径、连续播放的丢帧增量、缓存和音画同步，
并覆盖暂停、跳转、字幕及 Surface 重建。不能仅由电视型号判断 CPU 性能不足。

固定 mpv 手册提示，非 copy 的 MediaCodec 路径会进行 RGB 转换，10-bit 输出也可能降为 8-bit。
HDR/Dolby Vision 色彩、亮度、位深和元数据呈现须在实际电视验证；自动解码不是原生 HDR/Dolby Vision 直通保证。
本说明记录配置与检查方法，不构成该电视已硬解或已流畅播放的实测结论。
