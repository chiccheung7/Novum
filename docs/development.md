# 开发与 Docker 编译环境

构建基线核对日期：2026-12-06。以下版本来自当前代码和 `.github/workflows/ci.yml`；升级时以这些文件为准。文末 Docker 历史检查保留原日期。

## 当前构建基线

| 工具或组件 | 项目当前值 | 配置位置 |
| --- | --- | --- |
| JDK | 17 | CI、各模块 `jvmToolchain(17)` |
| Gradle | 9.6.0 | `gradle/wrapper/gradle-wrapper.properties`（含 SHA-256） |
| Android Gradle Plugin | 9.5.0 | `gradle/libs.versions.toml` |
| Kotlin | 2.4.21 | 版本目录、根 `build.gradle.kts` |
| Android SDK Platform | `platforms;android-37.1` | 各模块 `compileSdk`、CI |
| Android SDK Build Tools | `36.0.0` | CI、Dockerfile 的安装包参数 |
| Android 最低版本 | API 24 | 各模块 `minSdk` |
| 可选 FFmpeg NDK / CMake | `26.3.11579264` / `3.22.1` | `ffmpeg-decoder/` |
| 可选 FFmpeg 源码 | 官方 `6.0.1` 归档，固定 SHA-256 | `ffmpeg-decoder/build.sh`、[扩展说明](ffmpeg.md) |
| AV1 静态解码依赖 | 官方 dav1d `1.5.5` 归档，固定 SHA-256 | `ffmpeg-decoder/build_dav1d.py` |
| Dav1d 构建工具 | Python `3.10+`、Meson `1.12.1`（固定 wheel SHA-256）、Ninja、pkg-config | Ninja 可使用 SDK CMake `3.22.1` 附带版本；[扩展说明](ffmpeg.md) |

不需要单独安装系统 Gradle。Wrapper 从 Gradle 官方地址下载对应发行包并校验 SHA-256；
如所处网络无法访问官方发行站，可在本机改为可信镜像，但必须保留版本和校验值。

## 本机构建

当前开发分支使用真实 Flutter/FVP 模块提供 MDK 实验内核，Media3 保持默认。版本号与构建编号分别以版本目录和 `app/build.gradle.kts` 为准。历史发布产物固定保存，不由后续开发覆盖。

编译宿主前先安装固定 Flutter `3.50.0`，按照 [模块说明](../mdk-flutter/README.md) 执行 `tools/build-fvp.ps1`（Windows）或 `tools/build-fvp.sh`（Linux），生成本地 Maven 仓库。该步骤需要插件的 NDK/CMake 与网络依赖，生成物不入 Git。CI 先执行相同模块检查/构建，再运行下述主工程任务。

准备 JDK 17 和上述 Android SDK 包；在本机 `local.properties` 中设置 `sdk.dir`，
或设置适用的 Android SDK 环境变量。不要将机器路径、签名配置或密钥提交到 Git。

Windows PowerShell：

```powershell
.\gradlew.bat :app:assembleDebug
.\gradlew.bat testDebugUnitTest :app:lintDebug :app:assembleDebug --max-workers=2 --console=plain
```

Linux / macOS：

```sh
./gradlew :app:assembleDebug
./gradlew testDebugUnitTest :app:lintDebug :app:assembleDebug --max-workers=2 --console=plain
```

Flutter 模块已构建后，宿主编译无需重新编译其 native 依赖或重建 Media3 FFmpeg；`app/libs/media3-ffmpeg-decoder.aar` 是未入库的
可选本地二进制。没有该 AAR 时仍可构建 App，但 Media3 不具备本扩展的音频/视频软件兜底，
实际兼容能力还取决于设备和具体输出链路。需要 Media3 本地软解时按下文重建扩展；
本扩展的视频输出是 SDR EGL/YUV（8-bit）及 RGBA8 回退，不应当作 HDR/DV 软件输出支持。

## 用 Docker 快速准备另一台机器

现有 Docker 镜像是 Android 宿主的编译和检查环境，未自动安装 Flutter 或生成其 Maven 仓库。当前分支从干净源码构建时，必须先在容器工作副本准备 Flutter/NDK 并运行模块构建；`tools/docker/sync-excludes` 不导入宿主机的 build 目录。下列命令描述宿主工具链，不能替代模块前置步骤。

产物为 APK / 测试报告。Android Studio、电视设备、
模拟器、ADB 调试和画面验收仍在宿主机进行。

