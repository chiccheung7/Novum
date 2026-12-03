# FFmpeg 音视频解码扩展

[`ffmpeg-decoder/`](../ffmpeg-decoder/) 是独立的 Media3 扩展构建工程，产物为
`app/libs/media3-ffmpeg-decoder.aar`。主工程消费 AAR；修改 Java/JNI 后必须重建 AAR，
只修改独立工程源码不会改变已安装应用的解码能力。Media3 版本锁定为 `1.11.1`。

## 能力与输出边界

音频路径提供 `FfmpegAudioRenderer`，在平台无法解码 AC3、E-AC3、DTS/DTS-HD、TrueHD
等格式时本地输出 PCM。直通与 offload 仍由主工程的音频设置、实际输出链路和 AudioSink 决定。
构建也启用 AAC、MP3、FLAC、Opus、Vorbis 解码器；是否实际选择本扩展仍取决于 Media3 的
MIME 映射、renderer 能力声明与轨道选择，不能把“静态库里存在解码器”当作 UI 已支持所有格式。

视频扩展由 `ExperimentalFfmpegVideoRenderer`、`FfmpegVideoDecoder` 和
`ffmpeg_video_jni.cc` 构成，接收 Media3 已解复用的压缩样本，向原视频 Surface 输出。
它不替换 Media3 的网络、容器解析、轨道、字幕或音频时钟。默认保持硬解优先；本地视频软解
用于硬件不支持的 SDR 视频。FFmpeg 构建启用 H.264、HEVC、VP8、VP9、MPEG-2、MPEG-4、
MJPEG、VC-1、WMV3；具体可播放集合以视频 renderer 的 MIME/颜色能力检查为准。

- **SurfaceView 仍是视频输出。** `0.2.26-dev` 对 8-bit planar YUV420/422/444、
  对应 YUVJ 及 NV12/NV21 使用 EGL/GLES2 上传 YUV 纹理，由 shader 转换 SDR 矩阵和缩放。
  其余像素格式或 EGL 失败时经 swscale 转 RGBA8 后写入 ANativeWindow；同一 Surface
  一旦回退便保持 CPU 输出，避免反复争用 producer。纹理上传仍有拷贝，不属于 MediaCodec 零拷贝。
- **SDR 10-bit 与 HDR 不相同。** Hi10P 等 SDR 素材可以软件解码后降为 8-bit 显示；
  精度会降低，不能保证与 10-bit 硬件输出完全一致。
- **HDR、Dolby Vision、DRM 拒绝走 RGBA8 软件路径。** 当前未实现 HDR tone mapping、
  PQ/HLG 到 SDR 的转换、动态元数据传递或受保护 Surface。HDR/DV 保留硬件路径或使用
  其它内核/允许的服务器转码；不能因为 FFmpeg 能解压像素便声明正确显示 HDR。
  当前能力检查也拒绝 BT.2020 颜色标记和非零画面旋转，避免在未实现对应显示变换时误报支持。
- **CPU 与内存有实际限制。** 软件解码没有对低端盒子 4K、60fps 或高位深素材流畅性的保证。
  准备阶段应按已知分辨率控制策略，允许服务端转码时优先避免高分辨率 CPU 软解。
  有界输出队列也不能免除 FFmpeg 参考帧和 RGBA Surface 缓冲本身的内存成本。

原生解码、颜色和 Surface 输出需在真机验证；JVM fake codec 测试只能验证生命周期、
队列、EOS、seek 与所有权协议。完整的协商/内核恢复链见 [播放架构](playback-engines.md)。

## 帧时钟与资源所有权

视频压缩包携带 Media3 的微秒 PTS。JNI 将相同时间基写入 AVPacket/AVCodecContext，
使用解码后帧的 PTS（含重排）交回 Media3。`DecoderVideoRenderer` 对齐 ExoPlayer 播放时钟，
处理过早帧、迟到帧和丢帧；JNI 不另起一个独立计时播放循环，也不按帧号猜测呈现时间。
带 B 帧的素材不能假设“第 N 个输入包对应第 N 个输出帧”。

FFmpeg 的 send/receive 是状态机：发送返回 EAGAIN 时先收取现有输出，再重试同一个输入；
EOS 发送 NULL 后继续收帧，收到 EOF 才完成输出。seek/flush 必须清空旧队列并使旧一代的
在途输出失效，避免 seek 后显示上一位置的帧。每个已交付输出持有独立 AVFrame 引用，
显示、丢帧和 flush 都需要走释放路径，不能让输出借用下一次 receive 会改写的临时帧。

ANativeWindow 的像素 stride 不保证等于 width；输出转换需使用实际行步长，
并按输入 SDR 色彩矩阵和范围选择 swscale 参数。窗口销毁、lock/post 失败、decoder 异常与
主动退出都必须释放帧引用和 window 引用。

