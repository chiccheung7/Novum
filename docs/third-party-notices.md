# 第三方资产与许可

项目根目录的 Apache-2.0 许可证只用于 Novum 自有代码，第三方内容继续适用原许可。

## Inter 字体

文件：`core/designsystem/src/main/res/font/inter_regular.otf`、`inter_medium.otf`、`inter_semibold.otf`。

三份字体的 name 表均标明 Inter 3.019（`git-0a5106e0b`），Copyright 2020 The Inter Project Authors，SIL Open Font License 1.1。完整许可证见 [INTER-OFL.txt](../core/designsystem/INTER-OFL.txt)，上游为 [rsms/inter v3.19](https://github.com/rsms/inter/tree/v3.19)。字体不适用 Apache-2.0。

## FFmpeg 音视频解码扩展：可重建源码与历史 Release 的差异

当前源码在 `ffmpeg-decoder/` 收录了 Media3 FFmpeg 扩展的可重建工程：以 Media3 1.11.1 包装层为基础，补充 SDR 视频解码/JNI，固定官方 FFmpeg 6.0.1 归档并校验 SHA-256，默认构建两个 ARM ABI。构建产物 `app/libs/media3-ffmpeg-decoder.aar` 不入库；放入该路径后由 App 的渲染器工厂消费。未重建 AAR 时，新增源码不会自动进入应用；应用还可使用单独集成的 MPV 内核。构建脚本、音视频解码器、视频显示限制和许可边界见 [扩展说明](ffmpeg.md)。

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

Dav1d 的 BSD 许可不替代 FFmpeg 的 LGPL 分发要求，也不改变组合 APK 中 MPV 等组件各自的许可。

## libass 原生字幕与 Media3 适配器

`libass-media/` 导入并适配 `peerless2012/libass-android` 的 MIT Media3 层，固定基线为 `v0.5.1` / `504f64a325059ab5188c4c9d0eddc99c9356a23a`。适配器在本项目重新编译以严格对齐 Media3 1.11.1，不引入依赖 Media3 1.8.0 的 `ass-media:0.5.1` 二进制；原生/Kotlin 层使用 `io.github.peerless2012:ass-kt:0.5.1`。未引入 Nextlib 的 GPL-3.0 代码或二进制。

原生 AAR 并非整体 MIT：libass 0.17.4 是 ISC，FreeType 选择 FTL，Fontconfig、HarfBuzz、Expat、libunibreak、dlg 及 LLVM runtime 各有原许可；**FriBidi 是 LGPL 2.1+，静态合入共享的 libass.so，相关源码提供及重建/替换义务仍然适用**。许可全文见 [licenses](licenses/README.md)，完整原生源包生成、固定哈希与替换流程见 [libass 说明](libass.md)。不能只提供 GitHub 网址或 MIT 包装层许可证来替代对应原生源码和重建材料。

当前 MPV 集成使用经过 SHA-256 限定的 Gradle transform，仅从固定 `ass-kt:0.5.1` AAR 去除四个 ABI 的旧 `libc++_shared.so`，其 Kotlin/class、字幕 JNI 和其他资源保留。共享 C++ runtime 由配套的 MPV 原生库提供。上述许可和 libass 源码提供义务继续适用；旧 libass 源包内的 LLVM 许可及编译器信息不能用来解释新 MPV cohort 的 runtime 来源，也不能据此认定联合加载已经验证。

Portions of this software are copyright © 1996–2024 The FreeType Project (www.freetype.org). All rights reserved.

## Maven 依赖

AndroidX、Kotlin、Media3、Hilt、Retrofit、OkHttp、Coil 和其他通过 Gradle 获取的依赖均保持原有许可。精确版本见 [版本目录](../gradle/libs.versions.toml)，在仓库根目录用以下命令生成完整依赖树：

```sh
./gradlew :app:dependencies --configuration releaseRuntimeClasspath
```

发布 APK 时还需要保留这些依赖要求的版权及许可材料；本文件不是依赖许可证的替代品，也不代表 FFmpeg AAR 的分发核验已完成。

## MPV 播放内核

当前开发分支参考 [mpvRx](https://github.com/Riteshp2001/mpvRx)，采用
`Riteshp2001/mpvlibAndroid` 的 Fongmi `1.1.9` 产物及配套桥接源码，替换旧的
mpv-android `2026-09-17` 来源。`core/player/src/main/java/is/xyz/mpv/MPVLib.kt`
与 `MPVNode.kt` 适配自固定 producer
[`7f733aa5ab7cfae6d91ff5f91378f47d3aad6c4e`](https://github.com/Riteshp2001/mpvlibAndroid/tree/7f733aa5ab7cfae6d91ff5f91378f47d3aad6c4e)，
保留 `is.xyz.mpv` 包名；producer 根许可为 MIT，原文见
[mpvlibAndroid-MIT.txt](licenses/mpvlibAndroid-MIT.txt)。该版权、许可和免责声明继续适用于桥接层的本地修改。

固定原生产物为 `mpvlib-fongmi-1.1.9.aar`，SHA-256 为
`53d7a08481576b9796f9b99bbd98da157eed2b8d31aedce80b14ac24113302f2`。
下载地址、双 ARM 提取和整套库清单固定在 `core/player/build.gradle.kts`；不使用标准版
`mpvlib-1.1.9.aar` 或标准 tag 的源码替代 Fongmi producer。实际元数据标识 mpv
`0.42.0-dev-gc81f7df04-dirty`、FFmpeg `9.1-fongmi`、libplacebo `7.403.0`、NDK `r30`。

**桥接层的 MIT 不等于整包 MIT。** 固定 producer 的 FFmpeg recipe 明确启用
`gpl` 与 `version3`，对应 libmpv、FFmpeg、libass 及传递依赖各自的原许可仍然适用。
该 AAR 未附独立 LICENSE/NOTICE、完整依赖 resolved SHA receipt 或对应源包；producer
会解析移动分支，不能仅用 producer commit 或版本字符串证明完整原生依赖闭包。
正式分发前还需收齐精确依赖源码、补丁、构建配置、许可与版权文本，并核实 Fongmi 额外
AV3A/AVS3 输入的来源和许可。此处只记录已核验的桥接来源与二进制身份，未宣称分发材料齐备。

包含新增 GPL 组件的组合 APK 不应继续标为“纯 Apache-2.0 发行包”。
自有源文件继续保留原版权与许可，第三方源文件与二进制按其原许可分发。
构建成功只验证工程集成，不表示发行材料已经齐备。详细来源、JNI 与共享 C++ runtime
边界见 [mpvRx 集成记录](mpvrx-integration.md)。
