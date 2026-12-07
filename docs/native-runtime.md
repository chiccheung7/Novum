# 原生库归属与验证

当前应用的原生运行时用于 Media3 解码与本地 ASS/SSA 字幕渲染。

## 当前运行库

| 组件 | 来源与用途 | 许可/边界 |
| --- | --- | --- |
| `libass.so`、`libasskt.so` | `ass-kt:0.5.1` 与 libass 0.17.4，供本地 ASS/SSA 字幕渲染 | libass 为 ISC；FriBidi 为 LGPL 2.1+，其它原生依赖按各自许可处理 |
| `libffmpegJNI.so` | `app/libs/media3-ffmpeg-decoder.aar`，Media3 1.11.1 对齐的本地音视频解码回退 | FFmpeg 构建及 dav1d 等组件保留各自许可；不能将 AAR 整体视为 Apache-2.0 |
| `libc++_shared.so` | 由固定版本的 `ass-kt:0.5.1` AAR 提供；当前 FFmpeg AAR 不打包此运行库 | 重复 native providers 应使构建失败；APK 校验须确认唯一提供者及符号完整性 |

实际依赖版本、AAR 来源、重建方法、FFmpeg 编码范围与源包哈希见 [FFmpeg 文档](ffmpeg.md)、[上游来源记录](ffmpeg-upstream.md)和 [libass 文档](libass.md)。只有进入最终 APK 的库才决定该 APK 的许可和功能边界；独立工程中的源码若未重建并接入 AAR，不会改变当前应用。

## 校验

重建或更新原生 AAR 后，运行对应模块校验与测试；生成 APK 后，按 ABI 检查实际 `.so` 列表、重复条目、JNI 符号和 ELF 对齐。当前验证脚本为 `tools/verify-native-ownership.py`，其参数和所需 NDK 路径以 `--help` 与仓库构建脚本为准。工具、模拟器或源码审计不能代替电视上的真实播放、字幕字形、音频输出和长时稳定性测试。
