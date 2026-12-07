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
MJPEG、VC-1、WMV3；`0.2.27-dev` 另接入固定 dav1d 的 AV1 软件解码。
具体可播放集合以实际 decoder probe 与视频 renderer 的 MIME/profile/颜色能力检查为准。

- **SurfaceView 仍是视频输出。** `0.2.26-dev` 对 8-bit planar YUV420/422/444、
  对应 YUVJ 及 NV12/NV21 使用 EGL/GLES2 上传 YUV 纹理，由 shader 转换 SDR 矩阵和缩放。
  其余像素格式或 EGL 失败时经 swscale 转 RGBA8 后写入 ANativeWindow；同一 Surface
  一旦回退便保持 CPU 输出，避免反复争用 producer。纹理上传仍有拷贝，不属于 MediaCodec 零拷贝。
- **SDR 10-bit 与 HDR 不相同。** Hi10P 等 SDR 素材可以软件解码后降为 8-bit 显示；
  精度会降低，不能保证与 10-bit 硬件输出完全一致。
- **HDR、Dolby Vision、DRM 拒绝走 RGBA8 软件路径。** 当前未实现 HDR tone mapping、
  PQ/HLG 到 SDR 的转换、动态元数据传递或受保护 Surface。HDR/DV 保留平台硬件路径；
  不能因为 FFmpeg 能解压像素便声明正确显示 HDR。客户端不请求服务器转码。
  当前能力检查也拒绝 BT.2020 颜色标记和非零画面旋转，避免在未实现对应显示变换时误报支持。
- **CPU 与内存有实际限制。** 软件解码没有对低端盒子 4K、60fps 或高位深素材流畅性的保证。
  仅在可识别的硬件解码故障后尝试本地软件解码；不通过服务器视频编码规避设备限制。
  有界输出队列也不能免除 FFmpeg 参考帧和 RGBA Surface 缓冲本身的内存成本。

原生解码、颜色和 Surface 输出需在真机验证；JVM fake codec 测试只能验证生命周期、
队列、EOS、seek 与所有权协议。完整的协商/内核恢复链见 [播放架构](playback-engines.md)。

## AV1 开发（0.2.27-dev）

AV1 使用 FFmpeg 的 `libdav1d` decoder，复用当前有界队列、重排 PTS、EOS 排空、seek flush
及独立 AVFrame 所有权，不增加第二套播放时钟。`video/av01` 的 MIME 映射必须同时通过
实际 native decoder probe；只加入格式字符串不代表旧 AAR 已具备 AV1 解码器。
默认仍优先硬解，只有现有软件兜底策略允许时才使用本扩展。

本阶段输出契约限定为 **Main/profile 0、4:2:0、8/10-bit SDR**：8-bit 可使用现有 EGL/YUV
输出，10-bit SDR 仍经 swscale 降为 RGBA8，不能据此声称高位深 GPU 输出。
HDR/PQ/HLG、BT.2020、Dolby Vision、12-bit、高 profile 和非 4:2:0 均不在本阶段声明范围。
原生层检查实际解码帧，并拒绝尚未实现的 YCgCo 等矩阵，避免缺失或不实的 codec string
绕过显示边界。
这不新增 Media3 demuxer，也不保证低端电视可实时软解 AV1 4K/高帧率。

该 AV1 阶段已通过 29 项扩展 JVM 测试（原 18 项及新增 11 项 AV1 能力门控），以及 API 35
x86_64 的 30 项真实原生/集成测试（原 23 项及新增 7 项 AV1），均无失败或跳过。
新增样片检查 8/10-bit 的逐帧输出、PTS/EOS、flush 和持帧跨 codec 释放；明确断言
8-bit 实际使用 EGL、10-bit 使用 RGBA CPU 输出。另对未在 Media3 Format 声明相应信息的
PQ、HLG、12-bit、High/4:4:4、YCgCo 样片验证原生拒绝，不把缺失 metadata 当作 SDR 保证。
真正 ExoPlayer 的 AV1/SurfaceView 用例通过 seek、holder 销毁/重建、PixelCopy 出图和释放。

双 ARM 生产 AAR 已重新构建；上述逐帧与播放器用例运行在模拟器，不代表已完成 ARM 电视
的实时性、功耗或长播验收。本开发能力不能反推到已发布的 `v0.2.26`；下文保留的此前版本
测试记录也不替代本轮 AV1 记录。

## 所有视频编码的逐帧矩阵检查（0.2.29-dev）

