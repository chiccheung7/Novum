# 第三方资产与许可

项目根目录的 Apache-2.0 许可证只用于 Novum 自有代码，第三方内容继续适用原许可。

## Inter 字体

文件：`core/designsystem/src/main/res/font/inter_regular.otf`、`inter_medium.otf`、`inter_semibold.otf`。

三份字体的 name 表均标明 Inter 3.019（`git-0a5106e0b`），Copyright 2020 The Inter Project Authors，SIL Open Font License 1.1。完整许可证见 [INTER-OFL.txt](../core/designsystem/INTER-OFL.txt)，上游为 [rsms/inter v3.19](https://github.com/rsms/inter/tree/v3.19)。字体不适用 Apache-2.0。

## FFmpeg 音视频解码扩展：可重建源码与历史 Release 的差异

当前源码在 `ffmpeg-decoder/` 收录了 Media3 FFmpeg 扩展的可重建工程：以 Media3 1.11.1 包装层为基础，补充 SDR 视频解码/JNI，固定官方 FFmpeg 6.0.1 归档并校验 SHA-256，默认构建两个 ARM ABI。构建产物 `app/libs/media3-ffmpeg-decoder.aar` 不入库；放入该路径后由 App 的渲染器工厂消费。未重建 AAR 时，新增源码不会自动进入应用。构建脚本、音视频解码器、视频显示限制和许可边界见 [扩展说明](ffmpeg.md)。

v0.2.6 的发布 APK 使用从源码重建的扩展，历史记录将 `release/6.0` 源码快照标识为 6.0.2；该分支快照标识不应当作本轮已校验的官方发布归档版本。该历史构建启用 `ac3`、`eac3`、`truehd`、`dca` 解码器，使用 NDK `26.3.11579264`、CMake `3.22.1`，四个 ABI 的 JNI 均显式采用 16 KB ELF 段对齐。对应 FFmpeg 源码快照随该版本 Release 以 `Novum-0.2.6-ffmpeg-source.tar.gz` 提供，包装层及完整构建脚本位于同一 Release 标签的 `ffmpeg-decoder/`；历史产物以该 Release 对应源码和 `SHA256SUMS` 为准，不用当前 6.0.1 构建反推。

历史私有基线曾包含 `app/libs/media3-ffmpeg-decoder.aar`，但当时无法定位其完整源码、构建配置和许可材料；公开源码快照未包含该文件，也不包含带有它的旧 Git 历史。维护者同时发布了原始 `ad5fe33` 的完整 APK，其中保留该历史扩展。历史 AAR 的 SHA-256 为 `1E094BEB7DFB709C262F5B7CC5B1F8A2EFFD1C6415446B1204F32866AF9E216E`；该哈希仅对应旧产物（Java 包 `androidx.media3.decoder.ffmpeg`，四种 ABI 含 `libffmpegJNI.so`），不代表按当前脚本重建出的 AAR。

Java/JNI 包装层来自 AndroidX Media3，适用 Apache-2.0；按当前脚本编译的 FFmpeg 静态库未启用 `--enable-gpl` 或 `--enable-nonfree`，适用 LGPL 2.1+，条款见 [FFmpeg 许可文本](../ffmpeg-decoder/LICENSE_FFMPEG_LGPLv2.1.txt)。不能把包装层的 Apache-2.0 许可直接套用于 FFmpeg 二进制或整个 AAR；分发含该 AAR 的 APK 时须遵守 LGPL 的源码提供与许可声明要求。历史 Release APK 中 FFmpeg 的实际构建配置仍未核实，不能依据当前脚本反推其许可证，也不能把整个 APK 视为 Apache-2.0 授权。参考 [Media3 FFmpeg 扩展文档](https://github.com/androidx/media/blob/release/libraries/decoder_ffmpeg/README.md) 与 [FFmpeg 许可说明](https://ffmpeg.org/legal.html)。

引入或升级此类扩展时，应同步包装层与 App 的 Media3 版本，核对 FFmpeg 版本、补丁、NDK/编译配置和许可材料，并实测音频回退能力。

### Dav1d AV1 软件解码（0.2.27-dev 开发分支）

本分支为独立 Media3 FFmpeg 扩展引入 VideoLAN **dav1d 1.5.5**，通过 FFmpeg 自带
`libdav1d` wrapper 静态私有链接进 `libffmpegJNI.so`。官方源码归档 SHA-256 为
`ca96b1d0ba3f01f55de7231d775892b64994ba061aaeeaaa4f662a390b3abf9e`，
标签 commit 为 `6c7bee685677fd997a431302be4fea8ea4017606`。

归档内 `COPYING` 标明 `Copyright © 2018-2025, VideoLAN and dav1d authors`，适用
BSD-2-Clause；原文见 [LICENSE_DAV1D_BSD2.txt](../ffmpeg-decoder/LICENSE_DAV1D_BSD2.txt)，
同一版权、条件和免责声明随应用 `assets/licenses/DAV1D-BSD-2-Clause.txt` 保留。
源包内个别文件保留其原始版权头，不应用本项目 Apache-2.0 覆盖它们。

构建工具 Meson 固定 `1.12.1`，wheel SHA-256
`930bc7542cbd9f57009e182fd014eba48cf1a0180a7b9006d2d32d8f168d8b02`，
其许可为 Apache-2.0，工具不链接进运行时二进制。后续提供含 AV1 的对应源包时，应包含
固定 dav1d/Meson 下载输入、原许可、交叉构建配置和本地修改；此前 `v0.2.26` 的 FFmpeg
源包不含该新增依赖。精确构建、输出范围与验证边界见 [扩展说明](ffmpeg.md)。

Dav1d 的 BSD 许可不替代 FFmpeg 的 LGPL 分发要求，也不改变组合 APK 中其他组件各自的许可。

## libass 原生字幕与 Media3 适配器

`libass-media/` 导入并适配 `peerless2012/libass-android` 的 MIT Media3 层，固定基线为 `v0.5.1` / `504f64a325059ab5188c4c9d0eddc99c9356a23a`。适配器在本项目重新编译以严格对齐 Media3 1.11.1，不引入依赖 Media3 1.8.0 的 `ass-media:0.5.1` 二进制；原生/Kotlin 层使用 `io.github.peerless2012:ass-kt:0.5.1`。未引入 Nextlib 的 GPL-3.0 代码或二进制。

原生 AAR 并非整体 MIT：libass 0.17.4 是 ISC，FreeType 选择 FTL，Fontconfig、HarfBuzz、Expat、libunibreak、dlg 及 LLVM runtime 各有原许可；**FriBidi 是 LGPL 2.1+，静态合入共享的 libass.so，相关源码提供及重建/替换义务仍然适用**。许可全文见 [licenses](licenses/README.md)，完整原生源包生成、固定哈希与替换流程见 [libass 说明](libass.md)。不能只提供 GitHub 网址或 MIT 包装层许可证来替代对应原生源码和重建材料。

Portions of this software are copyright © 1996–2024 The FreeType Project (www.freetype.org). All rights reserved.

## Flutter/FVP 与 MDK

实验内核通过真实的 Flutter add-to-app 模块调用 FVP；未将 Flutter 插件中的 key 提取给原生 API 使用。固定版本为 Flutter `3.50.0`（commit `ab2912035e160d9cad6306df307576da6128ebdb`）、FVP `0.40.0`、MDK Android SDK `0.40.1`。Dart 间接依赖由 `mdk-flutter/pubspec.lock` 固定，生成的 AAR/Maven 仓库不入源码库。重建入口见 [模块说明](../mdk-flutter/README.md)。

Flutter 与 FVP 保留 BSD-3-Clause 原件：[Flutter](licenses/Flutter-BSD-3-Clause.txt)、[FVP](licenses/FVP-BSD-3-Clause.txt)。实际 Dart 运行时依赖的许可证由 Flutter 收集到应用中的 `flutter_assets/NOTICES.Z`；这不替代原生 SDK 依赖的许可核验。

MDK 是单独的二进制 SDK，不能把 FVP 的 BSD 或 Novum 的 Apache-2.0 套用于 MDK。固定 SDK README 列出开源、非商业、Flutter、QtAV 捐赠者及贡献者的免费使用类别；[官方仓库](https://github.com/wang-bin/mdk-sdk#license) 说明可联系作者申请开源项目 key，Flutter 用户已有内置 key。混合宿主适用范围及项目 key 申请材料见 [申请资料](mdk-key-request.md)，SDK 归档与声明见 [MDK notice](licenses/MDK-SDK-NOTICE.txt)。本项目尚未获得作者针对混合宿主的单独书面确认。

MDK 的 `libffmpeg.so` 与 Media3 扩展私有静态链接的 FFmpeg 是两套独立产物，版本、配置及源码材料不能互相代替。当前生产双 ARM 构建将 FVP AAR 中的 FFmpeg 替换为本项目从官方提交 `464fc8c2ed53648b9ede81555921e3995d32bbe5` 重建的 LGPL 2.1+ 共享运行时；关闭 GPL/version3/nonfree 和外部 TLS，保留本机媒体所需的网络/解码能力，真实上游 HTTPS 仍由宿主校验。原 MDK SDK 二进制及其缓存不被修改，`libmdk.so` 仍适用自身条款。

原 SDK FFmpeg 静态包含 wolfSSL，其完整补丁、依赖版本与再分发覆盖关系仍未确认；该调查保留于 [MDK 分发核验](mdk-distribution.md)。FVP AAR 中 x86 / x86_64 FFmpeg 仍为原 SDK 库，仅用于开发，不能套用生产 ARM 替换的许可结论或作为该生产配置发布。双 ARM 替代运行时的符号与布局核验、ARMv7 独立电视冒烟已完成，真实 MDK/Flutter 播放验收仍在进行。

`tools/build-fvp.ps1` / `.sh` 要求先构建并核验独立运行时，再替换生成的 AAR、嵌入配置/许可/配方回执并更新 Maven 校验。发布含该库的 ARM APK 时需提供 `Novum-MDK-FFmpeg-corresponding-source.zip`，其中包含完整固定源码、实际配方、许可及双 ABI 配置；生成和可替换流程见 [分发与重建说明](mdk-distribution.md)。这份源码包不替代 Media3、libass/FriBidi 的对应源码，也不代表已取得 MDK 混合宿主授权确认。

## Maven 依赖

AndroidX、Kotlin、Media3、Hilt、Retrofit、OkHttp、Coil 和其他通过 Gradle 获取的依赖均保持原有许可。精确版本见 [版本目录](../gradle/libs.versions.toml)，在仓库根目录用以下命令生成完整依赖树：

```sh
./gradlew :app:dependencies --configuration releaseRuntimeClasspath
```

发布 APK 时还需要保留这些依赖要求的版权及许可材料；本文件不是依赖许可证的替代品，也不代表 FFmpeg AAR 的分发核验已完成。
