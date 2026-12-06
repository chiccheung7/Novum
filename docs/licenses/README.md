# libass 许可原件与来源

本目录保留许可原文，不能据项目根目录 Apache-2.0 或 Maven POM 的 MIT 标签替换这些许可。实际源清单、归档 SHA-256 和 AAR SHA-256 固定于 [`tools/libass/sources.json`](../../tools/libass/sources.json)，对应 libass-android `v0.5.1`。

| 原件 | 对应来源 |
| --- | --- |
| [libass-android-MIT.txt](libass-android-MIT.txt) | `peerless2012/libass-android@504f64a325059ab5188c4c9d0eddc99c9356a23a/LICENSE` |
| [libass-cmake-MIT.txt](libass-cmake-MIT.txt) | `peerless2012/libass-cmake@d3f00a43ca66e42a2c34de964b1a7dbbfa9dbc8b/LICENSE` |
| [libass-ISC.txt](libass-ISC.txt) | `libass/libass@bbb3c7f1570a4a021e52683f3fbdf74fe492ae84/COPYING` |
| [FriBidi-LGPL-2.1.txt](FriBidi-LGPL-2.1.txt) | `fribidi/fribidi@68162babff4f39c4e2dc164a5e825af93bda9983/COPYING` |
| [FreeType-LICENSE.txt](FreeType-LICENSE.txt)、[FreeType-FTL.txt](FreeType-FTL.txt) | `freetype/freetype@42608f77f20749dd6ddc9e0536788eaad70ea4b5/LICENSE.TXT`、`docs/FTL.TXT`；采用 FTL 路径 |
| [FreeType-BDF.txt](FreeType-BDF.txt)、[FreeType-PCF.txt](FreeType-PCF.txt) | 同一 FreeType commit 的 `src/bdf/README`、`src/pcf/README`，保留贡献驱动的原始版权及许可 |
| [FreeType-fthash-LICENSE.txt](FreeType-fthash-LICENSE.txt)、[FreeType-ft-hb-LICENSE.txt](FreeType-ft-hb-LICENSE.txt)、[FreeType-zlib-LICENSE.txt](FreeType-zlib-LICENSE.txt) | 同一 FreeType commit 的 `src/base/fthash.c`、`src/autofit/ft-hb.c`、`src/gzip/zlib.h` 原始许可注释；完整文件仍在源包中 |
| [dlg-BSL-1.0.txt](dlg-BSL-1.0.txt) | FreeType 嵌套子模块 `nyorain/dlg@72dfcc858c040c54a6a0b88fcb7e70ee186d3167/LICENSE` |
| [HarfBuzz-COPYING.txt](HarfBuzz-COPYING.txt)、[HarfBuzz-ms-use-MIT.txt](HarfBuzz-ms-use-MIT.txt) | `harfbuzz/harfbuzz@c3fcbffa651cea70400552f2a8bd695ad11023c1/COPYING`、`src/ms-use/COPYING` |
| [Expat-MIT.txt](Expat-MIT.txt) | `libexpat/libexpat@f9a3eeb3e09fbea04b1c451ffc422ab2f1e45744/expat/COPYING` |
| [Fontconfig-COPYING.txt](Fontconfig-COPYING.txt) | `fontconfig/fontconfig@daa175d234b8a362eedd4c18c33537cc2d19cd98/COPYING` |
| [libunibreak-LICENCE.txt](libunibreak-LICENCE.txt) | `adah1972/libunibreak@304585d8e2d63187507368d612c3d5fff1486368/LICENCE` |
| [LLVM-libcxx-LICENSE.txt](LLVM-libcxx-LICENSE.txt)、[LLVM-libcxxabi-LICENSE.txt](LLVM-libcxxabi-LICENSE.txt)、[LLVM-libunwind-LICENSE.txt](LLVM-libunwind-LICENSE.txt) | Android LLVM 项目 `97a699bf4812a18fb657c2779f5296a4ab2694d2` 的 `libcxx/LICENSE.TXT`、`libcxxabi/LICENSE.TXT`、`libunwind/LICENSE.TXT`；该 commit 与 AAR 内 `.comment` 中 r530567d 编译器标识一致 |

FreeType 必需声明：Portions of this software are copyright © 1996–2024 The FreeType Project (www.freetype.org). All rights reserved.

FreeType、Fontconfig 使用各自上游的 GitHub 镜像获取相同 commit 的源码；原始仓库分别为 freedesktop.org 的 FreeType 和 Fontconfig。完整源包保留源文件及测试资源自带的其他许可；本目录针对分发的运行时依赖，不授予上游字体/测试数据额外权利。

本项目不引入 Nextlib GPL-3.0 实现。但运行时含静态合并到 `libass.so` 的 LGPL FriBidi；仍须提供完整对应原生源码和可重建/替换共享库材料，详见 [libass 集成说明](../libass.md)。许可原文随源码和 APK 一起保留，发布时还应随 Release 附完整原生源包。

## 实验内核

[Flutter-BSD-3-Clause.txt](Flutter-BSD-3-Clause.txt) 来自固定 Flutter 3.50.0 的根 LICENSE；[FVP-BSD-3-Clause.txt](FVP-BSD-3-Clause.txt) 来自 pub.dev FVP 0.40.0 的 LICENSE。[MDK-SDK-NOTICE.txt](MDK-SDK-NOTICE.txt) 记录固定 SDK 0.40.1 的版权及官方使用类别，属于来源声明；不能替代 SDK 的适用条款或所含依赖的原许可。参见 [第三方声明](../third-party-notices.md)。
