# 播放架构与多内核

## 模块边界

`core/player/IEmbyPlayerEngine` 负责内核所有权、音视频输出、字幕 Surface 和释放。
`PlayerEngineFactory` 为三套真实内核提供统一 Media3 `Player` 控制面；VLC/MPV 的
`SimpleBasePlayer` 桥接只复用控制协议，解复用与解码均由各自原生库完成。
`feature/player` 保留原有遥控器焦点、弹幕、轨道列表、倍速、绝对时间轴与进度上报。

- **Media3（默认）**：SurfaceView 视频硬解，沿用本地 FFmpeg 音频软解、
  `EXTENSION_RENDERER_MODE_ON`、PCM 延迟处理和 libass 独立字幕层；
  独立 AAR 已补充 FFmpeg 6.0.1 SDR 软件视频 renderer。
- **LibVLC**：固定 `org.videolan.android:libvlc-all:3.7.8`，优先硬解并允许本地软件回退，
  独立透明字幕 Surface 渲染内封/外挂字幕。Media3 本地解码失败时自动尝试一次 VLC。
- **MPV（手动选择）**：固定上游 mpv-android `2026-09-17` 的 JNI 接口与原生库，
  `mediacodec-copy` 硬解、原生 libass；默认 bilinear、无插帧和高负载 shader。
  “MPV 增强画质”仅开启较高质量缩放，不自动安装 Anime4K。

FFmpeg 视频路径已经替换上游占位实现：Media3 解复用后将压缩样本交给有界异步 decoder，
JNI 正确处理 send/receive、B 帧重排、EOS 排空与 seek flush；输出帧独立持有 AVFrame 引用，
由 `DecoderVideoRenderer` 使用原播放器时钟决定呈现/丢帧。每个 codec 的线程数限制为 1–4，
输入池 4 个、输出池 3 个，不能据此将 FFmpeg 内部参考帧或 Surface 缓冲排除在内存预算之外。

默认仍优先硬解。选中的是 clear SDR 视频轨、确属硬件视频 renderer 解码错误，且
`FfmpegVideoSupport` 对实际 Format 的能力探测成功时，会话允许一次偏好 FFmpeg 的重建重试；
失败后再进入 VLC 恢复链。超过 1080p 且允许转码时优先服务器恢复，纯本地模式可尝试本地解码，
但不承诺低端电视可实时软解 4K。协商层、单次 FFmpeg 重试和本地多内核恢复各有预算，避免回环。

软件视频经逐帧 swscale 转 RGBA8 并 CPU 拷贝到真实 SurfaceView 的 ANativeWindow，
不属于 MediaCodec 零拷贝。renderer 与原生接收端共同拒绝 DRM、HDR/DV、BT.2020 标记及
HDR/DV 帧元数据，不能把解压出像素等同于正确 HDR 显示。当前还拒绝非零画面旋转。
更完整的格式、构建和时钟边界见 [FFmpeg 扩展](ffmpeg.md)。

Media3 缓冲时间窗口为 30–90 秒，但以 heap、系统可用内存和低内存标志计算出的字节预算优先。
MPV 目前独立配置 32 MiB 前向缓存、8 MiB 回溯缓存；两者不是同一个统一缓存控制器。

## 转码策略与连续性

设置以 DataStore 持久化，全局设置及 OSD“播放”页均可修改。
旧 `prefer_direct=false` 迁移到智能模式；新安装默认本地直连。

| 模式 | 协商与失败行为 |
| --- | --- |
| 本地直连 | 宽容器/编码声明、明确禁用转码、空 TranscodingProfiles；禁止字幕烧录和转码 fallback |
| 智能转码 | 按硬件编码、HEVC Main10/HDR 能力与码率上限协商，允许转码 |
| 强制转码 | 禁用 DirectPlay/DirectStream、清空直连能力，使用服务端转码 |

