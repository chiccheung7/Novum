# 原生共享库的归属与验证

核验日期：2026-12-06。当前 Android 宿主包含 Media3、独立 FFmpeg 扩展、libass 字幕层，以及真正的 Flutter/FVP 实验播放器。不能依靠打包顺序选择同名 `.so`。

## 唯一提供者

| 库 | 最终提供者 | 打包处理 |
| --- | --- | --- |
| `libass.so`、`libasskt.so` | `io.github.peerless2012:ass-kt:0.5.1`；libass 0.17.4 | 保留原生字幕库和 JNI；构建 FVP AAR 时明确排除同名 libass 0.17.5 |
| `libc++_shared.so` | FVP 构建使用的 NDK `28.2.13676358` | 从 ass-kt AAR 移除四个 ABI 的旧 runtime；校验 FVP 实际 runtime 与指定 NDK 的库一致 |
| `libmdk.so`、`libffmpeg.so` | MDK SDK 0.40.1 | 保留 SDK 的对应 ABI，不替换为另一版本 FFmpeg |
| `libfvp.so` | FVP 0.40.0 源码，经指定 NDK 编译 | 保留实际构建输出；不把某次 Windows 构建的二进制哈希当作跨平台源码身份 |
| `libflutter.so`、`libapp.so`、`libdartjni.so` | 固定 Flutter SDK、项目 Dart module、锁定的 JNI 插件 | 随真实 Flutter/FVP 构建链进入应用 |
| `libffmpegJNI.so` | 本项目独立 Media3 FFmpeg 扩展 | 私有静态 FFmpeg/dav1d 和静态 C++ runtime；不与 MDK 交换 FFmpeg 或 C++ 对象 |