颜色矩阵检查现覆盖所有 FFmpeg 视频解码结果。显式的 YCgCo、保留值、未知值、派生矩阵，
以及 YUV 像素配 RGB 矩阵的矛盾标记均会被拒绝；只有未指定矩阵时才按画面尺寸推断。
真实 RGB 像素仍可走已有 CPU 转换。检查在输出分配、转换缓存更新及 Surface 写入前执行，
因此同一解码器中只改变矩阵、不改变分辨率，也不能沿用上一帧的转换配置。
这项变更防止错误颜色显示，没有新增 YCgCo、HDR 或 BT.2020 显示支持。

2026-12-06 独立工程重新运行 29 项 JVM 测试和 API 35 x86_64 的 34 项原生/集成测试，
均无失败或跳过。新增真实 AVC 用例在缺少容器 ColorInfo 的同一解码器中，先解码并回读
BT.709 绿色画面，再送入同尺寸 YCgCo SPS/PPS/IDR；Surface 与 YUV 两种输出都必须抛出
`Unsupported decoded video color matrix`。现有 AV1 拒绝用例保持通过，测试素材来源和
固定编码器见 `decoder/src/androidTest/assets/color-matrix/` 的 manifest 与生成脚本。

双 ARM 生产 AAR 已重建并接入主工程，SHA-256 为
`03bd78902071bad6ab037b1ee7631974847d1fd8ad184ea4575ab84c57125ab9`，
16,991,327 字节；Java 类与 consumer rules 未变，未包含测试 JNI 或 x86 库。
两个 ARM 库的 LOAD 段均按 16KB 对齐。模拟器结果不构成 ARM 电视的性能或长播结论。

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

AV1 的独立静态依赖固定为官方 `dav1d-1.5.5.tar.xz`：

```text
下载：https://download.videolan.org/pub/videolan/dav1d/1.5.5/dav1d-1.5.5.tar.xz
SHA-256：ca96b1d0ba3f01f55de7231d775892b64994ba061aaeeaaa4f662a390b3abf9e
上游标签对应 commit：6c7bee685677fd997a431302be4fea8ea4017606
```

`ffmpeg-decoder/build_dav1d.py` 以 Python 标准库下载并校验 dav1d 和 Meson，
不执行全局 `pip install`。Meson 固定 `1.12.1`，wheel SHA-256 为
`930bc7542cbd9f57009e182fd014eba48cf1a0180a7b9006d2d32d8f168d8b02`。
源码归档、Meson wheel/解包目录及 dav1d 源码/构建目录位于 `.gradle/novum-native/`。
各 ABI 的安装结果为 `ffmpeg-decoder/decoder/src/main/jni/dav1d-1.5.5/android-libs/<ABI>/`。
上述下载、构建和安装目录不入库；离线构建需要提前准备三份通过校验的
FFmpeg/dav1d/Meson 归档，不能只复制以前的四份 FFmpeg 静态库。

需要 JDK 17、Android SDK、NDK `26.3.11579264`、CMake `3.22.1`，以及 Bash、make、
curl、tar、xz、sha256sum、**Python 3.10+、Ninja 和 pkg-config**。
SDK CMake `3.22.1` 附带的 Ninja 可作为回退；MSYS2 的 pkg-config 可由 `pkgconf` 包提供。
Windows 使用 MSYS2；请确保 Bash 环境能够访问 Android SDK 和 JDK 17。

在仓库根执行，默认只构建 `armeabi-v7a` 与 `arm64-v8a`：

```sh
: "${ANDROID_HOME:?Set ANDROID_HOME to your Android SDK path}"
: "${JAVA_HOME:?Set JAVA_HOME to your JDK 17 path}"
export PATH="$JAVA_HOME/bin:$PATH"
# Windows/MSYS2 未在 PATH 提供 Python 时，将 PYTHON 设为已安装的 python.exe 路径。
bash ffmpeg-decoder/build.sh
```

只准备静态库、暂不运行 Gradle：

```sh
: "${ANDROID_HOME:?Set ANDROID_HOME to your Android SDK path}"
NOVUM_NATIVE_JOBS=8 bash ffmpeg-decoder/build.sh --native-only
```

Android API 固定为 `24`，变量名为 `ANDROID_API`；当前 dav1d 构建脚本拒绝其他值，
与本扩展的 `minSdk` 对齐。
`NOVUM_NATIVE_JOBS` 控制 make 并行度，默认 8。`NDK_VERSION` 可显式指定另一个已安装版本，
但静态库和 AAR JNI 必须使用同一版本。

模拟器 ABI 仅在显式请求时构建：

```sh
NOVUM_FFMPEG_ABIS="armeabi-v7a arm64-v8a x86_64" bash ffmpeg-decoder/build.sh --native-only
./gradlew -p ffmpeg-decoder :decoder:assembleRelease -PnovumFfmpegAbis=armeabi-v7a,arm64-v8a,x86_64
```