智能/强制转码在协商失败、无流或转码流报错后，重新请求本地 profile，短提示并尝试本地内核。
会话保留降级后的有效策略，不修改用户全局偏好；鉴权失败与请求取消不会触发这种降级。
显式服务端字幕选择维持原有 READY 提交/失败回滚事务，不将选字幕失败误当服务器整体不可用。

内核重建前同时捕获实际 activePlan、全片位置和暂停意图；转码流 offset 仅扣减一次。
轨道恢复沿用原有稳定 id/标题/语言/声道匹配，不跨内核照搬原始 group 下标。
每次恢复沿既定预算向前推进，禁止“转码失败→直连失败→再转码”的无限循环。
记忆中的正数烧录字幕索引不会阻止本地模式起播，关闭字幕的语义仍被保留。

Android 11 及以上对视频 SurfaceView 调用 `Surface.setFrameRate()`；设置默认开启，
关闭时清除帧率提示。系统决定能否无缝匹配实际显示刷新率，不强制不受支持的显示模式。
单层 DV Profile 5 且设备不支持 Dolby Vision 时提示可能偏色，允许继续观看。

## 原生依赖、网络与产物

MPV 没有使用虚构的 Maven 坐标。`core/player` 的 `prepareMpvNative` 从固定官方
GitHub Release 资产下载两个 ARM APK，校验 SHA-256 后只提取 JNI 库到 `build/generated/mpv-jni`。
下载缓存位于 `.gradle/novum-native/mpv-2026-09-17`，不提交二进制。
离线构建必须事先具备完整且通过校验的缓存。

| ABI | 上游 APK SHA-256 |
| --- | --- |
| arm64-v8a | `0b0e0a534dd6b8d2b117f06952e0600064ad97702e48bff02543e3e32107803d` |
| armeabi-v7a | `30c63f5528530f56cdece5d6466c749976f01bdcd8c8e67ae76e70a54b7243aa` |

应用只输出两个 ARM APK：`app-arm64-v8a-debug.apk` 与 `app-armeabi-v7a-debug.apk`。
原生库开发测试可用 `-PnovumMpvIncludeEmulator=true` 准备 MPV x86_64 库；正式应用分包仍为 ARM。

所有原生媒体、外挂字幕和 HLS 子资源通过受控 loopback 代理，再进入既有 DataSource：
继承 Emby 鉴权、浏览器 UA、跨来源凭据剥离及明文来源授权。原生内核只拿到随机本地 URL，
不会直接持有 API Token。代理支持单段 Range，重写 HLS 子播放列表、分片、密钥和初始化段；
未实现的 DASH/Smooth manifest 会明确报错，不绕过鉴权链。

`jniLibs.pickFirsts` 解决重复文件的打包冲突。Media3 FFmpeg 静态合入 `libffmpegJNI.so`，
VLC 使用 `libvlc.so/libvlcjni.so`，MPV 的 FFmpeg 使用独立动态 av*.so。
实际共有的 `libc++_shared.so` 必须在目标设备验证联合加载；打包去重不能证明 C++ ABI 兼容。

## 目前的解码短板

| 场景 | 当前边界 | 实际应对 |
| --- | --- | --- |
| 老盒子的 4K/高帧率/10-bit 软件视频 | RGBA8 转换和 CPU 拷贝较重；限线程/队列不等于实时保证 | 硬解优先；Auto 优先服务器；本地失败再试 VLC，MPV 由用户选择 |
| HDR10、HLG、Dolby Vision 软件路径 | 当前 FFmpeg renderer 主动拒绝，未实现 HDR tone mapping/高位深输出 | 使用实际支持该格式的硬件链；DV5 不支持时提示偏色风险，不承诺换内核能纠色 |
| AV1 无硬解设备 | 新 FFmpeg 静态构建未启用 AV1/libdav1d，不能走本扩展的 AV1 软解 | 使用 VLC/MPV 本身实际具备的能力或服务器；是否流畅需按设备测量 |
| 冷门容器、原盘目录或交互菜单 | 软件 codec 不会补齐 Media3 demuxer，已集成 VLC 也不等于实现蓝光菜单导航 | 单文件/实际网络流交给 native 内核验证；目录、光盘菜单应单独设计媒体打开协议 |
| 没有颜色信息或音视频参数异常的文件 | 按解码帧及已有 metadata 处理，不能重建缺失的 HDR 元数据 | 保留可诊断的 codec/颜色信息，必要时尝试其它内核，避免全能力 profile 被误当作播放保证 |
| 低内存设备同时叠加重 ASS、弹幕、软件视频 | 解码参考帧、字幕图层、Surface 与缓存共同消耗内存 | 以联合峰值 RSS/heap 和掉帧数据调预算，不能只看 Java targetBufferBytes |

