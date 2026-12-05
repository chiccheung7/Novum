# mpvRx 参考与 MPV 原生依赖升级

本记录针对 2026-12-05 的开发分支适配。目标是更新 MPV 依赖基础，并为电视性能对照准备
可复核的版本和调用边界；尚未证明性能提升，也未将该适配标为正式 Release 或电视验收通过。
现有 Media3 默认、MPV 手动选择、受控网络出口和 MPV 默认 GPU 输出继续保留；本轮新增的
生产 Direct 路径为显式实验选项，实现与待验收范围见下文。

## 参考范围与固定来源

参考项目为 [Riteshp2001/mpvRx](https://github.com/Riteshp2001/mpvRx)，本地审查快照固定到
[`a877dd40bdcdc247e3f917aa2050c79257817f38`](https://github.com/Riteshp2001/mpvRx/tree/a877dd40bdcdc247e3f917aa2050c79257817f38)。
该快照按构建 variant 引入 mpvlibAndroid `1.1.9`，存在 standard、no-Vulkan 和 Fongmi
变体。Novum 选择下列 Fongmi 产物并适配其桥接层；没有复制 mpvRx 的应用 UI 或将其全部
能力自动视为本项目能力，也没有运行上游构建脚本。

| 项目 | 固定身份 |
| --- | --- |
| native AAR | [`mpvlib-fongmi-1.1.9.aar`](https://github.com/Riteshp2001/mpvlibAndroid/releases/download/v1.1.9/mpvlib-fongmi-1.1.9.aar) |
| 字节数 | `209109855` |
| SHA-256 | `53d7a08481576b9796f9b99bbd98da157eed2b8d31aedce80b14ac24113302f2` |
| Fongmi producer / 桥接源码 | [`7f733aa5ab7cfae6d91ff5f91378f47d3aad6c4e`](https://github.com/Riteshp2001/mpvlibAndroid/tree/7f733aa5ab7cfae6d91ff5f91378f47d3aad6c4e) |
| 对照用 standard tag producer | `416321cf2ac73e6be98c8d2bc61823333f062894`；不是本次选用的 producer |

Fongmi asset 与标准 `v1.1.9` tag 并非同一 producer，二者 JNI descriptor 和 FFmpeg
布局也有差异；不能用标准 tag、同版本号或 README 的“latest”替代实际二进制身份。

## 实际编译版本与平台门槛

静态提取的 AAR `Utils.VERSIONS` 及构建资料记录如下；这些是该固定产物的版本元数据，
不是从上游最新发布推定出的版本，也不提供完整 native resolved commit 清单。

| 组件 | 固定 Fongmi AAR 的标识 |
| --- | --- |
| mpv | `0.42.0-dev-gc81f7df04-dirty` |
| mpv client API | `2.7` |
| FFmpeg / libavcodec | `9.1-fongmi` / `63.24.100` |
| libplacebo API | `7.403.0` |
| libass / dav1d | `0.17.5` / `1.5.5` |
| Android NDK | `r30` |

`buildDate` 字段含非打印转义字节，不能将其解释为可读构建日期，也不能误写成 libplacebo
版本损坏。版本中的 `dirty` 按产物原值保留，不据此臆造缺失补丁。

AAR manifest 的 minSdk 为 24、minCompileSdk 为 36；桥接 class major 为 61 / Java 17。
AAR 含 `armeabi-v7a`、`arm64-v8a`、`x86`、`x86_64`，生产应用仍只输出两个 ARM 分包。
`-PnovumMpvIncludeEmulator=true` 只增加开发测试用 x86_64 MPV 库，不扩展生产分包范围。

ELF 审查中，arm64-v8a/x86_64 的所有 PT_LOAD 对齐为 `0x4000`；armv7/x86 的
`libplayer.so` 和 `libc++_shared.so` 为 `0x1000`，其余为 `0x4000`。
DT_NEEDED 名称可在同 ABI 的库组或 Android 系统库名称集合内闭合。
这些结果不替代 APK ZIP 对齐、跨库符号解析或设备加载测试。`libmpv.so` 仍直接依赖
`libvulkan.so`，使用 GLES 渲染不表示该 AAR 没有 Vulkan loader 依赖。

## 配套替换与共享库所有权

`core/player/build.gradle.kts` 的 `prepareMpvNative` 验证固定 AAR 后，只提取同 ABI 的
`libffmpeg.so`、`libmpv.so`、`libplayer.so`、`libc++_shared.so` 四库。生成目录改为
`core/player/build/generated/mpv-fongmi-1.1.9-jni`，缓存位于
`.gradle/novum-native/mpvlib-fongmi-1.1.9`；二进制和下载缓存不入库。
旧 mpv-android `2026-09-17` 的 native provider 已替换，禁止混装旧 `libav*` 或旧 `libplayer`。

没有直接把整个 AAR 作为 Java 依赖加入：它仍使用 `is.xyz.mpv` 包名，会与已有桥接类重名。
本地 `MPVLib.kt` / `MPVNode.kt` 与上述 producer 配套适配，涉及 `destroyNative():Int`、
`MPVNode` 事件/属性回调、返回 `Int` 的 setter/observe 接口及 JNI keep rules。
单换 `.so` 并不能使旧桥接接口兼容。

共享 C++ runtime 由这套 MPV cohort 唯一提供。原始 `ass-kt:0.5.1` AAR 固定 SHA-256 为
`1051212faf98ef956e06992b002d43cfdc81b6c60dcd32662e8d3ff52d584d65`；构建 transform
只接受该原始哈希并核验四个 ABI 的 runtime 清单，仅去除其旧 `libc++_shared.so`。
字幕 Kotlin/class、JNI 与其他资源保留，不通过任意 `pickFirst` 选择 C++ runtime。
旧 ass-kt runtime 缺少新 MPV 所需符号；改用唯一所有者解决来源歧义，但不等于新 runtime
已经通过 Media3、libass、MPV 的联合设备兼容验收。独立 Media3 FFmpeg 扩展仍使用自己的
`libffmpegJNI.so`，不能与 MPV FFmpeg 互换头文件或跨主版本复用 AVFrame。

## GPU、硬解模式与 Direct 的区别

MPV 的默认 GPU 路径保持 `profile=fast`、`vo=gpu`、`gpu-context=android`、`opengl-es=yes`。
一般设备的有效 Auto 在 API 26+ 使用 `mediacodec,mediacodec-copy`，API 24/25 使用
`mediacodec-copy`；Copy 和 Software 分别使用 `mediacodec-copy`、`no`。
仅型号 `tcl_mt5879_cn` 与板型 `tcl_mt5879_cn_db` 同时匹配、用户保存 Auto 时，
`MpvDeviceCompatibility` 将实际传入的模式设为 Copy，保留用户设置中的 Auto。
这项已有精确兼容规则在本次 native 升级中保留，不推广为所有 TCL 设备规则。

上述 `mediacodec` 硬解仍经 MPV GPU 输出，不是 mpvRx 可选的
`vo=mediacodec_embed` Direct 直出。**本轮开发分支已接入生产 Direct 路径与切换入口，
但尚未记录这条生产路径的电视验收通过结果；既有独立 harness 结果仍单独计量。**
Fongmi 桥的独立 OSD Surface 用于本次 Direct 接入；Stream、PCM capture、异步命令提交等
其他接口不能据此视为已启用。现有命令调用仍为同步接口，由共享 worker 串行执行；未来异步
适配必须同时处理提交返回值、reply/end-file、失败恢复和代次隔离，不能将接口存在等同延迟优化。

## 生产 Direct 的实现与边界（本轮开发状态）

应用设置与播放抽屉共用持久化的 `AppSettings.mpvVideoOutput`：`Gpu` 为默认，
`DirectExperimental` 显示为“Direct 直出（实验）”。用户明确确认后才修改输出值；只移动
选项焦点不切换。该值传入 `PlayerEngineOptions` 并参与播放器实例的重建 key，切换通过现有
播放连续性逻辑保留位置与播放意图。没有引入第二套只在抽屉或只在测试中生效的输出设置，
也没有改变应用默认 Media3、GPU Auto 或精确 TCL Copy 兼容规则。

生产链路为 `PlayerEngineFactory → NativePlayerEngine → MpvBackend/SerialNativeBackend`，
画面宿主为 `DirectRenderingView`：视频使用硬件 `SurfaceView`，原生字幕使用独立透明
`TextureView`/OSD Surface，应用控件与弹幕继续位于现有界面层。UI 与 View 回调只提交目标、
尺寸和播放意图，或读取缓存快照；构造、选项、绑定、属性读取、命令与销毁均经过同一个
进程级 MPV JNI worker，主线程与原生事件回调不直接执行同步 JNI，也不等待 worker。

`NativePlayerEngine` 保留 backend 创建前收到的目标与缩放设置。`DirectTargetGate` 按
generation 管理双目标：视频/OSD Surface 均有效、全视口尺寸已知后才绑定，再有界探测
64 位 `wid` 与 `android-osd-wid`；两者都有效后才激活 `vo=mediacodec_embed` 并加载媒体。
Direct 要求 `hwdec=mediacodec`，不静默把 GPU、Copy 或软件输出作为 Direct 成功。
首次缺目标或绑定后缺窗口 ID 会给出可恢复错误；正常后台销毁后的缺目标等待与首次起播
分开处理，恢复前台后重新执行双 ID 就绪检查。待加载媒体、暂停意图与 seek 位置由 worker
状态保留，主动 stop/rebind 的 end-file 不当作解码失败。

Surface 销毁、替换和退出通过代次退役：worker 先停用旧 VO 并解绑视频与 OSD，再发
retire acknowledgment。UI 持有的 OSD lease 只有在 TextureView 已交还 texture、且确认覆盖
最后一次提交的 generation 后才释放 `Surface`/`SurfaceTexture`；旧代确认不能释放新代仍在
复用的 OSD。队列取消、失败或 release 不得遗失所有权确认，native 解绑失败时也不提前把
所有权交回 UI。新一代绑定与旧一代清理沿用同一个 worker 顺序，不额外启动 JNI 线程绕过阻塞。

画面布局使用缓存的 `android-video-rect`，只应用匹配当前 generation 与全视口尺寸的有效
矩形；Fit、Crop、Stretch 由 Direct 的原生比例属性控制，裁剪允许合法负偏移。字幕 OSD 始终
覆盖完整视口，视频矩形尺寸不反向冒充视口尺寸。帧率提示仍施加于视频 Surface。

Direct 不执行 GPU Lanczos/Mitchell 画质增强，也不应用 GPU 的 Auto/Copy/Software 路径偏好；
两处设置界面都明确提示并隐藏不适用控件，原有值仍保存，切回 GPU 后继续生效。Direct 的
设备/编解码兼容性、复杂字幕与 HDR/DV 行为仍须实测，不能仅凭换 `vo` 名称、读取到硬解
属性或本地低复杂度画面通过就宣称起播、吞吐、掉帧、音画同步或峰值内存改善。

## 许可与发布材料边界

固定 producer 根 LICENSE 为 MIT，原文保留在
[`licenses/mpvlibAndroid-MIT.txt`](licenses/mpvlibAndroid-MIT.txt)。该许可用于导入的桥接源码，
不覆盖整套 native bundle：producer 的 FFmpeg recipe 启用 `gpl` 和 `version3`，原生依赖
仍须分别遵守其许可。自有 Apache-2.0 源文件不因桥接许可而改许可；组合 APK 也不能据此
称为纯 Apache-2.0 或整包 MIT。

该 AAR 未附独立 LICENSE/NOTICE/provenance 文件，也未给出 CI 解析移动分支后的完整
依赖 SHA receipt。固定 producer 与 AAR 哈希只锁定已审查输入；正式分发前还需收齐对应
mpv/FFmpeg/libplacebo 等依赖源码、补丁、构建配置与许可文本，核实额外 AV3A/AVS3 输入。
本次未宣称完整依赖或许可闭包已核实，详见 [第三方声明](third-party-notices.md)。

## 验证口径

本说明依据 ignored 的 `.gradle/mpvrx-reference/native-1.1.9-audit/` 内
`NATIVE-CANDIDATE-REVIEW.md`、`native-candidate-review.json` 及其 artifact/JNI/ELF
静态报告；该本机审查目录不是提交给用户的对应源包，也不应成为公共构建的必需输入。
候选审查没有运行 Gradle、上游构建脚本、原生初始化或电视测试，不能作为运行验收。

集成回归应核验双 ARM 打包与 loader、Release R8/JNI 反射、真实视频/字幕 PixelCopy、
暂停/seek/轨道、Surface 重建、换内核和退出释放，并确认受保护媒体仍经现有 loopback
代理/DataSource。随后再按 [电视验证清单](tv-playback-validation.md) 做同片源电视对照。
旧版本的单测、模拟器或发行记录不自动覆盖本次新 native cohort；本次没有确认 MT9952
卡死已修复、4K 稳定、HDR/DV 正确、缓存提速或 CPU/内存下降。

## 2026-12-05：集成回归与首轮电视结果

本轮完整运行 `testDebugUnitTest lintRelease :core:player:assembleDebugAndroidTest`：
11 模块、177 套件、1461 项测试通过，失败、错误和跳过均为 0；11 份 Release lint
无 Error/Fatal。耗时 3 分 33 秒，757 项任务中 194 项执行、6 项来自缓存、557 项
up-to-date。另有原生发行门禁的 9 项 Python 边界测试通过，未计入上述单测数。
这份报告属于本轮新库与移除 LibVLC 的实现，不是 `fa2f64e` 的同数历史报告。

电视测试 APK SHA-256 为
`8f030e010091d431ea8eb1ac86868b27506fd748cc4a30f763ce995f3d136a0b`，
310949728 字节；TCast 安装后核对电视 APK 哈希一致。打包的双 ARM 与 x86_64 MPV
四库均与固定 AAR 经相同 NDK 28 LLVM strip 后逐字节一致，包括唯一的新 C++ runtime。
测试 APK 还含 libass 的 x86 库，但没有该 ABI 的 MPV，不将它称为完整 x86 MPV 测试包；
正式应用只输出两个 ARM split，须另外运行实际 Release DEX/JNI 与 ABI 门禁。

每个电视用例先 force-stop 测试包，以全新进程运行；正式 Novum 同时停止以释放解码资源。

| 新库电视检查 | 结果 |
| --- | --- |
| 本地 4K HEVC Main10 SDR，Copy / 标准 | 通过，11.705 秒 |
| 相同本地 4K，Copy / Lanczos + Mitchell 增强 | 通过，7.906 秒 |
| 原有低分辨率 H.264，GPU Auto / 增强及生命周期 | 首帧阶段失败，7.752 秒；`snapshot/get:track-list/*/type` 原生等待超时 |

两项 4K 通过包含真实绿/红/蓝 PixelCopy、硬解属性、原生时钟推进、12 秒暂停跳转、
Surface 重建、22 秒恢复与受保护代理退休断言；两者也报告了原生视频解码警告。
这些是低复杂度、无音频/字幕的功能检查，不能将整项耗时差当作起播或吞吐提升。

H.264 失败日志明确 `external-subtitles=0`；它不依赖远端真实片源或鉴权，因而不能把
这次阻塞解释成网络字幕等待，也不能单凭该次等待的 getter 名称断言轨道解析就是根因。
该用例直接请求底层 Auto；生产精确 TCL 兼容策略仍传入 Copy，没有取消这条保护规则。
此失败表明新版 Fongmi 也没有自动解决本机 GPU 硬解互操作/增强路径问题，不能宣布直接
替换库已完成性能修复。电视公开的 Vulkan version feature 为 `4198400`（1.1.0），
也不满足参考项目 Fongmi Vulkan 路径的 1.2 门槛；不能凭包里有 Vulkan 库就强行启用。

本地报告为 `mpvrx-fongmi-integration-checks.log`、`mpvrx-fongmi-full-checks-summary.json`、
`mpvrx-fongmi-test-apk-verification.json`、`tv-mpvrx-fongmi119-copyStandard.log`、
`tv-mpvrx-fongmi119-copyEnhanced.log`、`tv-mpvrx-fongmi119-hq-lifecycle.log`，位于忽略的
`.gradle/mpv-validation/`。不发布原始播放日志、URL 或凭据；真实片源、Release R8、
Direct / OSD、长期音画同步和吞吐对照仍分别验收。

## `4d62b62`：固定 Release 候选与真实片源

以下只对应 `4d62b623629c3f902ee2db6b3c21eaaddf449950` 的固定产物；后续工作树中的
解码统计、HTTP/2 修订或新构建不能沿用这些报告作为整包验收。该候选完成 app clean
Release 构建，双 ARM split 各自通过签名、非 debug/版本、独立 ABI、内嵌源码 SHA、
16K ZIP 对齐和新版 MPV 11 类/57 方法 DEX/JNI 门禁；四库与固定 AAR 经相同 NDK 28
strip 后逐字节一致。FFmpeg JNI 与既有扩展 AAR、25 个 license assets 与来源文件也
逐字节匹配。这是产物身份与结构检查，不是持续播放或完整原生兼容证明。

电视安装的 ARMv7 Release APK SHA-256 为
`af1e2f5800a595619a7c1ed2cfaf962bfd821540210e1c04ac48f9c23fe91e1d`。
北京时间 2026-12-05，PID 8915 的保留日志为 20:55:51.123–21:19:36.472；首次
file-loaded 为 21:03:47.248，带 1 条外部字幕。真实 4K 片源在 HQ 关闭时，信息页
显示 `vo=gpu`、`hwdec-current=mediacodec-copy`、decoder-drop 0、缓存约 2 秒、
网络瓶颈标志为否。21:06:31 与 21:07:52 两截图的 output-drop 从 1067 增至 1629，
约 81 秒增加 562；这是累计计数差，不据此推算精确 render FPS 或连续流畅。

HQ 在暂停时开启，暂停意图保留；恢复后画面曾继续，之后出现约 205 KB/s 与 spinner。
21:18:46.097 日志记录播放器 I/O 错误 2000，受保护媒体读取失败，原因链为 HTTP/2
`StreamResetException(INTERNAL_ERROR)`，由当前 Release R8 mapping 确认混淆类身份。
21:18:52.012 再次 file-loaded 不能证明协议恢复成功；未见 recovery started/completed
记录。限定 PID 日志未检出 native worker timeout、TLS/401/403、FATAL/native fatal
或 ANR，仅表示该采集窗口未检出。随后关闭 HQ、正常退出 UI 并 force-stop 的操作
不构成连续 HQ 通过；原始日志与截图保留在 ignored 目录，安全摘要为
`.gradle/mpv-validation/tv-029-4d-real-summary.json`。

## 独立 Direct / OSD 本地 harness

另行运行的独立测试 APK SHA-256 为
`613a71ad55a6f133564c7ccaab013232d028ce928577828dcebeb60fed213033`。
它不实例化生产 `MpvBackend`/播放器工厂，不加入普通源码集，只复用同一个 JNI worker；
使用固定本地 4K Main10 SDR 绿/红/蓝低复杂度片段和生成的 SRT，没有音频、鉴权或远端网络。
显式要求 `current-vo=mediacodec_embed`、`hwdec-current=mediacodec`，不允许 GPU、
Copy 或软件兜底；该 harness 自身没有改动生产 Auto/TCL Copy 规则或提供生产 Direct 入口。

单项 `direct4kWithOsd` 得到 `PASS-direct4kWithOsd`、`OK (1 test)`，JUnit 8.792 秒，
exercise elapsed 8025 ms，`native_stalled=false`、native warning 0。18 张 video、
透明 overlay 和合成 PNG 已由 reader 还原并核对哈希，操作者目检绿底字幕 on/off/restored
与透明背景一致。on/restored 底部变化像素均为 10272、上部为 0；off 两者均为 0。
暂停跳转得到红色与原生时钟 12.0 秒，恢复跳转得到蓝色与 23.0667 秒；视频/OSD 绑定、
实际矩形、时钟推进和清理断言通过。

证据为 ignored 的 `.gradle/mpvrx-reference/direct-harness/tv-direct4k-run.log`、
`apk-preflight.json` 及 `tv-direct4k-evidence/metrics.txt`、`readback.json`。
preflight 的 DEX 检查仅是字符串检查，不能替代生产 Release 的定义门禁；其原先
`runtime_acceptance=not_run` 是运行前状态，运行结论以单项日志和像素回读为准。
此结果只证明独立本地 Direct/OSD 功能路径，不覆盖生产接入、复杂度吞吐、真实网络、
长时间音画同步、HDR/DV 或相对 GPU/Copy 的提速；首轮 GPU Auto H.264 超时及上述
真实片源掉帧、HTTP/2 失败均保留，不将当前 HEAD 或开发版整体记为通过。

## 后续收尾修订（最终提交 `0ddaf78`）

HTTP/2 单次 H1 恢复新增的唯一错误码为类型明确的
`StreamResetException(INTERNAL_ERROR)`，与既有 `PROTOCOL_ERROR` 共用同一个逻辑请求
最多一次重试预算；认证、实体身份、强 ETag、Range 与取消约束保留，一般 I/O 或 HTTP
状态错误不因文字相同而触发恢复。两测试类共 28 项、18 秒通过，包含真实
TLS/ALPN/RST_STREAM。另将 decoder 读取改为 `current-tracks/video/decoder` 的短标识，
不推断 OMX/c2 厂商组件；Auto 文案改为“自动（硬解优先）”，同一精确 TCL 设备仍可实际
采用 Copy。该组针对性 UI/单元测试与 AndroidTest 编译检查独立通过，耗时 43 秒。
这些是后续局部 QA，不沿用 `4d62b62` 的全量或固定 APK 结果。最终提交 `0ddaf78` 已通过 GitHub API 同步；该候选的独立构建/门禁记录在对应产物归档中，不能替代下述生产 Direct 的新验收。

`4d62b62` 原包另有 Media3 现场观察：北京时间 2026-12-05，PID 11174 在
21:29:56.137 协商时收到服务器 `SupportsTranscoding=false` 且没有转码 URL；随后
codec flush、UI 显示直连，画面与 SRT 在同一 PID 内继续。这只记录受控直连回退，
不代表服务端转码成功，也未实测 HTTP 401/403，不覆盖后续代码的运行验收。

上述收尾修订时，生产 Direct 尚未接入；其后的本轮开发状态见前述“生产 Direct 的实现与
边界”。独立 Direct harness 的本地功能证据仍与生产播放器分开，已有单项本地通过不构成
本轮生产接入、生命周期恢复或加速证明。

## 本轮生产 Direct 的验证方案（结果待补）

以下描述已加入的检查入口与待验收范围，不将用例存在、编译完成或历史 harness 通过写成
本轮生产 Direct 运行成功。生产电视结果应另记固定代码/产物身份、具体用例、结果与证据，
并保留失败项；当前尚未在此记录本轮生产 Direct 的电视通过结果。

| 检查层 | 重点与入口 |
| --- | --- |
| 纯状态与 worker | `DirectTargetGateTest`、`DirectSurfaceRetirementTest`：双目标顺序、64 位窗口 ID、有界探测、后台重建、旧代拒绝与 OSD 退役确认；`SerialNativeBackendTest`、`NativePlayerEngineTest`：主线程不等待、延迟 backend、队列/release 与 ack 所有权；`MpvEndFilePolicyTest`：主动 stop/rebind 不误判失败。 |
| 设置与界面 | DataStore 默认值/读写、设置页与播放抽屉使用同一输出值；遥控方向只移动焦点、确认才切换；GPU → Direct → GPU 重建保留播放位置、暂停意图与已保存 HQ/解码偏好。 |
| 真实生产工厂测试 | `MpvProductionDirectTest` 经真实 `PlayerEngineFactory`、`NativePlayerEngine`、`NativeMediaProxy` 与 `DirectRenderingView`，分别检查渲染/seek/字幕、视频 Surface 重建与 OSD Surface 重建。 |
| 电视与发布 | 另测真实应用后台/前台、换集、切输出、重复进入退出、错误恢复、受保护网络与字幕；Release R8/JNI、双 ARM 分包与 loader 检查仍独立执行。 |

生产工厂 AndroidTest 使用固定本地低复杂度 4K Main10 SDR 颜色片段与生成 SRT，通过
受控 DataSource/loopback 边界提供视频与字幕，不依赖私有片源或把远端地址写入证据。
它区别于直接调用 JNI 的旧独立 harness，但仍不是完整应用导航、真实网络或音画同步测试。
三个方法为 `productionDirectRendersSeeksAndSubtitles`、`productionDirectRecoversVideoSurface`、
`productionDirectRecoversOsdSurface`；每次只运行一个方法，使用全新测试进程，并显式设置
`novumMpvProductionDirectCase` 为同名方法，避免前一个用例的 native 状态掩盖生命周期问题。

构建与设备验收分开记录：先运行目标单测/静态检查并构建
`:core:player:assembleDebugAndroidTest`，核对测试 APK、ABI 和固定 native 库身份，再安排电视
单项运行。每项应核对双窗口 ID 与实际输出、原生时钟、真实视频 PixelCopy、透明 OSD 的
字幕 on/off/restored 像素、暂停跳转与恢复，以及退役确认后的代理/Surface 清理。视频和 OSD
分别销毁重建，另验证后台停留超过首次就绪超时时间后仍能恢复；首次无法得到目标或窗口 ID
则应有界失败并允许退出/重试，不能无限 spinner。

本地无音频色块只支持功能断言，不证明连续吞吐、长期 A/V 同步、HDR/DV、复杂 ASS 字幕或
真实媒体兼容性。后续对照须在相同电视、片源与设置下分别记录 GPU/Copy 与 Direct，不能
把某项总耗时或历史 APK 的通过结果当成本轮整包、Release 或性能验收。


## 本轮生产 Direct 的电视功能结果

以下结果对应本轮工作树生成的独立生产测试 APK，SHA-256
`69c39556e95cda50a2794c2181bcf7fac34d893b48e9fce9b075239126a6721f`，
310949813 字节。固定夹具与前述 SHA 一致，APK 内 24 个 native 库与上轮已核验测试包逐字节一致；
经 TCast 安装后读取设备 APK 哈希确认一致。三个用例分别使用新进程，均有同名生产 PASS 标记与
`OK (1 test)`，JUnit 耗时分别为 9.998、9.314、12.034 秒。

- 工厂/代理/视频与字幕：实际 `vo=mediacodec_embed`、`hwdec=mediacodec`、
  decoder `hevc_mediacodec`。颜色、原生暂停时钟、12 秒红色与恢复到 22 秒蓝色通过。
  字幕 on/restored 的底部变化像素均为 10127、alpha 像素 9728、白色字形像素 4266，
  上部变化为 0；off 均为 0。已核对真实透明 OSD 和合成图。
- 视频 Surface 独立销毁/重建：generation 1→2，重新读取两个窗口 ID，保留同一个 OSD
  texture；恢复暂停红色及字幕，再恢复蓝色和原生时钟。上游视频/SRT 实际重新打开。
- OSD TextureView 独立销毁/重建：generation 1→2，视频 Surface 保留，创建新 OSD texture；
  旧 texture 在 native detach 确认后释放，字幕恢复并再次通过 on/off 像素校验。
- 三项均通过 release 后的真实 worker 退役回执、代理 listener/workers/clients/routes 清空、
  上游 DataSource opens==closes、OSD texture 释放断言；只读 JNI 探针无超时。

证据保留在 ignored `.gradle/mpvrx-reference/production-direct/`，三项 reader 共还原 57 张
固定夹具 PNG，附每张哈希及数值指标。测试期间应用主包停止播放，测试后测试包已停止。
这是本轮生产工厂/代理/双 Surface 的功能结果，尚非完整应用导航、签名 Release、复杂片源
吞吐、连续 A/V 同步、HDR/DV 或相对 GPU/Copy 的提速证明；后续结果需另记。


本轮主工程 `testDebugUnitTest lintRelease --offline --max-workers=2` 已成功，耗时 3 分 20 秒；
10 个有测试的模块共 180 套件、1477 项，失败/错误/跳过均为 0；11 份 Release lint XML 无
Error/Fatal。原始 XML、日志与摘要已单独留存，避免后续 app clean 丢失证据。此主工程命令
不包含独立 `ffmpeg-decoder/decoder` 工程，未将该工程历史 29 项结果计入本轮数量。
签名候选、真实应用导航、真实片源与性能观察将另记产物身份和设备证据，不由上述测试推定。

## 配置复核与签名主包补充观察（2026-12-06）

参考配置中的 fast、轻量缩放、GLES、SurfaceView 与低频采样大多已有实现。GPU Auto
仍保留精确 TCL 型号/板型的 Copy 兼容规则；Direct 使用独立 `mediacodec_embed` 路径，
不能用通用“强制零拷贝”模板覆盖实测兼容策略。本轮补齐 GPU 宿主原先遗漏的应用私有
shader cache 目录；目录或可选配置失败不阻断播放，Direct 不受影响。播放器现按前台
RESUMED、播放意图、就绪/缓冲及错误/抑制状态控制常亮，暂停、后台或退出时释放本页请求，
并保留宿主原值。未盲调缓存大小、软解线程、Vulkan 或 Sustained Performance Mode。
网络 cache 已开启时，`demuxer-readahead-secs` 也不能单独保证预读秒数。

以下实机观察只对应已安装的签名候选 `15516e0`，不覆盖上述后续工作树修改：真实
4K HEVC SDR、29.97fps、约 15Mbps 片源读得 `vo=mediacodec_embed`、
`decoder=hevc_mediacodec`、`hwdec=mediacodec`；后台超过 5 秒后恢复画面。
约 139 秒观察窗口内，输出丢帧累计计数 94→120，decoder-drop 为 0，缓存约 17 秒，
网络缓冲标志为 false。这不是严格性能 A/B，也未完成长时间音画同步或 HDR/DV 验收，
不能据此宣称普遍提速或已完成整包验收。

依据：[固定 producer 的缓存目录初始化](https://github.com/Riteshp2001/mpvlibAndroid/blob/7f733aa5ab7cfae6d91ff5f91378f47d3aad6c4e/app/src/main/java/is/xyz/mpv/BaseMPVView.kt#L23-L29)、
[相应 mpv 基础版本的选项说明](https://github.com/mpv-player/mpv/blob/c81f7df04/DOCS/man/options.rst)、
[Android TV Ambient Mode 指引](https://developer.android.com/training/tv/playback/ambient-mode)。
