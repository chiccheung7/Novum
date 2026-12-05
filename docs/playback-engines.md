# 播放架构与多内核

## 模块边界

`core/player/IEmbyPlayerEngine` 负责内核所有权、音视频输出、字幕控制和释放。
`PlayerEngineFactory` 为 Media3 与 MPV 提供统一 Media3 `Player` 控制面；MPV 的
`SimpleBasePlayer` 桥接只复用控制协议，解复用与解码由其原生库完成。
`feature/player` 保留原有遥控器焦点、弹幕、轨道列表、倍速、绝对时间轴与进度上报。

- **Media3（默认）**：SurfaceView 视频硬解，沿用本地 FFmpeg 音频软解、
  `EXTENSION_RENDERER_MODE_ON`、PCM 延迟处理和 libass 独立字幕层；
  独立 AAR 已补充 FFmpeg 6.0.1 SDR 软件视频 renderer。
- **MPV（手动选择）**：固定 mpvlibAndroid Fongmi `1.1.9` 的配套 JNI 桥接层与原生库，
  保留 `vo=gpu`、Android GLES 输出及原生 libass；默认 bilinear、无插帧和高负载 shader。
  “MPV 增强画质”仅开启较高质量缩放，不自动安装 Anime4K。

当前开发版移除 LibVLC 的实现、原生依赖及设置入口。持久化内核按名称读取，旧的
`LibVlc` 值安全回退为 Media3，并在下一次设置写入时保存为 Media3；其他偏好保持原值。
Media3 解码失败不会自动切到 MPV，用户仍可通过抽屉主动选择内核。

MPV 的有效 Auto 在 Android 8.0+ 按 `mediacodec,mediacodec-copy` 顺序尝试，API 24/25
使用 `mediacodec-copy`；显式 Copy 使用回拷，Software 使用软件解码。已有精确设备规则继续
保留：仅在型号 `tcl_mt5879_cn` 且板型 `tcl_mt5879_cn_db` 同时匹配、用户保存 Auto 时，
播放器将有效模式调整为 Copy，设置页仍保留 Auto；不扩大为全部 TCL 设备策略。
以上均在现有 GPU 输出链中，不能与 mpvRx 的 `vo=mediacodec_embed` Direct 输出混同。
Direct 尚未实现，本次升级不构成 MT9952、4K 或 HDR/DV 的电视验收结论。

FFmpeg 视频路径已经替换上游占位实现：Media3 解复用后将压缩样本交给有界异步 decoder，
JNI 正确处理 send/receive、B 帧重排、EOS 排空与 seek flush；输出帧独立持有 AVFrame 引用，
由 `DecoderVideoRenderer` 使用原播放器时钟决定呈现/丢帧。每个 codec 的线程数限制为 1–4，
输入池 4 个、输出池 3 个，不能据此将 FFmpeg 内部参考帧或 Surface 缓冲排除在内存预算之外。

默认仍优先硬解。选中的是 clear SDR 视频轨、确属硬件视频 renderer 解码错误，且
`FfmpegVideoSupport` 对实际 Format 的能力探测成功时，会话允许一次偏好 FFmpeg 的重建重试；
失败后按现有转码策略和标准失败弹层处理。超过 1080p 且允许转码时优先服务器恢复，纯本地模式可尝试本地解码，
但不承诺低端电视可实时软解 4K。协商层和单次 FFmpeg 重试各有预算，避免回环。

`0.2.26-dev` 对常见 8-bit YUV 软件帧增加 EGL/GLES2 输出，上传 YUV 纹理后由 GPU 做
SDR 矩阵转换与缩放；不支持的像素格式或 EGL 失败时保留 swscale/RGBA CPU 输出。
两种路径都使用原有 SurfaceView，不属于 MediaCodec 零拷贝。renderer 与原生接收端共同拒绝 DRM、HDR/DV、BT.2020 标记及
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

## 播放交互（0.2.25-dev）

