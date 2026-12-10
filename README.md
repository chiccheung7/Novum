# Novum

Novum 是面向 **Android TV 7.0 / API 24 及以上设备**的开源 Emby 与 UHDNow 客户端，使用 Kotlin、Jetpack Compose for TV 与 Media3。浏览、搜索、收藏、详情、选集和播放器均围绕电视遥控器设计。

登录分为选择媒体服务、选择登录方式、配置服务器和输入凭据；首次保存服务器后可直接继续登录，再次进入时复用各服务的配置。Emby 使用账号密码；UHDNow 支持手输八位登录码或账号密码。登录页各步骤共用与应用图标同源的放映机标识和路径字标；八位登录码输入区采用更宽的码格与清晰留白。页面只保留必要字段和操作，不提供手机扫码获取登录码或浏览器授权入口。登录后，UHDNow 自动播放线路优先采用 API 延迟较低的可用线路，也可以在设置中手动锁定。可安装版本及附件见 [GitHub Releases](https://github.com/chiccheung7/Novum/releases/latest)，源码版本与安装构建编号分别见 [`gradle/libs.versions.toml`](gradle/libs.versions.toml) 和 [`app/build.gradle.kts`](app/build.gradle.kts)。

UHDNow 首页 Hero 从“全库追新”选取，并补取电影或整剧简介；该列表在首页显示为“热播推荐”，排在“继续观看”之后。首页“同播”入口可凭邀请码加入房间，播放器抽屉可创建房间。房主控制片源和时间轴，各成员沿用自己的线路、音轨和字幕。内置弹幕支持自动匹配和手动选择。

播放设置提供一键下载测速，每次读取 32 MiB 并计入服务端流量，支持取消。多线程缓冲默认开启，对满足 Range 与文件一致性校验的视频使用最多三路预读，不符合条件时自动顺序读取。

播放器现已统一为 AndroidX Media3；Emby 播放计划只请求本地直连或转封装直通，客户端不请求服务器转码。字幕轨由 Media3 本地管理，ASS/SSA 使用 libass 本地渲染。

**仓库已提供 Docker 编译开发环境。** 容器安装 JDK 和 Android SDK、执行测试并生成 APK。APK 安装到 Android TV 上运行，播放使用你在应用中配置的媒体服务。

## Docker 快速构建：Windows PowerShell

### 1. 准备 Docker 与源码

安装并启动 [Docker Desktop for Windows](https://docs.docker.com/desktop/setup/install/windows-install/)，使用 **Linux containers** 和 **Docker Compose V2**。在 PowerShell 检查：

```powershell
docker version
docker compose version
docker info --format '{{.OSType}}'
```

最后一项应返回 `linux`。构建镜像和首次下载依赖需要访问 Docker 镜像源、Ubuntu 软件源、Google Android SDK、Gradle、Google Maven 和 Maven Central。

```powershell
git clone https://github.com/chiccheung7/Novum.git
Set-Location Novum
New-Item -ItemType Directory -Force .\docker-output | Out-Null
```

已有源码时，直接进入包含 `compose.yaml` 的仓库根目录。下面全部命令都在该目录执行。镜像定义为 `linux/amd64`；其他架构需要能够运行 amd64 Linux 容器。

### 2. 构建工具链镜像

先阅读 [Android SDK 条款](https://developer.android.com/studio/terms)。确认接受后，显式传入构建参数：

```powershell
docker compose build --build-arg ACCEPT_ANDROID_SDK_LICENSES=yes dev
```

镜像包含 JDK 17、Android SDK Platform 37.1、Build Tools 36.0.0 和 Platform Tools。Gradle 9.6.0 由仓库 Wrapper 下载并校验 SHA-256。默认 `dev` 镜像无需 NDK，也不要求宿主机预装 Java、Gradle、Android Studio 或 SDK。

代码修改后直接重新运行构建任务即可；修改 Dockerfile 或工具链依赖后再重建镜像。

### 3. 编译、测试与 Lint

```powershell
# 默认任务：生成 Debug APK
docker compose run --rm dev

# 执行全项目 Debug 单元测试、App Lint 与 Debug 打包
docker compose run --rm dev testDebugUnitTest :app:lintDebug :app:assembleDebug

# 需要时先清理容器工作副本，再重新打包
docker compose run --rm dev clean :app:assembleDebug
```

入口会附加 `--no-daemon --max-workers=2 --console=plain`，其余参数传给 Gradle。`--rm` 删除的是本次运行容器，工作卷和下载缓存会保留。

需要交互排查时可运行 `docker compose run --rm dev bash`。日常修改源码在宿主机完成；下次启动会重新同步源码，容器内手改的源码不会回写宿主机。

### 4. 找到构建结果

容器退出时会导出各模块的构建输出、报告与单测结果，包括失败时尽可能保留的诊断材料：

| 内容 | 宿主机位置 |
| --- | --- |
| Debug APK | `docker-output/app/build/outputs/apk/debug/app-arm64-v8a-debug.apk` |
| App 单元测试报告 | `docker-output/app/build/reports/tests/testDebugUnitTest/index.html` |
| App Lint 报告 | `docker-output/app/build/reports/lint-results-debug.html` |
| 其他模块报告 | `docker-output/<模块路径>/build/reports/` |
| XML 单测结果 | `docker-output/<模块路径>/build/test-results/` |

请以本次命令退出码和文件更新时间判断结果；输出目录可能仍有先前构建的文件。

### 5. 安装到电视

在**宿主机**使用 T-Cast 脚本推送对应电视 ABI 的 APK。电视与宿主机须在可互访的局域网。脚本使用 Platform Tools 识别 T-Cast 弹窗并核对已安装的 APK；不要直接使用 `adb install`。先将宿主机的 `ANDROID_HOME` 指向 SDK，再在 PowerShell 执行：

```powershell
$env:ADB_PATH = Join-Path $env:ANDROID_HOME 'platform-tools\adb.exe'
$tvIp = '192.0.2.10' # 改成电视的实际局域网 IP
python .\tools\tcast\tcast_push.py $tvIp .\docker-output\app\build\outputs\apk\debug\app-arm64-v8a-debug.apk
```

32 位电视改用 `app-armeabi-v7a-debug.apk`。T-Cast 通过局域网传输并发起电视安装；本地构建时可把路径换成 `app\build\outputs\apk\debug\` 下的 APK。构建容器不负责发现或连接电视。

容器使用自己的 Debug 签名，与宿主机或正式发布包可能不同；不同签名不能覆盖安装。正式发布应使用维护者保管的签名材料。

## 源码、SDK、缓存与配置

实际挂载来自 [`compose.yaml`](compose.yaml)，同步规则见 [`tools/docker/sync-excludes`](tools/docker/sync-excludes)：

| 宿主机或 Docker 卷 | 容器位置 | 用途 |
| --- | --- | --- |
| 当前仓库，只读挂载 | `/source` | 每次启动同步源文件 |
| `workspace` 命名卷 | `/workspace` | 独立工作副本及增量编译结果 |
| `gradle-cache` 命名卷 | `/gradle-cache` | Wrapper 发行包和 Gradle 依赖缓存 |
| `android-home` 命名卷 | `/home/novum` | 构建用户目录及容器 Debug 签名 |
| `./docker-output` | `/output` | 导出的 APK、AAR 和报告 |

SDK 安装在镜像内的 `/opt/android-sdk`，容器自行生成对应 `local.properties`。宿主机的 Windows SDK、`local.properties`、Gradle 缓存与签名配置不被导入工作副本；普通 Docker 构建无需改写本机 SDK 路径。

**不需要创建 `.env`，也没有必填的服务器密钥。** Emby 地址和账号在电视应用登录页配置。当前 Compose 文件从环境变量或可选 `.env` 读取 `NOVUM_UID`、`NOVUM_GID`，两者默认均为 `1000`，仅用于容器构建用户和输出文件归属。`.env` 中任意新增变量不会自动传入容器；其中的 `ANDROID_HOME` 也不会替换镜像内 SDK 配置。[Compose 变量插值规则](https://docs.docker.com/compose/how-tos/environment-variables/variable-interpolation/)

Windows Docker Desktop 通常使用默认 UID/GID 即可。Linux 用户按 [开发环境](docs/development.md#用-docker-快速准备另一台机器) 设置自己的 UID/GID，入口拒绝 `0`。入口在初始化卷后降权构建，并为复制进工作卷的 Wrapper / FFmpeg 脚本统一 LF 换行及执行权限。

镜像构建上下文只包含工具链入口文件；运行时 `/source` 挂载的是整个仓库，仓库内文件仍可被容器读取。请使用可信镜像或干净克隆，不把只读挂载当作秘密隔离边界。

默认 Compose 项目名是 `novum-dev`。同机多个克隆需统一使用不同的 `-p` 项目名，例如 `docker compose -p novum-feature run --rm dev`；同一克隆的 build、run 和 down 使用相同项目名。`dev` 与 `ffmpeg` 服务共享工作卷，应顺序运行。

查看占用可执行 `docker system df`。确需重置本项目时，`docker compose down --volumes` 会删除工作卷、Gradle 缓存和容器 Debug 签名，保留源码及宿主机 `docker-output/`。

默认输出 `arm64-v8a` 和 `armeabi-v7a` 两个独立 APK；32 位电视请安装文件名含 `armeabi-v7a` 的版本。
Media3 配置、原生依赖下载与验证边界见 [播放架构](docs/playback-engines.md)。

## Release 与可选 FFmpeg

普通 Release 构建：

```powershell
docker compose run --rm dev :app:assembleRelease
```

结果位于 `docker-output/app/build/outputs/apk/release/`。默认工作副本不导入 `keystore.properties` 或密钥，因此该流程生成**未签名 Release**，不能直接当作可安装的正式包分发。正式签名配置见 [`keystore.properties.example`](keystore.properties.example) 与 [开发环境](docs/development.md)。

仓库不包含预编译 FFmpeg AAR。需要 AC3 / E-AC3 / DTS / TrueHD 等格式的音频软解，以及硬件不支持时的 SDR 视频软解兜底，可用原生工具链镜像重建扩展：

```powershell
docker compose --profile native build --build-arg ACCEPT_ANDROID_SDK_LICENSES=yes ffmpeg
docker compose --profile native run --rm ffmpeg
New-Item -ItemType Directory -Force .\app\libs | Out-Null
Copy-Item .\docker-output\app\libs\media3-ffmpeg-decoder.aar .\app\libs\
docker compose run --rm dev
```

该镜像另含 NDK `26.3.11579264` 和 CMake `3.22.1`；AV1 扩展还需要 Python `3.10+`、Ninja 和 pkg-config。脚本固定官方 FFmpeg `6.0.1`、dav1d `1.5.5` 归档及 Meson `1.12.1` wheel 并校验 SHA-256，按源码/工具链/配置指纹复用缓存，默认只构建两个 ARM ABI。Dav1d 静态私有链接进 FFmpeg JNI，不增加独立 `.so`；旧的无 AV1 缓存不能冒充新库。AAR 不入库；校验值、可选模拟器 ABI、AV1 Main 8/10-bit SDR 与 EGL/RGBA 输出边界、版本对齐和分发要求见 [FFmpeg 扩展说明](docs/ffmpeg.md)。固定归档不等于承诺跨宿主机逐字节相同的二进制。

## 不使用 Docker 的本机构建

安装 JDK 17、Android SDK Platform 37.1 和 Build Tools 36.0.0，在本机 `local.properties` 设置自己的 `sdk.dir`，或设置 SDK 环境变量。使用仓库 Wrapper：

```powershell
.\gradlew.bat testDebugUnitTest :app:lintDebug :app:assembleDebug --max-workers=2 --console=plain
```

Linux / macOS 使用 `./gradlew` 执行相同任务。Debug APK 位于 `app/build/outputs/apk/debug/app-arm64-v8a-debug.apk`；本机 SDK、APK、私有配置及签名材料保持不入库。完整环境说明见 [开发与 Docker 编译环境](docs/development.md)。

## ASS/SSA 字幕渲染

ASS/SSA 由 libass 本地渲染，保留原作字体、定位、双语相对字号与动画；字号档位作用于整幅原生字幕缩放，不再叠加旧文字 Cue 的强制粗体、高度或双语 82% 重排。普通 SRT / WebVTT 保留原有样式控制。Media3 原生字幕使用独立 OpenGL 叠层，与视频硬解或软件 renderer 分离，不调用视频帧 Effect 链处理字幕。

ASS/SSA 字幕由 libass 在本地渲染，不再提供服务端烧录选项；字幕样式控制尽量在本机完成。接入采用 MIT 的 libass-android 适配器，未引入 GPL-3.0 Nextlib；但原生 FriBidi 的 LGPL 义务仍需遵守。普通 Docker 构建直接获取固定的原生 AAR，无需新增 NDK；源码与版本对齐、许可及原生重建流程见 [libass 说明](docs/libass.md)。

## 功能与验证范围

- 媒体库、搜索、收藏、人物作品、电影与季集详情，继续观看及观看状态同步。
- 首页推荐按媒体库、观看状态和权重抽样；支持媒体版本、音轨与字幕切换、播放线路及网络诊断。
- Media3 本地播放、媒体版本、音轨与字幕切换；平台硬件解码优先，经过审计并与 Media3 对齐的 FFmpeg 扩展仅作本地解码回退。HDR/DV 与高码率软件解码能力仍取决于设备。
- 弹幕依赖特定服务端扩展；项目未承诺已验证 Jellyfin 兼容性。应用内更新由用户检查、下载并交给 Android 系统确认安装。

当前仓库的 [Android checks 工作流](.github/workflows/ci.yml) 使用 Ubuntu / JDK 17 直接运行单测、Lint 与 Debug 打包，**没有构建或验收 Docker 镜像**。Docker 配置已有 Bash 语法、YAML 结构和模拟入口检查；容器内安装 SDK、APK / 单测 / Lint 与 FFmpeg 构建仍待具备 Docker 的机器验收。2026-12-03 已在本机完成新版 FFmpeg 两 ARM 及 x86_64 静态库、ARM AAR、扩展单测及 x86_64 真 JNI 仪器化测试；这些结果不替代 Docker 或真实电视性能/HDR 验收。

## 项目结构与文档

| 路径 | 职责 |
| --- | --- |
| `app/` | 应用入口、导航、登录、媒体库 / 搜索 / 设置及更新 |
| `core/` | 公共类型、Emby 与 UHDNow 接口、持久化、Media3、设计系统和测试辅助 |
| `feature/home/`、`feature/detail/`、`feature/player/` | 首页、详情与播放界面 |
| `benchmark/` | 设备端启动和性能基准 |
| `ffmpeg-decoder/` | 固定 FFmpeg 6.0.1 的可选音视频软解扩展源码构建工程 |
| `libass-media/` | 与项目 Media3 版本对齐的本地 ASS/SSA 适配器 |
| `tools/` | Docker 入口、品牌资源与 T-Cast 工具 |
| `docs/` | 维护文档；`docs/local/` 是 Git 忽略的本机记录 |

界面优先复用官方 Compose for TV 组件，映射及保留业务逻辑的原因见 [Android TV 原生组件复用](docs/android-tv-components.md)。从 [文档索引](docs/README.md) 查看贡献、安全、品牌资源与工作区维护说明。反馈问题时附应用版本、设备和复现步骤，移除账号、令牌、服务器及私人媒体地址。

Novum 自有代码使用 [Apache License 2.0](LICENSE)；第三方代码、字体、libass 原生依赖和可选 Media3 FFmpeg 扩展沿用各自许可。参见 [`NOTICE`](NOTICE)、[第三方声明](docs/third-party-notices.md)、[libass 许可原件](docs/licenses/README.md) 与 [Inter OFL 原件](core/designsystem/INTER-OFL.txt)。