## 优先改善路径（尚未实现）

以下是后续开发路线，不能当作本轮已经开启的能力。

1. **先建立低端设备的性能与回退证据。** 在实际 ARMv7/ARM64 电视记录所选
   renderer/codec、视频像素格式与颜色参数、解码耗时、掉帧、起播时间、峰值 RSS 和恢复动作。
   固定 H.264 Hi10P、VC-1、MPEG-2 隔行、HEVC SDR10、4K 原盘、高负载 ASS 等样片。
   分别验收首播、连续 seek、内核切换、Home/恢复和长播；再据统计决定按编码/分辨率匹配的
   软解上限与设备降级策略。持久化判定应区分“硬件不支持”和“某片性能不足”，不能把一部影片
   播放慢写成全设备 HEVC 永久不可用。
2. **降低软件视频的转换开销。** 先测量 JNI 中逐帧新建 swscale context、颜色转换和
   Surface 写入的占比，再按宽高/像素格式/颜色矩阵缓存转换器，并明确输出帧与 renderer 的
   生命周期和线程所有权。随后独立实现向同一 SurfaceView 的 EGL/YUV 输出，减少 RGBA CPU
   拷贝；先覆盖 stride、SAR、矩阵、全/限范围、旋转和 Surface 重建，再与现有 RGBA 路径比较。
   在性能与兼容性证据完整之前保留可回退的 RGBA 路径。
3. **补 AV1 软件解码。** 固定 libdav1d 源码与校验值，提供 NDK/Meson 交叉编译配置，
   各 ABI 生成独立静态库；在 FFmpeg 构建启用 `libdav1d` 及对应 decoder，并将其加入 JNI 链接。
   同步 `FfmpegLibrary` 的 AV1 MIME 映射、真实 decoder probe、Profile/位深门控和回归样片。
   复用当前队列/PTS/EOS 协议，但仍以实测限制低端盒子的分辨率和线程数；硬解可用时不抢占硬解。
4. **最后单独做高位深和 HDR。** 在 EGL/GPU 输出路线稳定后，评估 10-bit/高精度纹理、
   线性光处理和可核验的 tone mapping，或引入独立验证的 libplacebo 管线。
   同时定义输出 Surface dataspace、显示能力协商、HDR→SDR 目标和色彩测试标准。
   PQ/HLG、HDR10 静态元数据与 Dolby Vision 不应混为一个开关；不能通过移除现在的拒绝条件
   或将 10-bit 简单截为 RGBA8 来宣布支持 HDR。

## MPV 与 FFmpeg 还能怎样扩展（提案）

MPV 目前使用 `vo=gpu`、`gpu-context=android`、`opengl-es=yes`、`mediacodec-copy`，
并关闭脚本自动加载、插帧和 shader。现有增强画质只切换缩放算法，未开启 `gpu-next`、
libplacebo tone mapping、Anime4K、去隔行或音频滤镜。