控制栏恢复 `v0.2.20` 的紧凑图标样式：主播放键为 56 dp 圆钮，其余按钮沿用 20 dp 图标和
14 dp 内边距，倍速与比例显示图标及当前值，设置仅显示齿轮。快进/快退不显示步长文字，
无障碍标签仍使用当前步长；设置页面与播放抽屉继续共享持久化的步长偏好。

播放抽屉的内核设置打开单选列表，进入时定位到当前值；确认后应用所选内核，取消不修改设置，
关闭列表后将焦点归还内核设置行。内核切换仍沿用原有进度、暂停意图与轨道恢复流程。

## 运行时诊断（0.2.25-dev）

后续开发在已有播放抽屉的信息分区展示所选内核、实际解码器、硬件/软件解码状态、
掉帧与缓存数据。`EngineRuntimeStats` 只接受有界的标识和标量，未获得的值保持 `null`，
界面显示“未知”；实际测到的零值才显示为零。该结构不保存媒体 URL、鉴权、标题或原始日志。

- **Media3** 从实际解码器初始化事件和 `DecoderCounters` 取得数据；只有明确的解码器分类
  才显示硬解/软解，不能因配置“优先硬解”就把未知厂商解码器标成硬解。
- **MPV** 读取实际 `hwdec-current`、编码、输出丢帧、decoder 丢帧和缓存时长；
  两种丢帧计数口径分别展示，不相加，也不将配置的 `mediacodec-copy` 当成实际使用状态。

原生诊断复用现有快照和 500 ms 采样上限，重复读取界面状态不另加 JNI 轮询；换片、停止、
释放后清除旧数据。此阶段尚未建立 ARM 电视的解码耗时、峰值 RSS、起播和恢复日志样本库，
也没有据单个慢片把整个设备的某种编码永久禁用。

## 原生依赖、网络与产物

