# FFmpeg 包装层上游来源

Novum 的可选音频扩展使用 AndroidX Media3 `libraries/decoder_ffmpeg` 的 Java / JNI 包装层。当前包装层版本为 **1.11.1**，构建版本配置位于 [`ffmpeg-decoder/build.gradle.kts`](../ffmpeg-decoder/build.gradle.kts)，需要与主工程的 [`media3` 版本](../gradle/libs.versions.toml) 同步。

| 本地源码 | 职责 |
| --- | --- |
| [`decoder/src/main/java/`](../ffmpeg-decoder/decoder/src/main/java/) | `FfmpegAudioRenderer` 等 Java 包装层 |
| [`ffmpeg_jni.cc`](../ffmpeg-decoder/decoder/src/main/jni/ffmpeg_jni.cc) | Java 与 FFmpeg 间的 JNI 接口 |
| [`CMakeLists.txt`](../ffmpeg-decoder/decoder/src/main/jni/CMakeLists.txt) | 引用各 ABI 静态库并链接 JNI |
| [`build_ffmpeg.sh`](../ffmpeg-decoder/decoder/src/main/jni/build_ffmpeg.sh) | 使用 NDK 编译四 ABI 的 FFmpeg 静态库 |

当前项目使用 NDK `26.3.11579264`、CMake `3.22.1` 和 Android API 24，启用 `ac3`、`eac3`、`truehd`、`dca` 解码器。实际构建命令统一维护在 [FFmpeg 扩展说明](ffmpeg.md)，不再沿用上游仓库目录布局或旧 NDK 示例。

上游参考：[Media3 FFmpeg 扩展](https://github.com/androidx/media/blob/release/libraries/decoder_ffmpeg/README.md)、[支持的格式](https://developer.android.com/media/media3/exoplayer/supported-formats#ffmpeg-library)。上游 release 分支可能变化；严格复现某次产物仍需记录实际源码快照。

包装层保留源码中的 Apache-2.0 版权头；独立 FFmpeg 库的许可见 [FFmpeg LGPL 原件](../ffmpeg-decoder/LICENSE_FFMPEG_LGPLv2.1.txt) 和 [第三方声明](third-party-notices.md)。