`0.2.25-dev` 将转换器改为每个 decoder 持有的引用计数缓存，YUV420P 与 RGBA 各用一个
`SwsContext` 和互斥锁。已交付帧同时保留缓存引用，因此 codec 释放后仍可安全呈现和释放旧帧。
`sws_getCachedContext` 按当前源/目标尺寸和像素格式复用或重建；颜色矩阵和范围每帧重新应用，
不把同分辨率当成颜色信息也相同。分开输出目标的锁允许接收线程处理 YUV 时呈现旧 RGBA 帧。
该改动减少转换器反复初始化，不消除 CPU 转换与 Surface 拷贝，也未增加 HDR、旋转或新 codec。

## EGL/YUV 输出与回退（0.2.26-dev）

`FfmpegVideoSurface` 在播放线程持有独立原生输出对象，跨 decoder 重建复用 EGL context、
shader 与纹理，不持有 codec 指针。GPU 对已交付 AVFrame 做同步上传后即可归还帧，仍由
Media3 决定何时呈现或丢帧。全/限范围、BT.601/709/FCC/SMPTE240M 与缺失矩阵的尺寸推断
逐帧应用；YUVJ 明确按全范围解释，CPU 缓存也使用相同语义，避免回退时黑白位跳变。
可选 YUV consumer 统一输出限范围 YUV420P：源/目标 range 在 `sws_init_context` 前配置，
源 range 改变时重建该目标的缓存，避免 FFmpeg 6 的 unscaled copy 快路径遗漏范围压缩；
RGBA 缓存仍逐帧更新颜色参数，无需因 range 改变重建。

GLES2 兼顾老电视：正/负 stride 与裁剪后的有效行需要打包时复用有界 scratch，不读取行尾
padding；奇数尺寸和 chroma siting 单独计算采样坐标。SAR 通过目标 buffer 尺寸在 GPU 缩放，
不要求 CPU 先拉伸成 RGBA。当前不增加旋转、高位深 GPU、HDR/DV 或新 codec 的能力声明。

每次呈现恢复调用线程原来的 EGL context、draw/read surface 与 client API。输出替换、清空、
切为 YUV consumer 或 renderer 禁用时立即销毁私有 EGL producer，释放 window 引用。
GPU 初始化/上传/swap 失败时先断开 EGL，再尝试原有 RGBA CPU 输出；该 window 后续帧保持
CPU 路径，新 Surface 才重新探测 GPU。CPU 本身失败则继续原有播放恢复链，不吞掉错误。

该实现降低常见 8-bit 帧的 CPU 颜色转换和 RGBA 写入工作量，但仍有软件解码、纹理上传、
必要的行打包和 GPU/Surface 缓冲；模拟器功能通过不能证明真实 ARM 电视的加速幅度。

## 固定源码与本地工具链

