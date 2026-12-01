# FFmpeg 音频解码扩展（可选构建组件）

[`ffmpeg-decoder/`](../ffmpeg-decoder/) 保存 Media3 FFmpeg 解码扩展的**源码构建工程**，用于生成
`app/libs/media3-ffmpeg-decoder.aar`。App 主工程平时不依赖该构建工程；只有需要
重建 AAR 时才用到。

## 它解决什么

当设备平台解码器无法处理 AC3 / E-AC3 / DTS / DTS-HD / TrueHD 时，本扩展为
Media3 提供 `FfmpegAudioRenderer` 软解兜底（平台解码器优先，解不了才用它）。
App 侧的 `OffloadRenderersFactory` 已通过 `EXTENSION_RENDERER_MODE_ON` 启用，
AAR 放进 `app/libs/` 即自动生效，无需改一行 App 代码。

## 组成（路径相对于 `ffmpeg-decoder/`）

| 路径 | 来源 | 说明 |
| --- | --- | --- |
| `decoder/src/main/java/` | AndroidX Media3 `libraries/decoder_ffmpeg` 1.11.1 | Java 包装层，Apache-2.0 |
| `decoder/src/main/jni/ffmpeg_jni.cc`、`CMakeLists.txt`、`build_ffmpeg.sh` | 同上 | JNI 包装层，Apache-2.0 |
| `build.sh` | 本项目 | 一键构建脚本（下载 FFmpeg → 编静态库 → 编 AAR → 复制到 app/libs） |
| `LICENSE_FFMPEG_LGPLv2.1.txt` | FFmpeg 项目 | FFmpeg 二进制适用的 LGPL 2.1+ 许可 |

## 一键重建

前置条件：JDK 17、Android SDK、NDK r26d（`26.3.11579264`）、CMake 3.22.1，
并设置 `ANDROID_HOME`。在**仓库根目录**执行：

```sh
bash ffmpeg-decoder/build.sh
```

Windows 可在 MSYS2 Bash 下执行，需要安装 `make`、`perl`、`diffutils`。
脚本会自动选择 Windows NDK 工具链；SDK、JDK 路径在 Bash 中使用 `/d/...` 格式。
静态库与 JNI 使用同一个 `NDK_VERSION`，JNI 显式采用 16 KB ELF 段对齐。

脚本做四件事：

1. 下载 FFmpeg `release/6.0` 分支源码到 `decoder/src/main/jni/ffmpeg/`（已存在则跳过）；该分支可能继续更新，严格复现某次产物时请记录当时的 commit
2. 用 NDK 编译 `ac3 eac3 truehd dca` 四个解码器的静态库到四个 ABI（已存在则跳过）
3. 复用根工程的 Gradle wrapper 编译出 `decoder-release.aar`
4. 复制到 `app/libs/media3-ffmpeg-decoder.aar` 并打印 SHA-256

想换解码器：改 `build.sh` 里的 `ENABLED_DECODERS`，删除
`decoder/src/main/jni/ffmpeg/android-libs/` 后重跑。`ANDROID_ABI` 实际是编译用的 Android API 级别，
不能高于 App 的 `minSdk`（24）。

单独只编译 AAR（FFmpeg 已就绪时）：

```sh
./gradlew -p ffmpeg-decoder :decoder:assembleRelease
```

## 许可边界（重要）

- Java / JNI 包装层来自 AndroidX Media3，Apache-2.0。
- FFmpeg 及其静态库按 **LGPL 2.1 或更高**授权（当前脚本未启用 `--enable-gpl`
  或 `--enable-nonfree`），完整条款见 [LGPL 原件](../ffmpeg-decoder/LICENSE_FFMPEG_LGPLv2.1.txt)。
- `ffmpeg-decoder/` 的构建脚本不改变 FFmpeg 的许可；分发含本 AAR 的 APK 时须遵守 LGPL
  的再分发要求（提供对应源码/许可声明）。这与 [第三方声明](third-party-notices.md) 的
  口径一致。
- AAR 二进制和下载的 FFmpeg 源码不入库，只入库包装层源码与构建脚本。
  当前脚本下载可变的 `release/6.0` 分支，不能保证不同时间构建的产物完全相同；
  严格复现某次发布需保存对应的 FFmpeg 源码或 commit、工具链版本和构建参数。

## 与 App 版本对齐

`ffmpeg-decoder/build.gradle.kts` 中的 `media3Version` 必须与 `gradle/libs.versions.toml`
的 `media3` 版本一致（当前 `1.11.1`）；`compileSdk`/`minSdk` 与根工程一致
（37.1 / 24）。升级 Media3 时请同步这两处。

导入的包装层与原生构建参考见 [上游来源](ffmpeg-upstream.md)。