`core/player` 的 `prepareMpvNative` 从
[mpvlibAndroid v1.1.9 Release](https://github.com/Riteshp2001/mpvlibAndroid/releases/tag/v1.1.9)
下载固定 Fongmi AAR，校验 SHA-256 后提取同版本的整套 JNI 库。没有将整个 AAR 加入
Java 依赖；`is.xyz.mpv` 桥接源码单独适配，以避免与 AAR 中的同名 bridge 类重复。

| 项目 | 固定值 |
| --- | --- |
| 产物 | `mpvlib-fongmi-1.1.9.aar` |
| SHA-256 | `53d7a08481576b9796f9b99bbd98da157eed2b8d31aedce80b14ac24113302f2` |
| producer / 桥接源码 | `7f733aa5ab7cfae6d91ff5f91378f47d3aad6c4e` |
| 生成目录 | `core/player/build/generated/mpv-fongmi-1.1.9-jni` |
| 下载缓存 | `.gradle/novum-native/mpvlib-fongmi-1.1.9` |

每 ABI 一起提取 `libffmpeg.so`、`libmpv.so`、`libplayer.so` 和 `libc++_shared.so`，
不混用旧 mpv-android 的 `libav*`、旧 `libplayer` 或其他版本的 C++ runtime。
原生产物和下载缓存不提交；离线构建必须事先具备完整且通过校验的缓存。

应用只输出两个 ARM APK：`app-arm64-v8a-debug.apk` 与 `app-armeabi-v7a-debug.apk`。
原生库开发测试可用 `-PnovumMpvIncludeEmulator=true` 准备 MPV x86_64 库；正式应用分包仍为 ARM。

所有原生媒体、外挂字幕和 HLS 子资源通过受控 loopback 代理，再进入既有 DataSource：
继承 Emby 鉴权、浏览器 UA、跨来源凭据剥离及明文来源授权。原生内核只拿到随机本地 URL，
不会直接持有 API Token。代理支持单段 Range，重写 HLS 子播放列表、分片、密钥和初始化段；
未实现的 DASH/Smooth manifest 会明确报错，不绕过鉴权链。

Media3 FFmpeg 静态合入独立 `libffmpegJNI.so`，本次 MPV 则使用配套 `libffmpeg.so`。
共享 C++ runtime 的唯一来源为 MPV cohort：经过原始 AAR SHA-256 限定的 transform
仅移除 `ass-kt:0.5.1` 自带的四个 `libc++_shared.so`，保留其字幕 JNI、class 和资源。
旧 runtime 缺少新 MPV 所需符号，不能通过 `pickFirst` 任意选取。这个明确所有权的打包策略
仍需配合实际双 ARM 装载、MPV/Media3/libass 联合运行与 Release R8 验证；静态检查不能代替它们。

新产物的实际版本、许可与未完成的 Direct 路线见 [mpvRx 集成记录](mpvrx-integration.md)。

## 目前的解码短板

`0.2.27-dev` 新增固定 dav1d 1.5.5 的 AV1 软件路径，私有静态链接到独立 FFmpeg JNI，
通过实际 decoder probe 和格式门控接入现有软件重试预算。当前支持 Main/profile 0、
4:2:0、8/10-bit SDR；8-bit 可走 EGL/YUV，10-bit 仍降为 RGBA8。HDR/PQ/HLG、BT.2020、
12-bit、High/Professional、非 4:2:0 及未实现的 YCgCo 等矩阵继续拒绝，原生层同时核验
实际解码帧。硬解优先、受控网络出口与其它内核恢复顺序不变。

| 场景 | 当前边界 | 实际应对 |
| --- | --- | --- |
| 老盒子的 4K/高帧率/10-bit 软件视频 | 8-bit YUV 可走 GPU 输出，10-bit/RGB 等仍用 RGBA8 回退；限线程/队列不等于实时保证 | 硬解优先；Auto 优先服务器；MPV 由用户选择 |
| HDR10、HLG、Dolby Vision 软件路径 | 当前 FFmpeg renderer 主动拒绝，未实现 HDR tone mapping/高位深输出 | 使用实际支持该格式的硬件链；DV5 不支持时提示偏色风险，不承诺换内核能纠色 |
| AV1 无硬解设备 | 开发分支已接入 dav1d Main 4:2:0 8/10-bit SDR；HDR/12-bit/高 profile 不在此路径范围 | 按实际 probe 与现有策略使用本地软解或其它内核/服务器；4K/高帧率仍需按设备测量 |
| 冷门容器、原盘目录或交互菜单 | 软件 codec 不会补齐 Media3 demuxer，MPV 也不等于实现蓝光菜单导航 | 单文件/实际网络流交给 native 内核验证；目录、光盘菜单应单独设计媒体打开协议 |
| 没有颜色信息或音视频参数异常的文件 | 按解码帧及已有 metadata 处理，不能重建缺失的 HDR 元数据 | 保留可诊断的 codec/颜色信息，必要时尝试其它内核，避免全能力 profile 被误当作播放保证 |
| 低内存设备同时叠加重 ASS、弹幕、软件视频 | 解码参考帧、字幕图层、Surface 与缓存共同消耗内存 | 以联合峰值 RSS/heap 和掉帧数据调预算，不能只看 Java targetBufferBytes |

## 改善进度与后续路线

`0.2.25-dev` 接入上述真实诊断并复用转换器；`0.2.26-dev` 继续加入 8-bit SDR EGL/YUV
输出与 CPU 回退；`0.2.27-dev` 加入受限输出范围的 AV1/dav1d，并完成对应模拟器回归。
以下仍包含尚未完成的 ARM 性能采集、高位深 GPU/HDR 及其他格式路线。

1. **先建立低端设备的性能与回退证据。** 在实际 ARMv7/ARM64 电视记录所选
   renderer/codec、视频像素格式与颜色参数、解码耗时、掉帧、起播时间、峰值 RSS 和恢复动作。
   固定 H.264 Hi10P、VC-1、MPEG-2 隔行、HEVC SDR10、4K 原盘、高负载 ASS 等样片。
   分别验收首播、连续 seek、内核切换、Home/恢复和长播；再据统计决定按编码/分辨率匹配的
   软解上限与设备降级策略。持久化判定应区分“硬件不支持”和“某片性能不足”，不能把一部影片
   播放慢写成全设备 HEVC 永久不可用。
2. **继续降低软件视频的转换开销。** 已实现独立 EGL/YUV 输出，覆盖 8-bit planar
   YUV420/422/444、YUVJ、NV12/NV21；逐帧处理矩阵、全/限范围、chroma siting、stride 和 SAR。
   输出对象由播放线程持有并恢复外部 EGL 绑定，Surface 替换/清空/禁用时及时断开 producer；
   GPU 失败后同 window 保持 RGBA CPU 回退，新 Surface 可重新探测。高位深/RGB 仍使用原有
   引用计数 swscale 缓存。当前没有 ARM 性能对比证据，也未加入旋转、高精度或 HDR 输出；
   这些能力需独立实现与验收，不能因增加 shader 就取消现有格式门控。
3. **AV1 已接入，继续按实机收敛。** 固定 dav1d 1.5.5、Meson 1.12.1 及各自归档校验值，
   每 ABI 交叉构建 PIC 静态库，FFmpeg 启用 `libdav1d` decoder/AV1 parser 后私有合入 JNI。
   MIME 映射、真实 probe、Main/位深/色度门控以及缺失 metadata 时的实际帧拒绝已有回归覆盖，
   复用现有队列、PTS、EOS、flush 与 Surface 生命周期。下一步仍需在 ARMv7/ARM64 电视按
   分辨率/帧率记录吞吐、峰值内存与掉帧，再收敛性能策略；硬解可用时不抢占硬解。
4. **最后单独做高位深和 HDR。** 在 EGL/GPU 输出路线稳定后，评估 10-bit/高精度纹理、
   线性光处理和可核验的 tone mapping，或引入独立验证的 libplacebo 管线。
   同时定义输出 Surface dataspace、显示能力协商、HDR→SDR 目标和色彩测试标准。
   PQ/HLG、HDR10 静态元数据与 Dolby Vision 不应混为一个开关；不能通过移除现在的拒绝条件
   或将 10-bit 简单截为 RGBA8 来宣布支持 HDR。

## MPV 与 FFmpeg 还能怎样扩展（提案）

MPV 目前使用 `vo=gpu`、`gpu-context=android`、`opengl-es=yes`，硬解按上述有效模式选择，
并关闭脚本自动加载、插帧和 shader。现有增强画质只切换缩放算法，未开启 `gpu-next`、
libplacebo tone mapping、Anime4K、去隔行或音频滤镜。

| 提案 | 在本项目的落地点与前置条件 |
| --- | --- |
| MPV `gpu-next` / libplacebo | 先核对固定 AAR 是否包含所需输出驱动、Android GPU backend 和功能，再在独立诊断页试初始化；不具备时从固定上游源码重建 MPV。对 GPU/驱动建立实测白名单，验证颜色、Surface 切换、功耗和帧时序，失败立即退回现有 `vo=gpu` |
| MPV Direct / `mediacodec_embed` | 尚未实现。需要独立处理硬件直出与 OSD/字幕 Surface、生命周期、画面比例、缩放限制和不支持素材的受控恢复，再用相同电视与片源对照 GPU 路径；仅更新 native 不会自动启用 Direct |
| 可信 shader / 超分 | 以随应用打包的有限 shader 资源和校验值构建白名单，提供分辨率/设备档位与关闭入口。通过 `MpvBackend` 的受控参数应用，禁止把用户输入原样变成任意 MPV 命令、远程 shader 或 Lua 脚本；不在低端设备默认开启 |
| 去隔行 | 增加明确的“自动/开/关”设置，读取素材与解码后的隔行标志，验证 MPV 输出链的实际去隔行实现与 25i/29.97i 等样片；评估是否使硬件链回落软件和是否倍增输出帧率，再决定按设备启用 |
| PCM 音频滤镜 | 增加有界的响度、夜间动态压缩或声道映射配置。启用前明确切到 PCM、关闭压缩源码透传，并测量延迟；在 OSD 正确显示输出路径，保留音画延迟和倍速恢复测试 |
| MPV 诊断继续扩展 | 当前开发已接入实际硬件状态、缓存时长及两种丢帧计数；缓存字节、renderer 细节和按设备收敛的前后向预算仍待补。保持 loopback 代理/DataSource 鉴权出口，不让调优参数绕过网络授权 |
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
2026-12-03 的 `v0.2.24` 发布构建通过主工程 1206 项测试、独立 FFmpeg 队列/生命周期测试 7 项，
以及 Android 15 x86_64 模拟器上的 3 项真实 JNI 测试。模拟器现场编码 64×64 AVC，
验证解码帧数/PTS/EOS、flush 后重解、独立 AVFrame 跨 codec 释放后的 RGBA Surface 输出；
另外经 `DefaultRenderersFactory` 的真实反射选中 `NovumFfmpegVideoRenderer`，
由 ExoPlayer 时钟驱动输出非黑图像、上报首帧并完整到达 ENDED。
这只证明该样例的真实软件链路可工作，不等同于 ARM 性能、全编码覆盖或 4K 验收。

FFmpeg 的新增 6 项原生缓存测试和 4 项 JNI 集成测试见 [扩展验证](ffmpeg.md#缓存链接与验证)。
该开发版本的主工程干净回归通过 1255 项 JVM/Robolectric 测试（160 个测试套件），无失败、
错误或跳过。该历史版本的组件与验证结果不代表当前开发版仍包含相同播放内核。
同轮干净构建的 Release Lint 零错误，R8/资源压缩与双 ARM 签名 APK 构建通过。
两个开发 APK 均为 `0.2.25-dev / 29`、不可调试，沿用正式签名并通过 ZIP 16 KB 对齐检查；
打包后的 FFmpeg JNI 与双 ARM AAR 经同等 strip 后字节一致，FFmpeg ELF LOAD 段满足 16 KB 对齐。

`0.2.26-dev / 30` 的新增 EGL 输出、颜色范围和资源隔离回归已通过扩展 18 项 JVM 与
23 项 API 35 x86_64 原生/集成测试；包括真实 SurfaceView 的 ExoPlayer 出图、销毁/重建和
seek，及单独强制 EGL 模式的 ImageReader 像素检查。完整验证口径见 [扩展验证](ffmpeg.md#缓存链接与验证)。

`0.2.27-dev` 已通过扩展 29 项 JVM 与 30 项 API 35 x86_64 原生/集成测试，均无失败或跳过。
新增 11 项 AV1 门控与 7 项真实 AV1 用例覆盖 8/10-bit 输出、PTS/EOS、flush、持帧跨释放、
8-bit EGL/10-bit CPU 路径，以及无对应 Format metadata 时对 PQ/HLG、12-bit、High/4:4:4、
YCgCo 的原生拒绝。AV1 ExoPlayer 用例使用真实 SurfaceView，验证 seek、销毁/重建与
PixelCopy 出图。双 ARM 生产 AAR 已重建；模拟器的功能结果不是 ARM 电视性能或长播结论。
该开发版本为 `0.2.27-dev / 32`，主工程增量回归通过 1255 项 JVM/Robolectric 测试
（160 个套件），无失败、错误或跳过；Release Lint 零错误，R8/资源压缩及双 ARM Release APK
构建成功。这里的增量构建与此前 `v0.2.26` 的干净发行构建是两次独立记录。

原生库的实际解码、HDR/DV 输出、ASS/PGS 实际画面、HDMI 透传、低端盒子 CPU/内存与长时间播放
仍需在两种 ABI 的真实设备验证；单测和 APK 构建不等同于这些实机结论。

新增上游代码和原生二进制的许可说明见 [第三方许可](third-party-notices.md)。
