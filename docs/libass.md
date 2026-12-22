# libass 字幕渲染与重建

`libass-media/` 基于 [libass-android](https://github.com/peerless2012/libass-android) 的 MIT 适配层，固定 `v0.5.1`、提交 `504f64a325059ab5188c4c9d0eddc99c9356a23a`。Novum 在仓库内按主工程 Media3 1.11.1 编译适配层。上游预编译 `ass-media:0.5.1` 使用 Media3 1.8.0，不能直接替换本地适配层。

## 显示与设置

视频保持原有 Surface 输出。ASS/SSA 由 libass 在字幕线程生成字形，`OVERLAY_OPEN_GL` 通过独立透明 TextureView 合成，保留定位、动画和卡拉 OK。Matroska 字体附件通过提取器交给 libass，外挂字幕共用视频数据源。选轨、跳转、关闭和退出时应释放不再使用的轨道和叠层。

| 字幕 | 可用调整 |
| --- | --- |
| ASS/SSA | libass 整体缩放 0.8、1.0、1.25 或 1.5 倍，可调延迟。保留作者设定的字体、粗细、相对字号、位置和行序 |
| SRT、WebVTT、TTML 等文字 | Media3 文字样式、双语排版和延迟 |
| PGS、VobSub、DVB 图像 | 可调延迟，不支持文字样式 |
| 片源自带的烧录字幕 | 播放端无法单独调整 |

普通 ASS 对白的显示路径

Novum 会将明确标记为底部居中（Alignment=2、\\an2 或 \\a2）、没有定位、动画、绘图、卡拉 OK 和未知覆盖标签的对白分流到 Media3 文字层。这样它们会与 SRT/WebVTT 共用双语字号、标签行颜色和播放器计算出的画面黑边安全位置。对白的基本颜色、粗体、斜体、下划线和删除线会保留。带有作者定位、移动、绘图或复杂覆盖的 ASS 事件仍由 libass 原位绘制，保证片头字卡、歌词特效和屏幕标注不被当成普通对白移动。

当黑边来自视频文件本身的烧录画面（例如编码帧内已经包含黑色条带），播放器无法从视频尺寸可靠分辨其边界。默认位置只会根据播放器的 Fit 画面矩形计算，必要时仍需使用字幕位置设置调整。

## 依赖与兼容性

日常构建直接使用 `io.github.peerless2012:ass-kt:0.5.1`。AAR 的 SHA-256 为 `1051212faf98ef956e06992b002d43cfdc81b6c60dcd32662e8d3ff52d584d65`，包含 `libass.so`、`libasskt.so` 和 `libc++_shared.so`，支持两个 ARM 与两个 x86 ABI。正式应用只提供 ARM 分包。[原生库检查](native-runtime.md)说明最终打包验证。

升级时同步核对编译期和 `releaseRuntimeClasspath` 的 Media3 版本、上游 JNI 签名、R8 保留规则与 Matroska 提取器反射访问的 `extractorOutput` 和 `subtitleSample` 字段。避免重复引入 `ass:0.5.1` 或用 `pickFirst` 掩盖共享运行库冲突。

## 来源、许可和源码包

[输入清单](../tools/libass/sources.json)记录上游版本与归档哈希。[许可原件](licenses/README.md)保留完整版权与条款。

| 组件 | 许可 |
| --- | --- |
| libass-android、libass-cmake 包装与构建代码 | MIT |
| libass 0.17.4 | ISC |
| FriBidi | LGPL 2.1 或后续版本 |
| FreeType | FreeType License（FTL） |
| HarfBuzz、Expat、Fontconfig | 各自的 MIT 或宽松许可 |
| libunibreak | zlib 风格许可 |
| FreeType 的 dlg 子模块 | Boost Software License 1.0 |
| Android LLVM C++ runtime | Apache-2.0 WITH LLVM-exception，另保留 libc++、libc++abi、libunwind 历史许可 |

**Portions of this software are copyright © 1996–2024 The FreeType Project (www.freetype.org). All rights reserved.**

FriBidi 静态合入 `libass.so`。分发 APK 时需提供与实际原生库对应的完整源码、修改、构建脚本、重建和替换整个共享库的材料、许可及校验值。允许为调试库修改而逆向工程。用户可自行修改并重新签名应用，无需维护者私钥。

用 Python 3.11+ 在仓库根目录执行以下命令。

```sh
python tools/prepare-libass-source.py
```

脚本输出 `build/Novum-libass-source-0.5.1.tar.gz` 和同名 `.sha256`，不会覆盖已有文件。可用 `--cache-dir`、`--output`、`--aar` 指定缓存、输出路径与已下载的 AAR。缓存完整时可用 `--offline`，脚本仍校验每个输入。

源码包包含上游工程、固定的原生子模块、许可证、来源与文件校验清单、`rebuild-native.sh`、`novum/libass-media/` 适配层和依赖版本目录。重建完整应用还需对应的 Novum 发布标签。升级 AAR 后重新核对源码版本、许可和归档，输入哈希无法证明不同工具链产物逐字节相同。

## 重建与替换

在 Linux 或 WSL 解包，按上游要求准备 JDK 17、Android SDK Platform 36、NDK `28.1.13356709`、CMake `3.22.1` 和宿主工具 make、Autoconf、Automake、libtool、pkg-config、gettext/autopoint、gperf、Python、Ninja、NASM。设置 `JAVA_HOME` 与 `ANDROID_HOME` 后，在源码包根目录运行以下命令。

```sh
bash ./rebuild-native.sh
```

产物为 `upstream/lib_ass_kt/build/outputs/aar/lib_ass_kt-release.aar`。将 `libass-media` 中的 `ass-kt` Maven 依赖替换为这个 AAR。若 JNI 有变化，同步更新 Kotlin 层。重新分发时附修改与构建配置。

## 验证

连接架构匹配的设备后运行以下测试。

```powershell
.\gradlew.bat :libass-media:connectedDebugAndroidTest :core:player:connectedDebugAndroidTest --max-workers=2 --console=plain
```

TCL 设备可用 `:core:player:assembleDebugAndroidTest` 生成 `core/player/build/outputs/apk/androidTest/debug/player-debug-androidTest.apk`，设置 `TV_PKG=com.novum.tv.core.player.test` 后按[安装步骤](development.md)推送。字幕集成用例可单独运行。

```sh
adb shell am instrument -w -e class com.novum.tv.core.player.LibassPlaybackIntegrationTest com.novum.tv.core.player.test/androidx.test.runner.AndroidJUnitRunner
```

检查内封与外挂 ASS、暂停与跳转、字幕延迟、字号、字体附件、换成 SRT、关闭字幕和释放。确认没有重复 Cue 或残留像素。真实电视还需检查复杂动画、缺字回退、4K 缩放、HDR 与 Dolby Vision 合成效果。
