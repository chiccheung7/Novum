# libass 字幕渲染与许可边界

## 采用的实现

Novum 使用 [peerless2012/libass-android](https://github.com/peerless2012/libass-android) 的 MIT 适配层和独立 libass 原生库。`libass-media/` 以稳定标签 `v0.5.1`、提交 `504f64a325059ab5188c4c9d0eddc99c9356a23a` 为基线，本地源码重新编译，使用与 App 完全相同的 **Media3 1.11.1**。

Next Player / Nextlib 用作方案调研参考；项目**不依赖 Nextlib、不复制其 GPL-3.0 实现，也不引入 Nextlib 的 FFmpeg 视频解码器**。Novum 自有代码的 Apache-2.0 许可不变；导入的 MIT、ISC、FTL、LGPL 等第三方内容继续使用原许可。

上游 `ass-media:0.5.1` 已编译制品依赖 Media3 **1.8.0**，不能直接用它并假设 Gradle 升级依赖就等于兼容。Novum 仅使用不依赖 Media3 的 `io.github.peerless2012:ass-kt:0.5.1` 原生/Kotlin 层，Media3 适配器在本仓库编译。上游 master 的 JNI 已有不同签名，不能将 master 的 Kotlin/Media3 代码与稳定版原生 AAR 混装。

## 管道与硬件解码

视频仍经既有 MediaCodec 硬件解码和视频 Surface 输出；libass 只接管 ASS/SSA 字幕轨。选用 `OVERLAY_OPEN_GL`：libass 在字幕执行线程生成字形，独立透明 TextureView 叠层用 OpenGL 合成，保留原始定位、动画和卡拉 OK 等效果。

不使用 `EFFECTS_CANVAS`、`EFFECTS_OPEN_GL`、`EFFECTS_ATLAS`，不调用 `setVideoEffects` 将字幕插入视频帧处理链，不为字幕开启 FFmpeg 视频软解，也不把整个播放器切为软件图层。这样避免字幕渲染改变 HDR / Dolby Vision 视频输出路径；这项架构选择不等于已在所有电视上验证 HDR 和厂商合成器表现。

Matroska 字体附件经 ASS 提取器送入 libass；普通 SRT、WebVTT、TTML 及图像字幕仍走 Media3 原路径。外部 ASS 与视频共用原有网络 DataSource，保留认证、URI 和缓存行为。字幕关闭、选轨、跳转、播放结束与播放器释放必须清理对应原生轨道/叠层，避免字幕残留或同一 ASS 同时经过两套输出。

本地适配包含 Media3 1.11.1 API 对齐、生命周期与资源释放、Matroska 附件边界检查、字幕时间映射及与旧 Cue 样式链路的隔离。上游提取器通过反射访问 Media3 的 `extractorOutput` / `subtitleSample` 字段；升级 Media3 时必须检查这些私有实现并保留对应 R8 规则，不能只看编译成功。

## 设置的作用范围

| 字幕路径 | 字号 | 粗细、高度及双语重排 | 延迟 |
| --- | --- | --- | --- |
| libass 本地 ASS/SSA | 原生整体缩放；默认 `1.0` 保留原作大小关系，其他档位为 `0.8` / `1.25` / `1.5` | 保留字幕作者的字体、粗细、相对字号、定位及行序，不再套用旧 Cue 的强制粗体、位置或副语言 82% 改写 | 作用于本地字幕时间轴 |
| 普通 SRT / WebVTT 等文字 Cue | 保留播放器原设置 | 保留原有可识别双语主上副下、较小副语言及样式控制 | 保留 |
| PGS / VobSub / DVB 图像字幕 | 图像不支持文字字号重排 | 不显示无法生效的文字样式控制 | 保留 |
| 已由服务器烧进视频的字幕 | 本机无法修改 | 本机无法修改 | 本机无法单独修改 |

ASS/SSA 的设备能力声明固定为外挂字幕（External），由本地 libass 渲染；应用不请求服务器烧录字幕。旧版本保存的烧录设置会在下一次设置写入时清理。PGS/VobSub/DVB 等图像字幕由 Media3 本地字幕管线处理，应用不请求服务器编码或烧录它们。

## 版本、ABI 与构建

版本与源输入固定在 [`tools/libass/sources.json`](../tools/libass/sources.json)。适配器、App 和可选 FFmpeg 扩展必须统一 Media3 版本；不要使用 `+`、快照或 `force` 掩盖旧二进制的 API 不兼容。升级前同时检查编译期和 `releaseRuntimeClasspath` 的所有 `androidx.media3:*` 组件。

`ass-kt:0.5.1` AAR 的 SHA-256：

```text
1051212faf98ef956e06992b002d43cfdc81b6c60dcd32662e8d3ff52d584d65
```

该 AAR 已包含 `libass.so`、`libasskt.so` 和 `libc++_shared.so`，覆盖 `arm64-v8a`、`armeabi-v7a`、`x86`、`x86_64`。无需再同时引入 `ass:0.5.1`，也不要用任意 `pickFirst` 隐藏其他依赖携带的同名 STL 冲突。已对下载的 AAR 检查：两个 64 位 ABI 的所有 ELF LOAD 段为 16 KB 对齐；两个 32 位 ABI 为 4 KB，不能宣称四种 ABI 都使用 16 KB ELF。APK 打包还须单独验证 zipalign 和实际安装。

当前应用直接使用经过 SHA-256 固定的 `ass-kt:0.5.1` AAR，其中包含 `libass.so`、`libasskt.so` 和 `libc++_shared.so`。Media3 是唯一播放内核，ASS/SSA 只经本地 libass 叠层渲染；构建不得过滤该 AAR 的运行库，也不得用 `pickFirst` 隐藏其他依赖的同名库冲突。原生库归属与最终 APK 校验方法见[原生库归属](native-runtime.md)。

日常构建使用 Maven 中的预编译原生 AAR，不单独重建 libass。若要修改并重建 libass 原生库，按源码包说明使用上游稳定标签要求的 NDK `28.1.13356709`、CMake `3.22.1` 和 Android SDK 36；该流程与可选 FFmpeg 扩展的 NDK 构建相互独立。

## 许可与完整源码

MIT 包装层并不意味着整个 AAR 是 MIT。稳定版原生构建把以下依赖静态合入共享的 `libass.so`：

| 内容 | 许可材料 |
| --- | --- |
| libass-android、libass-cmake 包装与构建代码 | MIT |
| libass 0.17.4 | ISC |
| FriBidi | **LGPL 2.1 或后续版本** |
| FreeType | 选择 FreeType License（FTL）路径；保留原版许可说明，不采用可选 GPL 路径 |
| HarfBuzz、Expat、Fontconfig | 各自的 MIT / 宽松版权声明 |
| libunibreak | zlib 风格许可 |
| FreeType 的 dlg 子模块 | Boost Software License 1.0 |
| Android LLVM C++ runtime | Apache-2.0 WITH LLVM-exception，并保留 libc++ / libc++abi / libunwind 中的历史许可 |

许可全文和固定来源见 [`licenses/README.md`](licenses/README.md)。FreeType 必需声明：**Portions of this software are copyright © 1996–2024 The FreeType Project (www.freetype.org). All rights reserved.** 上游源文件保留各自完整版权。

FriBidi 静态合入 `libass.so` 的事实不能通过“App 动态加载 libass”抹掉。分发 APK 时，必须提供对应的完整原生源码、修改、构建脚本及重建/替换整个 `libass.so` 所需材料；不能只提供 FriBidi 网址、MIT 声明或不可变 APK。Novum 的 Java/Kotlin 源码公开；修改后的原生库可通过重新构建本项目打入 APK，使用自己的签名安装，不要求取得维护者私钥，也不禁止为调试库修改而逆向工程。

### 准备源码附件

需 Python 3.11 及以上，不需 Android SDK / NDK。于项目根目录执行：

```powershell
python .\tools\prepare-libass-source.py
```

默认生成 `build/Novum-libass-source-0.5.1.tar.gz` 和同名 `.sha256`。可用 `--cache-dir` 指定下载缓存、`--output` 指定新的输出路径、`--aar` 指定已下载的 AAR；已有输出不会被覆盖。缓存完整时加 `--offline`，仍会逐项核对 SHA-256。输入不匹配则终止，不会改为下载浮动分支。

源码包展开后是 `Novum-libass-source-0.5.1/`，包含原始 v0.5.1 工程、全部固定的 libass-cmake 及原生子模块（包括 FreeType 内的 dlg）、许可原件、不可变来源清单、逐文件校验清单与 `rebuild-native.sh`。`novum/libass-media/` 额外保存打包时的本地 Media3 适配源码快照：完整 `src/`、`build.gradle.kts`、`consumer-rules.pro`、`LICENSE` 和 `UPSTREAM`；`novum/gradle/libs.versions.toml` 保存对应依赖版本目录。适配快照不收集 `build/`、IDE/Gradle 缓存或本机配置。脚本不提取下载归档到宿主机、不读取 Git 凭据、不收集账户/签名材料，也不执行发布。

本包提供原生依赖和本地适配层的源码材料，不是完整 APK 工程。重建完整 APK 时，仍须检出本次发布对应的不可变 Novum 标签，使用该标签的完整工程及其构建说明；包内 `novum/` 用于核对适配源码和版本，不应当作可独立构建 APK 的项目。`v0.2.20` 发布附件使用文件名 `Novum-0.2.20-libass-source.tar.gz`，内部原生源码根目录仍按固定依赖版本命名。

### 重建与替换共享库

在 Linux / WSL 解压源码包。准备 JDK 17、Android SDK Platform 36、NDK `28.1.13356709`、CMake `3.22.1`，自行接受 SDK 许可；宿主还需 make、Autoconf、Automake、libtool、pkg-config、gettext/autopoint、gperf、Python、Ninja、CMake、NASM 等上游原生构建工具。设置 `JAVA_HOME` 和 `ANDROID_HOME` 后执行包内：

```sh
bash ./rebuild-native.sh
```

它按固定源码生成必要的 configure 文件，然后运行 `:lib_ass_kt:assembleRelease`，不运行 Maven 发布任务。结果为 `upstream/lib_ass_kt/build/outputs/aar/lib_ass_kt-release.aar`；可修改包内 FriBidi / libass 等源码再执行该流程。替换时将 Novum `libass-media` 中的 `ass-kt` Maven 依赖改为此本地 AAR（不要同时保留原依赖），原有 JNI API 不变即可重新打包。若 JNI API 一并修改，也需对应修改 Kotlin 层；重新分发时附修改及重建配置。

源码包及 AAR 哈希说明它们取自已固定输入；本轮未从该源码全量重建 native，也未证明不同宿主工具链的输出与 Maven AAR 字节相同。正式 Release 应随 APK 附该版本源包、许可及 SHA256SUMS，并核对实际 APK 内原生库的来源；升级原生 AAR 后必须同步更新源 pin、许可和重建材料，不能复用旧源包冒充新版本。

## 验证范围

构建和自动化测试应覆盖 Media3 版本锁、ASS 与普通 Cue 路由隔离、字体缩放、seek / 延迟 / 选轨、字体附件边界、释放和 R8。真实电视还需验证复杂动画字幕、缺字字体回退、4K/不同缩放模式、HDR/Dolby Vision、反复进退播放与后台切换。未进行的设备验收不能由单元测试或依赖库 README 代替。`v0.2.20` 将本地 libass 接入及后续质量、性能修复纳入同一发布；应随该版本提供对应源码包、许可和 SHA256SUMS，最终发布验证以该版本构建及发布记录为准。

模拟器测试入口（需要已启动且支持对应 ABI 的 Android 模拟器）：

```powershell
.\gradlew.bat :libass-media:connectedDebugAndroidTest :core:player:connectedDebugAndroidTest --max-workers=2 --console=plain
```

在 TCL 电视上先用 `:core:player:assembleDebugAndroidTest` 构建测试 APK，按 [T-Cast 安装步骤](../README.md#5-安装到电视) 推送 `core/player/build/outputs/apk/androidTest/debug/player-debug-androidTest.apk`。推送前设置 `TV_PKG=com.novum.tv.core.player.test`。安装验明后，可用 `adb shell am instrument -w -e class com.novum.tv.core.player.LibassPlaybackIntegrationTest com.novum.tv.core.player.test/androidx.test.runner.AndroidJUnitRunner` 运行字幕集成用例。

播放器集成测试使用真实 Media3 播放本地 WAV、外挂 ASS，以及由测试代码生成的 PCM + 内封 ASS Matroska 文件。内封文件的 CodecPrivate 不含对白，必须由原始字幕 Block 生成像素；测试同时检查暂停/seek、字幕延迟、切换 SRT、关闭字幕及释放，防止重复 Cue 和残留原生轨道。外挂字幕异步加载可以晚于音频 READY，测试需等待原生字幕轨就绪。原生模块还覆盖 JNI 字形输出、字号变化、媒体切换释放、过期帧缓存失效，以及同一暂停位置关闭/重选字幕和禁用/恢复时钟后的重绘。

2026-12-02 在 Windows / JDK 17、Android 35 x86_64 的 NovumTV 模拟器上完成的 libass 接入阶段验证（早于后续性能维护及 `v0.2.20` 最终发布构建）：

- 全项目 **1117 项 Debug 单元测试通过**；播放器集成 **2 项**、原生模块 **5 项**设备测试通过。
- Debug / Release Lint 均为 **0 错误、9 警告**。警告是 6 项既有依赖升级提示、2 项仅程序化创建的 View 缺少 XML 工具构造函数提示，以及固定原生依赖未使用版本目录的提示。
- Debug 和启用 R8 的 Release APK 均构建成功；两种包内的 **12 个原生库**与固定 AAR 逐字节一致，**21 份许可资产**与仓库原件一致。
- Release APK 通过 16 KB ZIP 对齐及 APK v2 签名校验；检查 R8 映射后，JNI 原始类名和 Matroska 的两个反射字段均保留。R8 自己生成的 lambda 类不作为 JNI 原始类检查。

后续跨模块优化和回归结果见 [代码质量与性能维护](code-quality.md)。以上结果不包含真实电视、硬件视频解码、DRM、HDR / Dolby Vision 或复杂动画字幕的实机验收，也不包含 Docker 镜像及原生源码的全量重建；后续更改应重新执行对应检查，不能把模拟器结果当作这些设备能力已获验证。
