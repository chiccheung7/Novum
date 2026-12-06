# MDK 的独立 LGPL FFmpeg 运行时

本目录固定官方 FFmpeg 提交 `464fc8c2ed53648b9ede81555921e3995d32bbe5`，单独构建 `libffmpeg.so`，供 MDK 从宿主的本机 HTTP 代理读取媒体。原始源码未修改。关闭外部库自动探测、GPL/version3/nonfree 和所有外部 TLS；保留 HTTP、TCP、文件、crypto、HLS 解复用、MediaCodec/JNI 和原生音视频/字幕解码器。真正上游 HTTPS 仍由 Android 宿主验证证书。

它与 Media3 的 `libffmpegJNI.so` 分开；不能互相改名代替。构建得到的文件仍须经过实际 MDK/Flutter 播放、字幕、轨道、seek 与失败恢复验证，不能仅凭符号表或软件解码测试宣称完成内核集成。

## 固定输入

- [FFmpeg 官方提交](https://github.com/FFmpeg/FFmpeg/commit/464fc8c2ed53648b9ede81555921e3995d32bbe5)，源码归档 SHA-256 `a83944df2ba0758a6fa23e9a9fd1d7ed5fb8ca6771e164eef064f77cf1d2a0bb`；归档为完整对应源码，包含许可。
- Android NDK **28.2.13676358**，最低 Android API **24**，ARMv7 与 ARM64，ELF LOAD 对齐 16 KB。
- `vendor/mklibffmpeg.sh` 与资源模板来自 [avbuild 固定提交](https://github.com/wang-bin/avbuild/tree/0936fa0587d9cfe193fe43a5a9e5d79af61bcbba)，逐字保留；脚本自身首行注明作者及 **MIT license**。该仓库的完整 `LICENSE` 另保留为 `vendor/LICENSE.avbuild`。脚本与模板的 SHA-256 在构建前校验。`prepare_merge.py` 只将两个链接命令的对象列表改为 response file，避免 Windows 命令行长度限制；不修改源码或导出表。
- Windows 构建使用 MSYS2 的 bash、make、curl、tar、sha256sum 和支持 C11 的原生 GCC（本次 UCRT GCC **16.2.0 Rev7**）。原生 GCC 只生成构建期表格；Android 代码全部由 NDK clang 编译。Linux/macOS 亦须原生 C11 编译器。

固定源码、编译器与配置支持重新构建；不同宿主路径或工具版本可能影响二进制字节，不承诺跨宿主逐字节相同。

## 构建与校验

在 MSYS2 shell 中运行（Linux/macOS 用对应 SDK 路径）：

```sh
export ANDROID_SDK_ROOT=D:/Novum-sdk
export NOVUM_NATIVE_JOBS=4
# Windows 可将 PYTHON 指向已安装的 Python 3 解释器。
bash tools/mdk-runtime/build.sh
```

Windows 缺少原生编译器时可安装 `mingw-w64-ucrt-x86_64-gcc`。不要把 NDK 的 `libwinpthread` 所在目录放在 UCRT GCC 目录前面；构建脚本对全部 Android 工具使用绝对路径。输出默认放入忽略目录 `.gradle/fvp-validation/mdk-lgpl/output/<ABI>/lib/libffmpeg.so`，不会自动替换 Flutter 插件或 SDK。

后续运行会核对固定输入、构建脚本、校验工具、实际配置、运行时和测试程序的 SHA-256 后复用缓存；改变构建输入或产物会重新构建。回执同时绑定 MDK 0.40.1 SDK 归档及双 ARM 原始 `libmdk.so`/`libffmpeg.so` 的固定哈希；传入 `--sdk` 时先核对这些原始库，再生成符号差异诊断。没有本地 SDK 时仍能验证独立运行时及其固定参考身份。并行任务数量不会使缓存失效。

```sh
python tools/mdk-runtime/verify.py \
  --work .gradle/fvp-validation/mdk-lgpl \
  --ndk D:/Novum-sdk/ndk/28.2.13676358 \
  --sdk .gradle/fvp-validation/mdk-0.40.1/mdk-sdk \
  --source-bundle .gradle/fvp-validation/mdk-lgpl/Novum-MDK-FFmpeg-corresponding-source.zip
```

校验包括实际配置、动态依赖、公开 API、`LIBFFMPEG` 版本节点、SONAME、16 KB LOAD 对齐及外部 TLS 痕迹。与 MDK 库字符串的对比只生成诊断差异；字符串扫描无法证明全部动态 API 契约。发布源码包应同时保留两个 ABI 的配置和此目录的构建/校验文件，并随二进制说明用户如何重建、替换独立运行时。

独立对应源码 ZIP 中的 `source/ffmpeg-<commit>.tar.gz` 是完整上游源码。离线重建时先将它复制到 `NOVUM_MDK_RUNTIME_WORK` 指定目录，再运行其中的 `tools/mdk-runtime/build.sh`；也可将源码包的 `source` 目录指定为工作目录，构建脚本会在其下创建独立的 `source`、`build` 和 `output` 子目录。必须自行提供上述固定 NDK 和宿主编译工具。

## Android 原生冒烟程序

每个 ABI 同时生成 `mdk-ffmpeg-smoke`，可在独立临时目录用 `LD_LIBRARY_PATH` 指向同目录 `libffmpeg.so` 后执行。参数为 H.264 视频 fixture、WAV 音频 fixture 和可选的本机 HTTP/HLS fixture URL。程序检查 LGPL 配置、本机媒体所需协议、TLS/HTTPS 不存在、解复用、一个软件视频帧、一个音频帧及音频 seek。它不会安装 APK、修改系统设置或接触应用数据。该程序只验证 FFmpeg 运行时，真实 MDK 播放需另行测试。
