# MDK Android 0.40.1 的 FFmpeg 分发与替换

核验日期：2026-12-06。生产构建仅包含 ARMv7 / ARM64；构建脚本会将 FVP AAR 中这两个 ABI 的 `libffmpeg.so` 替换为 Novum 从固定官方源码重建、无外部 TLS 依赖的 LGPL 运行时。原 MDK SDK 缓存不变，`libmdk.so` 仍来自固定 SDK。FVP AAR 中的 x86 / x86_64 FFmpeg 仍为上游原库，只用于开发，不能将本文的 ARM 替换及许可结论套用于它们，也不能把含原库的模拟器产物作为此生产配置发布。

双 ARM 的构建、配置、符号与对齐检查已完成；ARMv7 独立 FFmpeg 在电视上的解复用、软解、seek 和 AES-128 HLS 冒烟验证已通过。真实 MDK/Flutter 播放、字幕与生命周期验收仍在进行，尚未确认。替换 FFmpeg 不改变 MDK 二进制自身条款；混合 Flutter 宿主的授权范围及项目 key 尚未取得作者单独确认。Media3 的 FFmpeg 6.0.1 源包不能代表此独立运行时。

## 原 SDK 调查记录：二进制实际内容

SDK 归档 SHA-256：`80079993f308bcd0afb5b34421e9f4034dcefb6d901d0f31e23b8508d694630f`，来源为 [MDK v0.40.1 Android SDK](https://github.com/wang-bin/mdk-sdk/releases/download/v0.40.1/mdk-sdk-android.7z)。

| ABI | `libffmpeg.so` 字节数 | SHA-256 |
| --- | ---: | --- |
| armeabi-v7a | 6,279,900 | `06aed29cf38a73e0223c9f5f096360c31b581245583378e0b36cfb0a8f7eaf94` |
| arm64-v8a | 8,411,968 | `c8ecbe630dee514e54b515c9e68c6431b92a5998e0070778c4c9e051d5c267f6` |

两个库都包含 `git-2026-10-25-464fc8c-avbuild`、`--enable-wolfssl`、NDK `29.0.14206865` 的编译路径，以及 `devpkgs/src/wolfssl/src/ssl.c`、`internal.c`、`tls13.c` 等源路径和 wolfSSL 错误字符串。ELF `DT_NEEDED` 只有 Android 系统库，不含独立 `libwolfssl.so`；结合上游的静态链接脚本，可确认这不是只在配置中提到而未使用的 TLS 后端。

FFmpeg 各组件自报 LGPL 2.1+，配置没有 `--enable-gpl`、`--enable-version3` 或 `--enable-nonfree`。这些标记只说明 FFmpeg 的配置，不能单独证明静态 TLS 依赖的再分发授权。二进制未找到可用于直接确认 wolfSSL 版本的版本字符串。

## 对应源码：已定位与尚缺的关系

`464fc8c` 可解析为 FFmpeg 官方提交 [464fc8c2ed53648b9ede81555921e3995d32bbe5](https://github.com/FFmpeg/FFmpeg/commit/464fc8c2ed53648b9ede81555921e3995d32bbe5)。[MDK 官方 FFmpeg runtime 文档](https://github.com/wang-bin/mdk-sdk/wiki/FFmpeg-Runtime) 明确说明使用 `wang-bin/avbuild` 构建，并支持替换运行时。

在 2026-10-25 之前最近的公开 avbuild 提交是 [0936fa0587d9cfe193fe43a5a9e5d79af61bcbba](https://github.com/wang-bin/avbuild/tree/0936fa0587d9cfe193fe43a5a9e5d79af61bcbba)。其 `config-lite.sh` 与库内的精简功能配置相符，`patches/master/0023-wolfSSL-new-TLS-backend-patch.patch` 新增 TLS 后端，`tools/mklibffmpeg.sh` 将静态 `wolfssl` 链入单个共享库。这是候选构建来源；尚无 SDK 的构建清单把全部实际补丁、avbuild 提交与该二进制一一绑定，不能把“时间最近”写成“已确认使用”。SDK README 的 SourceForge 下载地址会变化，而且当前目录已使用不同文件名，不能作为固定对应源码。

同期 `devpkgs` 候选提交 [ce43c819981bb7ca028d08d1baa4847f1136f576](https://github.com/wang-bin/devpkgs/tree/ce43c819981bb7ca028d08d1baa4847f1136f576) 将 `src/wolfssl` 固定为 [ac01707f552c611fbd135cc723b2682b3e7f80f2](https://github.com/wolfSSL/wolfssl/tree/ac01707f552c611fbd135cc723b2682b3e7f80f2)。该源码的 `wolfssl/version.h` 为 **5.9.2**，`src/ssl.c` 版权头为 GPLv3+；[LICENSING](https://github.com/wolfSSL/wolfssl/blob/ac01707f552c611fbd135cc723b2682b3e7f80f2/LICENSING) 列出 GPLv3、特定软件的 GPLv2 例外及另行商业授权渠道。列出的例外不包括 Novum、MDK 或 FFmpeg。**5.9.2 是候选源码版本，尚未直接绑定至 SDK 二进制；也未获得上游对当前静态库授权覆盖范围的确认。**

这项原 SDK 的完整对应源码及依赖再分发说明尚未补齐，因此生产 ARM 构建采用下述替代运行时。原库调查仍适用于未替换的 x86 / x86_64 开发条目。免费 MDK key 的说明不能自动代替 wolfSSL 的许可材料。向作者确认的补充问题已放入 [申请资料](mdk-key-request.md)；未发送任何邮件。

## 已实现的生产 ARM 运行时

独立工程位于 [`tools/mdk-runtime`](../tools/mdk-runtime/README.md)，固定官方 FFmpeg 提交 `464fc8c2ed53648b9ede81555921e3995d32bbe5`，完整源码归档 SHA-256 为 `a83944df2ba0758a6fa23e9a9fd1d7ed5fb8ca6771e164eef064f77cf1d2a0bb`，采用 NDK `28.2.13676358` / Android API 24。GPL、version3、nonfree、自动探测和外部 TLS 均关闭；保留 MediaCodec/JNI、系统 zlib、HTTP/TCP、文件、crypto、HLS、PNG 及原生音视频解码能力。

Novum 的主媒体、清单、密钥和外部字幕经过宿主 HTTP 代理，MDK 收到的是本机 HTTP 地址；宿主仍须验证真实上游 TLS。这种安排不关闭网络，也不关闭服务器证书校验。MDK 不应绕过宿主直接请求 HTTPS 上游；独立运行时不提供该协议。

本机当前构建的产物如下；不同宿主路径或工具差异可能改变输出字节，构建身份以固定输入、配方及本次回执共同核对：

| ABI | 字节数 | SHA-256 |
| --- | ---: | --- |
| armeabi-v7a | 8,360,144 | `74ab285fc607ebd0a9c9c6904ea462ed265aa7b554f5222c05b719165508ecd0` |
| arm64-v8a | 11,257,872 | `c45c3e6c8c958cc8d90c6d882171486f76e5ac8e9e95d9cd934a59507d760c05` |

两个库均保持 `SONAME=libffmpeg.so`、`LIBFFMPEG` 版本节点与 16 KB ELF LOAD 对齐，动态导出与原 SDK 的 1,080 项完全一致，原 SDK 中可发现的 215 个 FFmpeg 查询候选均有对应导出。合并采用固定 avbuild 脚本；本地适配只改用 response file，避免 Windows 链接命令过长。符号覆盖只证明 API 名称存在，不证明 MDK 所用结构布局、所有媒体特性或电视驱动均兼容。不能将隐藏 FFmpeg 符号的 Media3 `libffmpegJNI.so` 改名代替它。

ARMv7 在 API 30 电视上的独立原生冒烟程序已验证 H.264 视频帧、PCM 音频及 seek、本机 HTTP AES-128 HLS 的密钥和分段读取，退出码为 0。该程序不经过 MDK、Flutter 或 SurfaceView，不代表真实 MDK 连续播放、字幕、硬解、HDR/DV、轨道与资源释放测试已完成；ARM64 尚无设备播放结论。

## 重建、对应源码与替换流程

先准备 MSYS2（Windows）或对应 Unix 构建工具、原生 C11 编译器、Python 3 与固定 NDK，再从仓库根目录执行：

```sh
export ANDROID_SDK_ROOT=D:/Novum-sdk
bash tools/mdk-runtime/build.sh
python tools/mdk-runtime/verify.py \
  --work .gradle/fvp-validation/mdk-lgpl \
  --ndk D:/Novum-sdk/ndk/28.2.13676358 \
  --cache-valid
python tools/mdk-runtime/verify.py \
  --work .gradle/fvp-validation/mdk-lgpl \
  --ndk D:/Novum-sdk/ndk/28.2.13676358 \
  --source-bundle .gradle/fvp-validation/mdk-lgpl/Novum-MDK-FFmpeg-corresponding-source.zip
```

源码包包含完整上游源码归档、实际配方及本地适配、许可、两种 ABI 的配置/导出表和验证回执。离线重建及所需工具见 [工程说明](../tools/mdk-runtime/README.md)。分发包含该运行时的 ARM APK 时，须同时提供对应源码包与替换说明；这份包不能替代独立 Media3、libass/FriBidi 或 MDK 二进制各自的材料。

接着执行 `tools/build-fvp.ps1`（Windows）或 `bash tools/build-fvp.sh`（Unix）。入口先核对已有运行时的构建/校验工具、参考 SDK、配置与输出指纹，再生成源码包和完整 Flutter Maven 仓库。`package-fvp.py` 只替换生成的 FVP AAR 中两份 ARM FFmpeg，不修改 SDK 下载缓存或原始 SDK；同时写入配置、许可和配方回执，刷新 AAR、Maven module 与各校验文件。用户重建替代库后可按同一路径重新生成 FVP 仓库、宿主 APK 并自行签名安装。

宿主 `verifyFvpNativeArtifact` 拒绝原 ARM 库、未知 SDK 条目、陈旧配方、重复库与不符合协议/许可配置的替代库；最终 `verify-native-ownership.py` 继续核对 APK 实际提供者、C++/ASS 符号及 ARM64 ELF/ZIP 对齐，详见 [原生库归属](native-runtime.md)。替换后的构建验证、签名及真实播放器行为必须针对最终 APK 重新执行，不能沿用原 SDK 或独立冒烟结果。

原始调查回执保存在本地忽略目录 `.gradle/fvp-validation/mdk-distribution/distribution-receipt.json`，包括两个 ABI 的完整 configure 字符串、源路径、ELF 依赖、动态导出和固定源码证据哈希；其中不含 GitHub 凭据、媒体地址或服务器 token。
