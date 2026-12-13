# 第三方资产与许可

项目根目录的 Apache-2.0 许可证只用于 Novum 自有代码，第三方内容继续适用原许可。

## JetStreamCompose 示例

详情演职员卡、设置分类与播放控制布局参考并适配 Google 的 [JetStreamCompose](https://github.com/android/tv-samples/tree/main/JetStreamCompose)，版本 `c2987fd91dc64e4e9249bf421bef1860840f3898`，Copyright 2023–2024 Google LLC，Apache License 2.0。Novum 修改了数据连接、品牌主题、功能入口、大字体预算与遥控焦点处理。许可全文见根目录 [LICENSE](../LICENSE)，对应出处与布局映射见 [Android TV 组件说明](android-tv-components.md)。未导入示例影视图或 Figma 社区素材。

## Inter 字体

文件：`core/designsystem/src/main/res/font/inter_regular.otf`、`inter_medium.otf`、`inter_semibold.otf`。

字体采用 SIL Open Font License 1.1；完整许可证见 [INTER-OFL.txt](../core/designsystem/INTER-OFL.txt)，来源见 [rsms/inter](https://github.com/rsms/inter)。字体不适用 Apache-2.0。

## FFmpeg 音视频扩展

`ffmpeg-decoder/` 包含 Media3 FFmpeg 扩展的可重建工程。App 只在 `app/libs/` 中存在可选 AAR 时集成该本地解码扩展；生成产物不入库。包装层采用 Apache-2.0；FFmpeg 按其 LGPL 许可分发，dav1d 按 BSD-2-Clause 分发。源码、构建参数、许可边界与可重建步骤见 [扩展说明](ffmpeg.md) 和 [上游来源](ffmpeg-upstream.md)。发布含该 AAR 的 APK 时，应附上与实际二进制对应的源码和许可材料；不能把整个 AAR 视为 Apache-2.0。

## libass 原生字幕与 Media3 适配器

`libass-media/` 包含基于 MIT 许可上游适配层改写并对齐当前 Media3 版本的代码；原生/Kotlin 层使用 `io.github.peerless2012:ass-kt`。libass 为 ISC，FreeType、Fontconfig、HarfBuzz、Expat、libunibreak、dlg 和 LLVM runtime 各自保留原许可。FriBidi 为 LGPL 2.1+，静态合入 `libass.so`；发布仍须提供完整对应原生源码及可重建/替换共享库材料。许可原文见 [licenses](licenses/README.md)，源包和重建流程见 [libass 说明](libass.md)。

## Maven 依赖

AndroidX、Kotlin、Media3、Hilt、Retrofit、OkHttp、Coil 及其他 Gradle 依赖均保持原有许可。精确版本见 [版本目录](../gradle/libs.versions.toml)，完整依赖树可在仓库根目录生成：

```sh
./gradlew :app:dependencies --configuration releaseRuntimeClasspath
```

发布 APK 时保留各依赖要求的版权及许可材料。本文件不替代依赖许可证，也不代表任何未检查二进制的许可证结论。
