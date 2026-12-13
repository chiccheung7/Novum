# FFmpeg 音视频扩展

[独立工程](../ffmpeg-decoder/)基于 [AndroidX Media3 1.11.1 的 FFmpeg 音频扩展](https://github.com/androidx/media/tree/1.11.1/libraries/decoder_ffmpeg)，Novum 增加了 SDR 视频解码器、JNI、Surface 输出和构建脚本。版本须与[主工程](../gradle/libs.versions.toml)对齐。应用只加载 `app/libs/media3-ffmpeg-decoder.aar`，修改扩展源码后需要重新构建并打包。

## 重建扩展

准备 JDK 17、SDK 37.1、NDK `26.3.11579264`、CMake `3.22.1`、Python 3.10+、Bash、make、curl、tar、xz、sha256sum、Ninja 与 pkg-config。Windows 可使用 MSYS2，按需指定 `PYTHON`。设置 `JAVA_HOME` 与 `ANDROID_HOME` 后在仓库根目录运行以下命令。

```sh
export PATH="$JAVA_HOME/bin:$PATH"
bash ffmpeg-decoder/build.sh
./gradlew -p ffmpeg-decoder :decoder:testDebugUnitTest :decoder:assembleRelease
./gradlew :app:assembleDebug
```

[构建脚本](../ffmpeg-decoder/build.sh)默认生成 `armeabi-v7a` 和 `arm64-v8a`，打印产物 SHA-256 并复制到 `app/libs/`。`--native-only` 只生成静态库。`NOVUM_NATIVE_JOBS` 默认为 8。`ANDROID_API` 固定为 24，静态库和 AAR JNI 必须使用同一 NDK 版本。

也可以使用 [Docker](development.md) 的原生镜像。接受 SDK 许可后运行以下命令，将导出的 AAR 复制到本机 `app/libs/` 再构建应用。

```sh
docker compose --profile native build --build-arg ACCEPT_ANDROID_SDK_LICENSES=yes ffmpeg
docker compose --profile native run --rm ffmpeg
mkdir -p app/libs
cp docker-output/app/libs/media3-ffmpeg-decoder.aar app/libs/
```

## 固定输入与打包

| 输入 | SHA-256 |
| --- | --- |
| [FFmpeg 6.0.1](https://ffmpeg.org/releases/ffmpeg-6.0.1.tar.xz) | `9b16b8731d78e596b4be0d720428ca42df642bb2d78342881ff7f5bc29fc9623` |
| [dav1d 1.5.5](https://download.videolan.org/pub/videolan/dav1d/1.5.5/dav1d-1.5.5.tar.xz) | `ca96b1d0ba3f01f55de7231d775892b64994ba061aaeeaaa4f662a390b3abf9e` |
| Meson 1.12.1 wheel | `930bc7542cbd9f57009e182fd014eba48cf1a0180a7b9006d2d32d8f168d8b02` |

[AV1 构建脚本](../ffmpeg-decoder/build_dav1d.py)校验下载文件。dav1d 对应提交 `6c7bee685677fd997a431302be4fea8ea4017606`。离线构建需提前缓存这三份归档到 `.gradle/novum-native/`，并准备好 Gradle 依赖。各 ABI 产物位于 `ffmpeg-decoder/decoder/src/main/jni/` 下对应版本的 `android-libs/<ABI>/`。脚本按 `.novum-build-fingerprint` 判断是否复用，dav1d 另有逐项哈希清单。修改过解包源码时应记录补丁并更新相关缓存。

`avcodec`、`avutil`、`swresample`、`swscale` 和 `dav1d` 静态链接进 `libffmpegJNI.so`，使用独立的静态 C++ 运行库。FFmpeg 6.0.1 的 libavcodec 主版本为 60，不能混用其他版本的库、头文件和帧对象。更新后复查[原生库归属和对齐](native-runtime.md)。

## 解码和显示范围

- 音频构建包括 AC3、E-AC3、DTS、TrueHD、AAC、MP3、FLAC、Opus 和 Vorbis。实际选择取决于 MIME、音轨和输出设备，软解输出 PCM。
- 视频构建包括 H.264、HEVC、VP8、VP9、MPEG-2、MPEG-4、MJPEG、VC-1、WMV3 与 AV1。`ExperimentalFfmpegVideoRenderer` 同时检查格式和实际可用的解码器。AV1 仅接受 Main、4:2:0、8/10-bit SDR。画面边长不超过 4096，像素总量不超过 4096 × 2304。分辨率上限不代表能实时播放。
- 8-bit 平面 YUV420/422/444、YUVJ、NV12/NV21 经 EGL/GLES2 上传纹理，按矩阵和范围转换。其他支持的 SDR 格式通过 swscale 转 RGBA8，10-bit SDR 会损失精度。HDR、BT.2020、Dolby Vision、DRM 和旋转不走软件输出。
- 每帧检查矩阵。BT.601、BT.709、FCC、SMPTE 240M 按标记处理，矩阵缺失时才按尺寸推断。拒绝 YCgCo、保留值和 YUV 像素配 RGB 矩阵等异常。YUVJ 使用全范围。可选 YUV 输出统一为限范围 YUV420P，源范围改变时重建对应转换缓存。

## 维护约束

1. `FfmpegVideoDecoder` 使用 Media3 微秒 PTS 和解码后重排的时间戳。按 [FFmpeg send/receive](https://ffmpeg.org/doxygen/6.0/group__lavc__encdec.html) 处理 EAGAIN，先取已有输出，再重发同一输入。流结束时发送空包并排空到 EOF，跳转时丢弃旧队列与在途帧。
2. 每个已交付输出独立持有 `AVFrame` 和转换缓存引用。两个目标格式分别使用 `SwsContext` 与互斥锁。帧可以晚于解码器释放，渲染、丢帧、清空和异常都要归还引用。
3. `FfmpegVideoSurface` 在播放线程复用 EGL 上下文、着色器和纹理，处理行步长、奇数尺寸、裁剪、色度位置和像素宽高比。每帧恢复原有 EGL 绑定。GPU 失败先释放 EGL，再切到 CPU 输出，换 Surface 后才重新尝试。窗口销毁或渲染器停用时释放资源。

## 测试与分发

连接匹配的 x86_64 模拟器后可运行独立原生测试。x86 构建关闭 dav1d 汇编优化，性能结论须在 ARM 电视复核。

```sh
NOVUM_FFMPEG_ABIS="armeabi-v7a arm64-v8a x86_64" bash ffmpeg-decoder/build.sh --native-only
./gradlew -p ffmpeg-decoder :decoder:connectedDebugAndroidTest -PnovumFfmpegAbis=x86_64 -PnovumFfmpegNativeTests=ON
```

重点验证 PTS、EOS、跳转、持帧跨解码器释放、色彩变化、正负行步长、EGL 失败和 Surface 重建。固定样片及生成参数见 [AV1](../ffmpeg-decoder/decoder/src/androidTest/assets/av1/README.md) 和[颜色矩阵](../ffmpeg-decoder/decoder/src/androidTest/assets/color-matrix/README.md)。正式 AAR 用默认双 ARM 配置并关闭原生测试库。主工程仍需执行[设备验证](tv-playback-validation.md)。

包装层保留 Apache-2.0 版权声明，FFmpeg 构建不启用 `--enable-gpl` 和 `--enable-nonfree`。分发时保留 [FFmpeg LGPL](../ffmpeg-decoder/LICENSE_FFMPEG_LGPLv2.1.txt) 与 [dav1d BSD-2-Clause](../ffmpeg-decoder/LICENSE_DAV1D_BSD2.txt)，提供与实际二进制对应的完整源码、构建脚本、固定输入与配置。Meson 是构建工具，附带 wheel 时保留其许可。更多要求见[第三方声明](third-party-notices.md)。