前提：已安装并启动 Docker，支持 Linux 容器与 Docker Compose v2，能够访问 Google
Android SDK、Gradle、Google Maven 和 Maven Central。建议给 Docker 至少 8 GB 内存，
首次下载 SDK、依赖与缓存还需预留数 GB 磁盘。镜像指定 `linux/amd64`，因为采用的
Linux Android 工具链面向 x86-64；ARM 宿主需要 Docker 的 amd64 模拟支持，速度会降低。

先阅读并同意 [Android SDK 许可条款](https://developer.android.com/studio/terms)。
只有在构建者确认接受后，才执行下面带许可参数的命令；默认不传参数会拒绝构建镜像。

在仓库根目录运行（PowerShell / Bash 均可）：

```sh
docker compose build --build-arg ACCEPT_ANDROID_SDK_LICENSES=yes dev
docker compose run --rm dev
```

默认执行 `:app:assembleDebug`。与 CI 对齐的检查命令：

```sh
docker compose run --rm dev testDebugUnitTest :app:lintDebug :app:assembleDebug
```

入口默认增加 `--no-daemon --max-workers=2 --console=plain`，可继续附加 Gradle 参数。
可交互检查容器中的工作副本：

```sh
docker compose run --rm dev bash
```

编辑代码应在宿主机进行；容器每次启动会重新同步源文件，容器内的源码改动不会回写宿主机。

Linux 上首次运行前，设置输出文件的 UID / GID：

```sh
export NOVUM_UID="$(id -u)"
export NOVUM_GID="$(id -g)"
mkdir -p docker-output
```

容器入口仅在初始化工作卷时使用 root，随后以该 UID / GID 构建；默认均为 1000，
不接受 0。Windows / macOS 的 Docker Desktop 通常无需设置这两个值。
请从普通开发用户运行上述 Linux 命令。

## 文件与缓存如何处理

- Docker 构建上下文仅包含 Dockerfile 与 `tools/docker/`，镜像不包含源码、SDK 的
  Windows 副本、签名密钥、`.git` 或本机 Gradle 缓存。
- 运行时将当前仓库只读挂载到 `/source`，再按 `tools/docker/sync-excludes` 同步到
  独立 `/workspace` 卷。`local.properties`、`keystore.properties`、密钥目录、
  `.env`、主机构建目录等不进入工作副本。容器仅在自己的工作副本写入 Linux SDK 路径，
  并统一 Wrapper / FFmpeg 脚本的换行与执行权限。
- `/source` 是整个仓库的只读挂载；仓库内本地文件依然能由容器进程读取。因此仅使用
  自己信任的本项目镜像，或在干净的源码克隆中运行。
- Gradle 缓存、工作副本和用户目录分别使用 Compose 命名卷，重复运行可复用下载、
  编译结果与 debug 签名。它们与主机 SDK、全局 Gradle 缓存相互独立。
- 各模块 `build/outputs`、`build/reports`、`build/test-results` 会在退出时导出到
  `docker-output/` 的相同相对路径，失败时也尽可能导出诊断报告。默认 APK 为
  `docker-output/app/build/outputs/apk/debug/app-arm64-v8a-debug.apk`。
- 输出目录和工作卷会保留先前产物；是否成功请以本次命令退出码和报告时间为准。
  `docker compose run --rm dev clean :app:assembleDebug` 可先清理容器工作副本中的构建结果。
- `dev` 与 `ffmpeg` 服务共享工作卷，请顺序运行，避免同时写入同一套 Gradle / 原生构建目录。
- Compose 默认项目名为 `novum-dev`。同机使用多个源码克隆时，为每个克隆统一指定
  不同的项目名，例如 `docker compose -p novum-feature run --rm dev`；该克隆的 build、run
  和 down 命令均使用相同的 `-p` 值，避免共用工作卷和 debug 签名。
- 此环境默认用于 debug、测试、lint 和无本机签名的 release 构建；正式签名仍按单独的
  发布流程处理。容器的 debug 签名也可能与主机不同，覆盖安装已签名 APK 可能失败。

默认无需 `.env`。当前 Compose 只插值 `NOVUM_UID` / `NOVUM_GID`（默认均为 `1000`）；
可选 `.env` 用于这两个配置，其他变量不会自动传入容器。无需在其中填写 Emby 地址、
账号或 Windows SDK 路径；Emby 在应用登录页配置，容器 SDK 固定安装在 `/opt/android-sdk`。
SDK 许可仍通过上述显式 `--build-arg ACCEPT_ANDROID_SDK_LICENSES=yes` 参数传入。

产物安装使用宿主机的 Platform Tools / ADB，连接与授权由设备完成，步骤见
[README 的电视安装说明](../README.md#5-安装到电视)。容器不承担电视、模拟器或 Emby 服务的运行。

查看空间占用用 `docker system df`。确实需要重置本项目容器缓存时再执行：

```sh
docker compose down --volumes
```

该命令删除本项目的三个命名卷，包括容器内的 debug 签名；保留仓库和宿主机
`docker-output/`。不要使用全局 `docker system prune` 来代替项目清理。

## 可选：在容器内重建 FFmpeg 音视频扩展

原生工具链另设 `ffmpeg` target / Compose `native` profile，不增加日常镜像的 NDK 负担。
FFmpeg 的源码、许可和解码器范围见 [扩展构建说明](ffmpeg.md)。

```sh
docker compose --profile native build --build-arg ACCEPT_ANDROID_SDK_LICENSES=yes ffmpeg
docker compose --profile native run --rm ffmpeg
```

成功后，AAR 导出到 `docker-output/app/libs/media3-ffmpeg-decoder.aar`。
将它复制回宿主机的 `app/libs/`，再启动普通 App 构建：

```powershell
# Windows PowerShell
New-Item -ItemType Directory -Force app/libs | Out-Null
Copy-Item docker-output/app/libs/media3-ffmpeg-decoder.aar app/libs/
docker compose run --rm dev
```

```sh
# Linux / macOS
mkdir -p app/libs
cp docker-output/app/libs/media3-ffmpeg-decoder.aar app/libs/
docker compose run --rm dev
```

此 AAR 保持不入库。脚本固定下载官方 FFmpeg `6.0.1`、dav1d `1.5.5` 归档和 Meson `1.12.1`
wheel 并核对 SHA-256，默认构建
`armeabi-v7a` 与 `arm64-v8a`，显式参数可增加模拟器 ABI。静态库缓存按源码归档、
NDK/API、ABI、解码器配置和脚本指纹验证；旧音频库不会跳过新增视频与 swscale 的构建。
源码及原生缓存保留在工作卷，本机下载目录由同步规则排除。归档校验值、只编原生库的
`--native-only` 入口和可选 ABI 命令见 [扩展说明](ffmpeg.md)。固定源码不意味着跨工具链
逐字节复现历史 AAR；发布仍需记录对应源码、构建参数和产物 SHA-256，并遵守各组件许可。

## 版本维护与验证状态

Dockerfile 固定了 JDK 大版本、SDK Platform、Build Tools、命令行工具下载编号，以及
NDK / CMake 版本。命令行工具包校验值来自 Google 官方仓库的 `cmdline-tools;23.0`
Linux 元数据。JDK 基础镜像标签、apt 包和部分 SDK 包仍可能更新；此配置不承诺
所有时间点生成完全相同的镜像。升级项目 SDK / JDK 时须同步 Dockerfile 和 CI。

2026-12-01 在当前 Windows 主机完成了 Bash 语法和 Compose YAML 结构检查，核对了
Google 官方命令行工具元数据与 Gradle 9.6.0 官方 SHA-256。此主机没有可用的 Docker CLI，
因此尚未执行 `docker compose config`、镜像构建、容器内 APK / 单测 / lint 或 FFmpeg 全量编译；
另一台机器首次使用时应执行上面的 CI 检查命令完成端到端验收。

另外完成了 13 项 Bash 语法和入口边界检查，覆盖任务参数、失败退出码、导出错误、
原生构建分派和源码/工作目录冲突。该检查使用记录型 rsync 替身与模拟构建脚本，
只验证启动逻辑，不等同于真实文件同步、镜像或 Android 构建验证。

2026-12-03 在 Windows 本机完成 FFmpeg 6.0.1 两 ARM 与 x86_64 静态库重建、
ARM AAR、扩展 JVM 单测及 x86_64 真 JNI 仪器化测试。其验证范围和 Docker 检查不同，
不代表已完成容器镜像或真实电视的播放性能、色彩与 HDR/DV 验收。

参考：[sdkmanager](https://developer.android.com/tools/sdkmanager)、
[Google SDK 仓库元数据](https://dl.google.com/android/repository/repository2-1.xml)、
[Compose 服务配置](https://docs.docker.com/reference/compose-file/services/)、
[Gradle Wrapper](https://docs.gradle.org/current/userguide/gradle_wrapper.html)。
