# FFmpeg 扩展上游与本地改造

Novum 的独立扩展以 AndroidX Media3 `libraries/decoder_ffmpeg` **1.11.1** 的音频
Java/JNI 包装层为基础。版本配置见 [`ffmpeg-decoder/build.gradle.kts`](../ffmpeg-decoder/build.gradle.kts)，
必须与主工程 [`gradle/libs.versions.toml`](../gradle/libs.versions.toml) 对齐。

上游此版本的 `ExperimentalFfmpegVideoRenderer` 是未完成占位类：默认 supportsFormat 返回
不支持，createDecoder 返回 null。Novum 在独立源码工程中补充视频 decoder、Surface renderer
与 JNI；不能把本地新增实现归为上游已发布、已验证的通用能力。

| 本地源码 | 职责与来源 |
| --- | --- |
| `FfmpegAudioRenderer`、`FfmpegAudioDecoder`、`ffmpeg_jni.cc` | 保留 Media3 音频包装层及本地适配 |
| `ExperimentalFfmpegVideoRenderer`、`FfmpegVideoDecoder` | 本地补充的 SDR 软件视频解码与 Media3 时钟对接 |
| `ffmpeg_video_jni.cc` | 本地视频 JNI、AVFrame 引用与 RGBA Surface 输出 |
| `CMakeLists.txt` | 每 ABI 静态 avcodec/avutil/swresample/swscale，链接进独立 JNI 库 |
| `build.sh`、`build_ffmpeg.sh` | 固定源码 SHA-256、构建指纹、默认两个 ARM ABI，显式可选模拟器 ABI |

FFmpeg 固定下载官方 `6.0.1` 归档，SHA-256 为
`9b16b8731d78e596b4be0d720428ca42df642bb2d78342881ff7f5bc29fc9623`。
不再依赖会移动的 `release/6.0` 分支；本轮未采用未核实的 `6.0.2`。
静态源码目录、解码器列表、工具链版本、构建和测试命令统一见 [FFmpeg 扩展说明](ffmpeg.md)。

## 技术参考（主源）

- [Media3 FFmpeg 扩展源码与构建说明](https://github.com/androidx/media/tree/1.11.1/libraries/decoder_ffmpeg)：核对音频扩展及原占位视频类，升级时重新审阅 API。
- [Media3 DecoderVideoRenderer API](https://developer.android.com/reference/androidx/media3/exoplayer/video/DecoderVideoRenderer)：使用播放器时间轴进行视频输出与丢帧管理。
- [FFmpeg 6.0 send/receive API](https://ffmpeg.org/doxygen/6.0/group__lavc__encdec.html)：输入输出非一一对应、EAGAIN、EOS drain 与 flush 约定。
- [FFmpeg 官方源码发布目录](https://ffmpeg.org/releases/)：固定归档来源；归档内头文件是本轮实际编译的 API 基准。
- [Android NDK ANativeWindow](https://developer.android.com/ndk/reference/group/a-native-window)：Surface 引用、buffer 锁定、stride 与提交。
- [Android NDK C++ runtime](https://developer.android.com/ndk/guides/cpp-support)：静态/共享 runtime 的边界；跨库 C++ 对象和异常需要一致的 runtime。
- [Android 16 KB 页大小支持](https://developer.android.com/guide/practices/page-sizes)：检查最终共享库和 APK，而非只修改构建标志。

本轮还直接检查了源码归档内 `libavcodec/avcodec.h`、`libavutil/frame.h`、
`libswscale/swscale.h`，以及 NDK 26.3 的头文件和 MPV 二进制导出版本。
MPV 的 FFmpeg 与本扩展主版本不同，不能混用头文件、库或帧对象。

包装层保留 Apache-2.0 版权声明；FFmpeg 静态库按实际 configure 结果和
[LGPL 原件](../ffmpeg-decoder/LICENSE_FFMPEG_LGPLv2.1.txt) 分发。
这不替代 MPV、VLC、libass 等依赖各自的许可要求；见 [第三方声明](third-party-notices.md)。