不带模拟器参数的独立工程只打包两个 ARM ABI。App 的生产分包规则保持 ARM；
原生设备测试如需模拟器，还必须准备应用其它原生组件对应的 ABI。
Dav1d 的 ARM/ARM64 构建启用上游汇编优化，测试用 x86/x86_64 显式关闭汇编；
不能用模拟器的解码速度推断 ARM 优化路径的吞吐量。

## 缓存、链接与验证

脚本启用 swscale、swresample 与指定的音视频 decoders/parsers，生成每 ABI 的
`avcodec/avutil/swresample/swscale` 静态库及公共头。输出位于
`ffmpeg-6.0.1/android-libs/<ABI>/`；CMake 优先使用该 ABI 对应的 include 目录。
Dav1d 先独立构建每 ABI 的 PIC 静态 `libdav1d.a`、公共头和 host-side `dav1d.pc`，
再通过隔离的 `PKG_CONFIG_LIBDIR` 配置 FFmpeg 的 `--enable-libdav1d`、`libdav1d` decoder
与 `av1` parser；不链接宿主机的同名库。

每 ABI 的 `.novum-build-fingerprint` 记录源码归档、configure、脚本、NDK、API、ABI 与
解码器配置的组合指纹。只有指纹相同且四个静态库均存在时才复用缓存；旧的
`ffmpeg/android-libs` 音频库不会被误认为已包含视频与 swscale。重跑脚本即可检查缓存，
无需手工删除整个目录。需要强制重编单 ABI 时只删除其 `.novum-build-fingerprint` 后重跑。

Dav1d 自身的 `.novum-build-fingerprint` 和 `.novum-build-manifest.json` 记录归档/Meson/
脚本/NDK/编译器/ABI/API/交叉配置及每个安装产物 SHA-256；缓存命中时重新核对产物。
FFmpeg 指纹同时纳入该 ABI 的 dav1d 指纹和静态库哈希，因此不能将旧的无 AV1 缓存当成新库。
这些检查针对固定下载输入和生成产物；若手动修改了解包源码，应显式清理相应源码/构建缓存
并记录本地补丁，不能继续将修改后的目录描述为未经修改的上游固定源码。

CMake 将 JNI、EGL 输出源码及 avcodec/avutil/swresample/swscale/dav1d 静态库合入
唯一的 `libffmpegJNI.so`，使用静态 C++ runtime，
并隐藏归档导出符号。JNI 只通过 Java/C 接口交换数据，不向其他内核传递 C++ 对象。
本开发分支不另外打包 `libdav1d.so`，也不向其它内核共享本扩展的 dav1d/FFmpeg 对象。
JNI 共享库链接显式使用 16 KB 最大页大小；仍需核对最终 APK 内 ELF 和 ZIP 对齐。

本扩展固定 FFmpeg 6.0.1，libavcodec major 为 `60`。
不能用其他内核的共享库替换这里的静态库，也不能跨不同 ABI 交换 AVFrame/AVCodecContext。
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
或测试库的调试产物。`0.2.26` 双 ARM AAR 已检查不含测试库、生产 JNI 导出未变且 ELF LOAD 段
满足 16 KB 对齐。

更新 AAR 后再运行主工程测试、lint、两个 ARM APK 构建和真机验证。扩展自己的 fake codec
测试、主工程的恢复策略测试和真实样片测试各自证明不同能力，不能相互替代。

## 来源与许可

Java/JNI 原始包装层来自 AndroidX Media3；本项目的视频实现和构建修改保留对应版权头。
FFmpeg 构建配置不启用 `--enable-gpl`/`--enable-nonfree`；`0.2.26` configure 检查两者均为 0。
单独 FFmpeg 扩展及其分发要求见 [上游来源](ffmpeg-upstream.md) 和
[LGPL 原件](../ffmpeg-decoder/LICENSE_FFMPEG_LGPLv2.1.txt)。
Dav1d 按实际归档 `COPYING` 保留 BSD-2-Clause 原件，见
[LICENSE_DAV1D_BSD2.txt](../ffmpeg-decoder/LICENSE_DAV1D_BSD2.txt)，同一文本也随 APK 的
`assets/licenses/DAV1D-BSD-2-Clause.txt` 分发。Meson 是 Apache-2.0 的构建工具，不链接进入 APK；
如在对应源包附其 wheel，应保留 wheel 内的许可。
后续含 AV1 的发行源包还需附固定 dav1d/Meson 归档、交叉构建脚本和对应配置，不能复用
`v0.2.26` 的无 AV1 FFmpeg 源包来代表新增依赖。
应用整体还包含其他组件各自的许可义务，不能据此 FFmpeg 配置将整个 APK 描述为纯 LGPL。
详见 [第三方声明](third-party-notices.md)。
