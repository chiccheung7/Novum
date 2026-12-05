# mpvRx 参考与 MPV 原生依赖升级

本记录针对 2026-12-05 的开发分支适配。目标是更新 MPV 依赖基础，并为电视性能对照准备
可复核的版本和调用边界；尚未证明性能提升，也未将该适配标为正式 Release 或电视验收通过。
现有 Media3 默认、MPV 手动选择、受控网络出口和 GPU 输出策略继续保留。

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

当前保持 `profile=fast`、`vo=gpu`、`gpu-context=android`、`opengl-es=yes`。
一般设备的有效 Auto 在 API 26+ 使用 `mediacodec,mediacodec-copy`，API 24/25 使用
`mediacodec-copy`；Copy 和 Software 分别使用 `mediacodec-copy`、`no`。
仅型号 `tcl_mt5879_cn` 与板型 `tcl_mt5879_cn_db` 同时匹配、用户保存 Auto 时，
`MpvDeviceCompatibility` 将实际传入的模式设为 Copy，保留用户设置中的 Auto。
这项已有精确兼容规则在本次 native 升级中保留，不推广为所有 TCL 设备规则。

上述 `mediacodec` 硬解仍经 MPV GPU 输出，不是 mpvRx 可选的
`vo=mediacodec_embed` Direct 直出。**本项目尚未实现 Direct 路径及切换入口。**
Fongmi 桥提供独立 OSD Surface、Stream、PCM capture、异步命令提交与回调等接口，不表示
本项目已经启用它们。现有命令调用仍为同步接口；未来异步适配必须同时处理提交返回值、
reply/end-file、失败恢复和代次隔离，不能把新增接口当成已经完成的延迟优化。

后续评估 Direct 时应独立处理视频/字幕 OSD、画面比例、Surface 销毁重建、硬解不支持素材
的受控恢复及 GPU 增强功能的适用范围；再在相同电视、片源和设置下对照起播、seek、掉帧、
音画同步与峰值内存。不能只改 `vo` 名称或取消精确设备回拷规则就宣布优化成功。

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
