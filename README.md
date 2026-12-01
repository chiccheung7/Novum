# Novum

[![Android checks](https://github.com/chiccheung7/Novum/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/chiccheung7/Novum/actions/workflows/ci.yml)
[![Latest release](https://img.shields.io/github/v/release/chiccheung7/Novum)](https://github.com/chiccheung7/Novum/releases/latest)

Novum 是面向 **Android TV 7.0（API 24）及以上设备**的开源 Emby 客户端，使用 Kotlin、Jetpack Compose for TV 与 Media3，为电视遥控器设计浏览和播放体验。使用前需要自备 Emby 服务器和账号；项目不提供媒体、服务器或账号。

## 当前功能

- 首页推荐、继续观看、媒体库、搜索、收藏及人物作品浏览；电影与剧集详情、选季和选集。
- 播放进度与已看状态同步；首页推荐可选择来源媒体库及是否包含已看作品。
- 按服务端和设备能力协商直接播放、封装直传或转码；支持媒体版本、音轨和字幕切换。
- 遥控器快进退、倍速、画面比例、字幕延迟/字号/位置、音画延迟、选集与自动下一集设置。
- 播放线路选择、播放信息与媒体 Range 测速；测速结果用于当前连接诊断，不等于线路最大带宽。
- 在「设置 → 关于」手动检查 GitHub 稳定版，下载后交给 Android 系统确认安装。

推荐来自规则过滤和加权随机，不是 AI 推荐。弹幕依赖特定服务端扩展能力，并非标准 Emby 服务均支持。项目未声明已验证 Jellyfin 兼容性。

## 获取与使用

发布的 APK、校验文件和许可材料见 [GitHub Releases](https://github.com/chiccheung7/Novum/releases/latest)。源码版本以 [`gradle/libs.versions.toml`](gradle/libs.versions.toml) 的 `novum` 为准，安装构建编号以 [`app/build.gradle.kts`](app/build.gradle.kts) 的 `versionCode` 为准；它们不等同于远端最新发布状态。

登录时填写自己的服务器地址和凭据，优先使用 HTTPS。HTTP 登录会在提交凭据前请求确认。问题报告请附应用版本、设备、复现按键步骤及脱敏诊断，勿公开账号、令牌或私人媒体地址。

## 构建与开发

当前基线为 **JDK 17、Android SDK Platform 37.1、Build Tools 36.0.0**，使用仓库自带的 Gradle Wrapper。完整安装、Docker、签名与缓存说明统一见 [开发环境](docs/development.md)。

本机配置 SDK 后，在仓库根目录运行：

```sh
./gradlew testDebugUnitTest :app:lintDebug :app:assembleDebug --max-workers=2 --console=plain
```

Windows PowerShell 使用：

```powershell
.\gradlew.bat testDebugUnitTest :app:lintDebug :app:assembleDebug --max-workers=2 --console=plain
```

Debug APK 位于 `app/build/outputs/apk/debug/app-debug.apk`。Release 使用本机未跟踪的 `keystore.properties`，参考 [`keystore.properties.example`](keystore.properties.example)；缺少该配置时生成未签名 Release，不能当作已签名发布包安装。

Docker 环境已提供 [`Dockerfile`](Dockerfile) 和 [`compose.yaml`](compose.yaml)。阅读并接受 Android SDK 条款后，在仓库根目录执行：

```sh
docker compose build --build-arg ACCEPT_ANDROID_SDK_LICENSES=yes dev
docker compose run --rm dev testDebugUnitTest :app:lintDebug :app:assembleDebug
```

产物导出到 `docker-output/`。源码只读挂载，容器在独立卷内构建，SDK 与主机的 Windows 工具相互独立。Docker 用于编译和自动化检查，电视、模拟器及 ADB 调试仍在宿主机进行。本次环境没有可用的 Docker CLI，配置仅完成静态与脚本检查，尚未完成容器内构建验收；详见 [验证状态](docs/development.md#版本维护与验证状态)。

## 播放范围与可选扩展

音视频是否可播取决于片源、网络、服务器转码和设备解码能力；项目不承诺所有封装、字幕样式或音频格式均能原生播放。ASS/SSA 样式烧录依赖服务端转码。

仓库不含预编译 FFmpeg AAR。需要额外音频软解时，按 [FFmpeg 扩展说明](docs/ffmpeg.md) 或开发环境中的 Docker 原生构建流程生成 `app/libs/media3-ffmpeg-decoder.aar`。没有此扩展仍可构建 App。自动化单元测试和布局测试不能替代电视上的解码、显示及遥控实机验证。

## 源码结构

| 路径 | 职责 |
| --- | --- |
| `app/` | 应用入口、导航、登录、媒体库/搜索/设置和更新 |
| `core/common/`、`core/network/`、`core/data/` | 公共类型、Emby API、会话、仓储与持久化 |
| `core/player/` | Media3 播放、媒体轨道与音频处理 |
| `core/designsystem/`、`core/testing/` | TV 主题/共享控件与测试辅助 |
| `feature/home/`、`feature/detail/`、`feature/player/` | 首页、详情和播放器功能 |
| `benchmark/` | 设备端启动与性能基准 |
| `ffmpeg-decoder/` | 可选 FFmpeg 音频扩展的源码构建工程 |
| `tools/` | Docker 入口、品牌资源生成与 T-Cast 辅助脚本 |
| `docs/` | 项目文档；`docs/local/` 为不入库的本机维护记录 |

开发、贡献、安全、品牌工具与工作区整理说明均从 [项目文档](docs/README.md) 进入。

## 许可

Novum 自有代码使用 [Apache License 2.0](LICENSE)。第三方代码、字体和可选 FFmpeg 二进制沿用各自许可；参见 [`NOTICE`](NOTICE)、[第三方资产与许可](docs/third-party-notices.md) 和 [Inter OFL 原件](core/designsystem/INTER-OFL.txt)。
