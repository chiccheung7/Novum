# MDK Android 0.40.1 的 FFmpeg 分发核验

核验日期：2026-12-06。本文记录当前固定 SDK 的实际内容与尚未确认的来源关系；不是对上游授权范围的推定。Media3 的 FFmpeg 6.0.1 源包不能代表这份独立运行时。

## 已从 SDK 二进制核实的内容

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

目前没有完整对应源码包或明确的依赖再分发说明足以将这一项标记为完成。免费 MDK key 的说明不能自动代替 wolfSSL 的许可材料。向作者确认的补充问题已放入 [申请资料](mdk-key-request.md)；未发送任何邮件。

## 自行替换的技术路径

可优先构建不依赖 TLS 库的 LGPL FFmpeg 共享运行时：Novum 的主媒体、清单、密钥和外部字幕经过宿主 HTTP 代理，MDK 收到的是本机 HTTP 地址。应保留 HTTP/TCP、文件、crypto 和 HLS 等实际需要的协议，关闭 wolfSSL、OpenSSL、GnuTLS、其他外部 TLS 与自动依赖探测；不能用 `--disable-network`，也不能通过关闭服务器证书验证绕过 HTTPS。代理仍须独立验证真实上游的 TLS。

替换要求如下，尚未执行构建或验证：

1. 固定官方 FFmpeg 提交/归档、构建脚本、编译器和配置，保留对应许可。选择已支持的运行时版本并验证 MDK 行为；当前官方文档说明支持 FFmpeg 4.0 及以后版本，但这不保证任意精简功能集合都满足本项目。
2. 产物保持 `SONAME=libffmpeg.so`。当前 SDK 具有 `LIBFFMPEG` 符号版本节点；[固定 avbuild 合并脚本](https://github.com/wang-bin/avbuild/blob/0936fa0587d9cfe193fe43a5a9e5d79af61bcbba/tools/mklibffmpeg.sh) 导出 `av_*`、`avio_*`、`avsubtitle_*`、`avutil_*`、`avcodec_*`、`avformat_*`、`avfilter_*`、`swr_*`、`sws_*`、`swresample_*`、`swscale_*` 等公有 API。保留版本查询函数，让 MDK 选用相应结构布局；不能将本项目隐藏 FFmpeg 符号的 `libffmpegJNI.so` 直接改名代替。
3. 两个现有 ARM 库各有 1,080 个动态导出。对 `libmdk.so` 的字符串扫描得到 220 个可能的 FFmpeg 查询名称，其中 215 个出现在现有导出中；这仅用于补充检查，不能把字符串列表当成完整必需符号表。需要以实际加载、解复用、硬解/软解、音轨、字幕、seek、代理 HLS 和失败回退测试确认兼容。
4. ARM64 的 ELF LOAD 段和 APK ZIP 数据须满足 16 KB 对齐，ARMv7 保持电视兼容。替换后更新 SDK 原生输入哈希和唯一提供方校验，避免 FVP 再打包上游旧库；为新运行时提供完整对应源码、编译配置和可替换流程。

原始调查回执保存在本地忽略目录 `.gradle/fvp-validation/mdk-distribution/distribution-receipt.json`，包括两个 ABI 的完整 configure 字符串、源路径、ELF 依赖、动态导出和固定源码证据哈希；其中不含 GitHub 凭据、媒体地址或服务器 token。
