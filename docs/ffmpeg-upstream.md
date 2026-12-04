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
| `ffmpeg_video_jni.cc`、`video_surface_renderer.*` | 本地视频 JNI、AVFrame 引用、SDR EGL/YUV 输出与 RGBA 回退 |
| `CMakeLists.txt` | 每 ABI 静态 avcodec/avutil/swresample/swscale/dav1d，私有链接进独立 JNI 库 |
| `build.sh`、`build_ffmpeg.sh` | 固定源码 SHA-256、构建指纹、默认两个 ARM ABI，显式可选模拟器 ABI |
| `build_dav1d.py` | `0.2.27-dev` 新增；固定 dav1d 与 Meson，按 ABI 交叉构建 PIC 静态 AV1 decoder 依赖 |

FFmpeg 固定下载官方 `6.0.1` 归档，SHA-256 为
`9b16b8731d78e596b4be0d720428ca42df642bb2d78342881ff7f5bc29fc9623`。
不再依赖会移动的 `release/6.0` 分支；本轮未采用未核实的 `6.0.2`。
静态源码目录、解码器列表、工具链版本、构建和测试命令统一见 [FFmpeg 扩展说明](ffmpeg.md)。

AV1 开发依赖使用 VideoLAN 官方 `dav1d-1.5.5.tar.xz`，SHA-256
`ca96b1d0ba3f01f55de7231d775892b64994ba061aaeeaaa4f662a390b3abf9e`；
上游标签 commit 为 `6c7bee685677fd997a431302be4fea8ea4017606`。
它通过 FFmpeg 6.0.1 自带的 `libdav1d` wrapper 接入，不导入 MPV 的 FFmpeg 头文件或共享其动态库。
Dav1d 归档内原始 `COPYING` 为 BSD-2-Clause，已原文保留在
[`ffmpeg-decoder/LICENSE_DAV1D_BSD2.txt`](../ffmpeg-decoder/LICENSE_DAV1D_BSD2.txt)。
Meson `1.12.1` wheel 仅用于构建，固定 SHA-256
`930bc7542cbd9f57009e182fd014eba48cf1a0180a7b9006d2d32d8f168d8b02`；
工具自身的 Apache-2.0 许可保留在已校验 wheel 中。

以上属于 `0.2.27-dev` 的新增源码/构建输入，已发布 `v0.2.26` 的 FFmpeg 源包和二进制不包含
该 AV1 扩展。后续分发含 dav1d 的 AAR/APK 时，应同步提供与其对应的新源包及声明。

## 技术参考（主源）

- [Media3 FFmpeg 扩展源码与构建说明](https://github.com/androidx/media/tree/1.11.1/libraries/decoder_ffmpeg)：核对音频扩展及原占位视频类，升级时重新审阅 API。
- [Media3 DecoderVideoRenderer API](https://developer.android.com/reference/androidx/media3/exoplayer/video/DecoderVideoRenderer)：使用播放器时间轴进行视频输出与丢帧管理。
- [FFmpeg 6.0 send/receive API](https://ffmpeg.org/doxygen/6.0/group__lavc__encdec.html)：输入输出非一一对应、EAGAIN、EOS drain 与 flush 约定。
- [FFmpeg 官方源码发布目录](https://ffmpeg.org/releases/)：固定归档来源；归档内头文件是本轮实际编译的 API 基准。
- [dav1d 官方发布归档](https://download.videolan.org/pub/videolan/dav1d/1.5.5/)：固定 1.5.5 源码与归档 `COPYING`；其解码能力不直接等于本扩展的输出能力。
- [Android NDK ANativeWindow](https://developer.android.com/ndk/reference/group/a-native-window)：Surface 引用、buffer 锁定、stride 与提交。
- [Android NDK C++ runtime](https://developer.android.com/ndk/guides/cpp-support)：静态/共享 runtime 的边界；跨库 C++ 对象和异常需要一致的 runtime。
- [Android 16 KB 页大小支持](https://developer.android.com/guide/practices/page-sizes)：检查最终共享库和 APK，而非只修改构建标志。

本轮还直接检查了源码归档内 `libavcodec/avcodec.h`、`libavutil/frame.h`、
`libswscale/swscale.h`，以及 NDK 26.3 的头文件和 MPV 二进制导出版本。
MPV 的 FFmpeg 与本扩展主版本不同，不能混用头文件、库或帧对象。

包装层保留 Apache-2.0 版权声明；FFmpeg 静态库按实际 configure 结果和
[LGPL 原件](../ffmpeg-decoder/LICENSE_FFMPEG_LGPLv2.1.txt) 分发。
这不替代 MPV、VLC、libass 等依赖各自的许可要求；见 [第三方声明](third-party-notices.md)。