MDK 通过 `libass.so` 的 C 接口动态加载字幕库；Media3 的字幕 JNI 也通过该接口链接。两者可以各自创建独立 library/renderer/track 实例，不能交换其实例句柄。保留的 ass-kt 库覆盖 MDK 当前可发现的 23 个动态函数、MDK 原字幕库全部 50 个 `ass_*` 公共导出，以及 ass-kt JNI 需要的 19 个函数。另核对官方 [0.17.4](https://github.com/libass/libass/tree/0.17.4/libass) 与 [0.17.5](https://github.com/libass/libass/tree/0.17.5/libass) 的公共头：`ass_types.h` 完全相同，`ass.h` 仅版本宏不同，公共结构体和声明未变。

这些检查支持当前 C ABI 的共用选择，仍须在设备上验证字体、动画、选轨、跳转和释放等行为；不等于已经证明全部字幕语义或所有电视驱动兼容。保留已有字幕库也保留了 Media3 目前使用的 Fontconfig 等字体依赖，避免直接替换为另一构建后改变字体回退行为。

FVP 当前 AAR 不包含 SDK 的可选 `libdav1d.so`，不能仅因 SDK 下载包中存在该文件就宣称已集成该软件解码插件。Media3 的独立扩展使用自己的静态 dav1d，边界见 [FFmpeg 说明](ffmpeg.md)。

## 固定输入

ass-kt 原始 AAR SHA-256：

```text
1051212faf98ef956e06992b002d43cfdc81b6c60dcd32662e8d3ff52d584d65
```

MDK 官方 `v0.40.1/mdk-sdk-android.7z` SHA-256：

```text
80079993f308bcd0afb5b34421e9f4034dcefb6d901d0f31e23b8508d694630f
```

`tools/build-fvp.ps1` 固定 Flutter、FVP、MDK 和构建 NDK，并验证下载输入。根 Gradle 的 artifact transform 严格校验 ass-kt 原 AAR 后移除旧 runtime。FVP 生成工程只在 FVP 子项目的 native packaging 中排除重复 `libass.so`，因此所有传递依赖路径都消费同一个明确无重复库的 AAR。宿主 `preBuild` 的 `verifyFvpNativeArtifact` 拒绝未重建的旧 FVP AAR，并校验重新分发的 MDK 预编译库：按 ZIP 条目名排序，拼接 `条目名=SHA256\n` 后再计算 SHA-256，锁定值为：

```text
d0e0bdb912f8da5bb3826c4d3c20554e685ff47e82cd2d93a99a84517513f014
```

该集合包括四个 ABI 的 `libmdk.so`、`libffmpeg.so`，共八个预编译条目。原 SDK 中的 libass 不进入 FVP AAR；其 50 个公共函数另作为共享字幕库的兼容性检查清单保留。Android 构建使用固定 NDK 对 SDK 库剥离符号；变换锁定的是进入 FVP AAR 的这些预编译条目。Dart 重建可能改变外层 ZIP 时间戳和发布元数据，因此不把整个 FVP AAR 的哈希作为跨宿主构建锁。升级 SDK 或工具链导致这些条目变化时，必须重新检查来源、符号、许可和设备行为后更新锁，不能取消检查。

`libfvp.so` 由锁定的 FVP 源码构建。发布验证把最终 APK 中的该库与本次实际 AAR 比较，并检查它需要的 C++ 符号。共享 C++ runtime 则与指定 NDK 当前宿主提供的 `sysroot/usr/lib/<triple>/libc++_shared.so` 比较。比较前使用同一 NDK 的 `llvm-strip --strip-unneeded` 规范化，允许 AGP 的符号剥离步骤，拒绝另一个库成为提供者。

## C++ runtime 的许可来源

本次 FVP runtime 的 `.comment` 记录 Android clang 19.0.1 / `r530567e`、LLVM commit `97a699bf4812a18fb657c2779f5296a4ab2694d2`，并含 clang 18.0.1 / `r522817`、commit `d8003a456d14a3deb8054cdaa529ffbf02d9b262` 的对象标记。原 ass-kt runtime 使用 clang 19.0.0 / `r530567d`，其 LLVM 源提交同为前者，但二进制内容不同，不能混淆。

已从 Android 官方源码的上述两个固定提交核对 `libcxx/LICENSE.TXT`、`libcxxabi/LICENSE.TXT`、`libunwind/LICENSE.TXT`；六份文本均与仓库保留的对应原件一致（仅忽略换行差异）。当前 [libc++](licenses/LLVM-libcxx-LICENSE.txt)、[libc++abi](licenses/LLVM-libcxxabi-LICENSE.txt)、[libunwind](licenses/LLVM-libunwind-LICENSE.txt) 原件包含 Apache-2.0 WITH LLVM-exception 及历史许可，随应用打包；不能只保留 Apache-2.0 名称而删去历史条款。

官方固定来源示例：[LLVM 19 libc++ 许可](https://android.googlesource.com/toolchain/llvm-project/+/97a699bf4812a18fb657c2779f5296a4ab2694d2/libcxx/LICENSE.TXT)、[LLVM 18 libc++ 许可](https://android.googlesource.com/toolchain/llvm-project/+/d8003a456d14a3deb8054cdaa529ffbf02d9b262/libcxx/LICENSE.TXT)。其余组件的授权和源码提供要求见 [第三方声明](third-party-notices.md) 与 [libass 说明](libass.md)。

## APK 检查

构建真实 Release APK 后，对两种 ARM ABI 分别执行：

```powershell
python tools/verify-native-ownership.py --apk app/build/outputs/apk/release/app-arm64-v8a-release.apk --abi arm64-v8a --ndk D:/Novum-sdk/ndk/28.2.13676358 --output build/native-arm64.json
python tools/verify-native-ownership.py --apk app/build/outputs/apk/release/app-armeabi-v7a-release.apk --abi armeabi-v7a --ndk D:/Novum-sdk/ndk/28.2.13676358 --output build/native-armv7.json
```

脚本检查精确的库和 ABI 集合、重复 ZIP 条目、指定库的实际提供者、C++/ASS 必需符号，以及 ARM64 ELF LOAD 和未压缩 ZIP 条目的 16 KB 对齐。ARMv7 使用 4 KB ELF 的 SDK 库不因 64 位 Android 的页大小要求而被误判。签名、R8 后 JNI、Flutter 初始化、媒体输出和设备生命周期需另外验证。