FFmpeg 源码固定为官方 [`ffmpeg-6.0.1.tar.xz`](https://ffmpeg.org/releases/ffmpeg-6.0.1.tar.xz)，
不再下载可变的 `release/6.0` 分支。归档 SHA-256：

```text
9b16b8731d78e596b4be0d720428ca42df642bb2d78342881ff7f5bc29fc9623
```

下载缓存为 `.gradle/novum-native/ffmpeg-6.0.1.tar.xz`，解压目录为
`ffmpeg-decoder/decoder/src/main/jni/ffmpeg-6.0.1/`；两者不入库。
检查官方发布归档后选用的是 `6.0.1`，不要将未核实的 `6.0.2` 写成当前构建来源。

需要 JDK 17、Android SDK、NDK `26.3.11579264`、CMake `3.22.1`，以及 Bash、make、
curl、tar、xz、sha256sum。Windows 使用 MSYS2；SDK/JDK 在 Bash 环境使用 `/d/...` 路径。
本机还安装了 NDK 28.2，但脚本默认仍与独立工程的 NDK 26.3 一致。

在仓库根执行，默认只构建 `armeabi-v7a` 与 `arm64-v8a`：

```sh
export ANDROID_HOME=/d/Novum-sdk
export JAVA_HOME=/d/Novum-toolchain/jdk-17.0.20.1+1
export PATH="$JAVA_HOME/bin:$PATH"
bash ffmpeg-decoder/build.sh
```

只准备静态库、暂不运行 Gradle：

```sh
ANDROID_HOME=/d/Novum-sdk NOVUM_NATIVE_JOBS=8 bash ffmpeg-decoder/build.sh --native-only
```

默认 Android API 为 `24`，变量名为 `ANDROID_API`，不能高于应用的 `minSdk`。
`NOVUM_NATIVE_JOBS` 控制 make 并行度，默认 8。`NDK_VERSION` 可显式指定另一个已安装版本，
但静态库和 AAR JNI 必须使用同一版本。

模拟器 ABI 仅在显式请求时构建：

```sh
NOVUM_FFMPEG_ABIS="armeabi-v7a arm64-v8a x86_64" bash ffmpeg-decoder/build.sh --native-only
./gradlew -p ffmpeg-decoder :decoder:assembleRelease -PnovumFfmpegAbis=armeabi-v7a,arm64-v8a,x86_64
```

不带模拟器参数的独立工程只打包两个 ARM ABI。App 的生产分包规则保持 ARM；
原生设备测试如需模拟器，还必须准备应用其它原生组件对应的 ABI。

## 缓存、链接与验证

脚本启用 swscale、swresample 与指定的音视频 decoders/parsers，生成每 ABI 的
`avcodec/avutil/swresample/swscale` 静态库及公共头。输出位于
`ffmpeg-6.0.1/android-libs/<ABI>/`；CMake 优先使用该 ABI 对应的 include 目录。

每 ABI 的 `.novum-build-fingerprint` 记录源码归档、configure、脚本、NDK、API、ABI 与
解码器配置的组合指纹。只有指纹相同且四个静态库均存在时才复用缓存；旧的
`ffmpeg/android-libs` 音频库不会被误认为已包含视频与 swscale。重跑脚本即可检查缓存，
无需手工删除整个目录。需要强制重编单 ABI 时只删除其 `.novum-build-fingerprint` 后重跑。

CMake 将两份 JNI 源码与四个静态库合入 `libffmpegJNI.so`，使用静态 C++ runtime，
并隐藏归档导出符号。JNI 只通过 Java/C 接口交换数据，避免向 VLC/MPV 传递 C++ 对象。
JNI 共享库链接显式使用 16 KB 最大页大小；仍需核对最终 APK 内 ELF 和 ZIP 对齐。

MPV 发行包内的 FFmpeg 是独立动态库。本轮实测其 `libavcodec.so` 导出版本为
`LIBAVCODEC_63`，本扩展固定 FFmpeg 6.0.1 的 libavcodec major 为 `60`。
不能用 MPV 的 av*.so 替换这里的静态库，也不能跨这两套 ABI 交换 AVFrame/AVCodecContext。
`jniLibs.pickFirsts` 只解决文件重名，不能使不同主版本 FFmpeg 的结构体 ABI 兼容。

静态库已就绪时，独立 AAR 构建与 JVM 验证命令为：

```sh
./gradlew -p ffmpeg-decoder :decoder:testDebugUnitTest :decoder:assembleRelease
```

转换缓存的原生回归需显式启用独立测试库，默认生产构建不包含它。准备 x86_64 静态库并连接
API 35 模拟器后，可执行：

```sh
./gradlew -p ffmpeg-decoder :decoder:connectedDebugAndroidTest -PnovumFfmpegAbis=x86_64 -PnovumFfmpegNativeTests=ON
```

`0.2.25-dev` 已通过 7 项 JVM 测试、6 项真实 libswscale 原生测试和 4 项 JNI 集成测试，
无跳过。覆盖两种输出目标独立复用、颜色矩阵/范围变化、尺寸/像素格式重配、旧帧跨 codec
释放、并发转换及失败后恢复；集成样例逐帧检查 RGBA/YUV，并验证 ExoPlayer renderer 输出。
这些是 Android 15 x86_64 模拟器上的正确性检查，不是 ARM 电视性能测试。

`0.2.26-dev` 在同一 API 35 x86_64 环境通过 18 项扩展 JVM 测试和 23 项原生/集成测试，
无失败或跳过：7 项转换缓存、10 项真实 EGL 输出、6 项真实 JNI/ExoPlayer 集成。
EGL 用例通过 ImageReader 读回像素，并强制断言实际走 EGL 路径；覆盖矩阵/范围、8 种布局、
正负 stride、奇数尺寸、SAR、色度 siting 渐变逐像素参考、外部 current context 恢复、
同 display 多 renderer 隔离和 EGL 断开后同 window 的 CPU 连续输出。
真实 AVC 帧另验证跨 flush/codec 释放的 GPU 输出、CPU producer 已连接后的持久回退及换
Surface 后重新使用 EGL。生产 ExoPlayer 反射 renderer 在真实 SurfaceView 上通过 PixelCopy
前后出绿、holder 销毁/重建、seek、时钟推进及释放；该生命周期用例允许内部兼容性回退，
不单凭它宣称所有 SurfaceView/ARM 驱动都能使用 GPU。模拟器的 SwiftShader 不代表 ARM 加速收益。

正式 AAR 必须重新按两个 ARM ABI、`novumFfmpegNativeTests=OFF` 构建；不得直接复制含模拟器
或测试库的调试产物。本轮双 ARM AAR 已检查不含测试库、生产 JNI 导出未变且 ELF LOAD 段
满足 16 KB 对齐。

更新 AAR 后再运行主工程测试、lint、两个 ARM APK 构建和真机验证。扩展自己的 fake codec
测试、主工程的恢复策略测试和真实样片测试各自证明不同能力，不能相互替代。

## 来源与许可

Java/JNI 原始包装层来自 AndroidX Media3；本项目的视频实现和构建修改保留对应版权头。
FFmpeg 构建未启用 `--enable-gpl`/`--enable-nonfree`，本轮 configure 检查两者均为 0。
单独 FFmpeg 扩展及其分发要求见 [上游来源](ffmpeg-upstream.md) 和
[LGPL 原件](../ffmpeg-decoder/LICENSE_FFMPEG_LGPLv2.1.txt)。
集成 MPV 的应用整体还包含其单独的许可义务，不能据此 FFmpeg 配置将整个 APK 描述为纯 LGPL。
详见 [第三方声明](third-party-notices.md)。
