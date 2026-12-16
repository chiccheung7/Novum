# 第三方资产与许可

Novum 自有代码采用 [Apache-2.0](../LICENSE)。第三方组件、字体和素材保留各自的版权与许可。发行时请一并核对 [NOTICE](../NOTICE) 和实际打包的依赖。

## 界面和字体

- 演职员、设置和播放控制参考 Google 的 [JetStreamCompose](https://github.com/android/tv-samples/tree/c2987fd91dc64e4e9249bf421bef1860840f3898/JetStreamCompose)，Copyright 2023–2024 Google LLC，Apache License 2.0。Novum 调整了数据连接、品牌主题、功能入口、大字体和[遥控器焦点](android-tv-components.md)。未导入示例影视图或 Figma 社区素材。
- [Inter](https://github.com/rsms/inter) 的 Regular、Medium 与 SemiBold 字体位于 `core/designsystem/src/main/res/font/`，采用 [SIL Open Font License 1.1](../core/designsystem/INTER-OFL.txt)。
- [Jellyfin 服务图标](https://github.com/jellyfin/jellyfin-ux/blob/69a2b7b1237732a134dd501ff55b9404cf2d1601/branding/SVG/icon-transparent.svg) 版权归 Jellyfin 贡献者，保留 SVG 母版并将路径与渐变转换为 Android VectorDrawable，沿用 [CC BY-SA 4.0](licenses/CC-BY-SA-4.0.txt)。其他服务标识及矢量重绘说明见[品牌资源](brand.md)。
- 播放控制栏使用 Dolby 新闻中心的 [Dolby Vision](https://news.dolby.com/en-WW/assets/228231/) 和 [Dolby Atmos](https://news.dolby.com/en-WW/assets/228229/) 横版标志，以及 [HDR10+ Technologies 标志](https://hdr10plus.org/wp-content/uploads/2023/10/hdr_logo.png)。独立的 [HDR10 字标](https://image.benq.com/is/image/benqco/txt-004-19?crop=104,39,92,23&fmt=png-alpha) 取自 [BenQ TK700STi 官方产品页](https://www.benq.com/en-us/projector/gaming/tk700sti.html) 的 HDR Formats 图示，仅裁去分隔线和副标题。商标与图稿归各自权利人，项目许可不授予商标使用权。

## 原生媒体组件

- [FFmpeg 扩展](ffmpeg.md)仅在本地 AAR 存在时打包。Media3 包装层采用 Apache-2.0，FFmpeg 按 LGPL 分发，dav1d 按 BSD-2-Clause 分发。发行含扩展的 APK 时，需提供与二进制对应的源码、构建配置和许可。
- [libass](libass.md) 使用 MIT 适配层和 ISC 许可的 libass。FriBidi 按 LGPL 2.1+ 静态合入 `libass.so`，发行需提供完整源码及共享库重建、替换材料。FreeType、Fontconfig、HarfBuzz、Expat、libunibreak、dlg 与 LLVM runtime 保留各自[许可原件](licenses/README.md)。

## 运行时依赖

AndroidX、Kotlin、Media3、Hilt、Retrofit、OkHttp、Coil 等依赖的固定版本见[版本目录](../gradle/libs.versions.toml)。可在仓库根目录生成发布版依赖树。

```sh
./gradlew :app:dependencies --configuration releaseRuntimeClasspath
```