| 提案 | 在本项目的落地点与前置条件 |
| --- | --- |
| MPV `gpu-next` / libplacebo | 先核对固定 APK 是否包含所需输出驱动、Android GPU backend 和功能，再在独立诊断页试初始化；不具备时从固定上游源码重建 MPV。对 GPU/驱动建立实测白名单，验证颜色、Surface 切换、功耗和帧时序，失败立即退回现有 `vo=gpu` |
| 可信 shader / 超分 | 以随应用打包的有限 shader 资源和校验值构建白名单，提供分辨率/设备档位与关闭入口。通过 `MpvBackend` 的受控参数应用，禁止把用户输入原样变成任意 MPV 命令、远程 shader 或 Lua 脚本；不在低端设备默认开启 |
| 去隔行 | 增加明确的“自动/开/关”设置，读取素材与解码后的隔行标志，验证 MPV 输出链的实际去隔行实现与 25i/29.97i 等样片；评估是否使硬件链回落软件和是否倍增输出帧率，再决定按设备启用 |
| PCM 音频滤镜 | 增加有界的响度、夜间动态压缩或声道映射配置。启用前明确切到 PCM、关闭压缩源码透传，并测量延迟；在 OSD 正确显示输出路径，保留音画延迟和倍速恢复测试 |
| MPV 缓存与丢帧诊断 | 为桥接补充所需的标量/结构化 property 读取，展示硬件解码状态、缓存时长/字节、掉帧与 renderer 信息；前后向缓存按设备预算收敛。保持 loopback 代理/DataSource 鉴权出口，不让调优参数绕过网络授权 |
| FFmpeg 新 codec/滤镜 | 编码能力先落实为固定源码、每 ABI 构建和 MIME probe；滤镜则独立增加 libavfilter/依赖与受控配置。分别测量 CPU/内存和延迟，更新许可/来源及 EOS/seek 测试。codec、demuxer、滤镜和显示输出是不同能力，不能只打开一个 configure 选项便宣称整条链已兼容 |

MPV 的动态 FFmpeg 和独立 Media3 扩展是不同主版本，扩展时必须各用匹配的头文件与依赖。
不能靠 `pickFirst` 合并 AVFrame/AVCodecContext ABI。功能文档还应记录哪些开关仅为提案，
哪些已经进入设置、哪些通过真实设备验收。

相关主源：[MPV 手册源码](https://github.com/mpv-player/mpv/tree/master/DOCS/man)、
[dav1d 官方项目](https://code.videolan.org/videolan/dav1d)、
[FFmpeg 解码 API](https://ffmpeg.org/doxygen/6.0/group__lavc__encdec.html)。

## 验证

```powershell
.\gradlew.bat testDebugUnitTest :app:lintDebug :app:assembleDebug --max-workers=2 --console=plain
```

JVM/Robolectric 覆盖协商序列化、三策略/降级/鉴权/取消、设置迁移、焦点操作、
轨道/时间轴/暂停恢复、受控网络代理和内核控制桥接。
2026-12-03 的本机构建通过主工程 1206 项测试、独立 FFmpeg 队列/生命周期测试 7 项，
以及 Android 15 x86_64 模拟器上的 3 项真实 JNI 测试。模拟器现场编码 64×64 AVC，
验证解码帧数/PTS/EOS、flush 后重解、独立 AVFrame 跨 codec 释放后的 RGBA Surface 输出；
另外经 `DefaultRenderersFactory` 的真实反射选中 `NovumFfmpegVideoRenderer`，
由 ExoPlayer 时钟驱动输出非黑图像、上报首帧并完整到达 ENDED。
这只证明该样例的真实软件链路可工作，不等同于 ARM 性能、全编码覆盖或 4K 验收。
原生库的实际解码、HDR/DV 输出、ASS/PGS 实际画面、HDMI 透传、低端盒子 CPU/内存与长时间播放
仍需在两种 ABI 的真实设备验证；单测和 APK 构建不等同于这些实机结论。

新增上游代码和原生二进制的许可说明见 [第三方许可](third-party-notices.md)。
