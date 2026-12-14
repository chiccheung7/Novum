# Novum

Novum 是用遥控器操作的 Android TV 影音客户端。连接 Emby、Jellyfin 或 UHDNow 后，可以浏览媒体库、搜索和收藏作品、选择剧集、同步观看进度。也可以直接接收手机投送的媒体。

[下载安装包](https://github.com/chiccheung7/Novum/releases) · [使用指南](docs/services.md) · [界面设计](docs/android-tv-components.md) · [开发文档](docs/README.md)

## 开始使用

- **安装**　支持 Android TV 7.0 及以上版本。按电视系统架构选择 `arm64-v8a` 或 `armeabi-v7a`。更新内容见[最新发布说明](https://github.com/chiccheung7/Novum/releases/latest)。
- **登录**　Emby、Jellyfin 使用服务器地址和账号密码。UHDNow 也可使用八位登录码。日历、同播和线路测速仅在 UHDNow 下提供。
- **投屏**　DLNA 投屏默认开启，可在「设置 → 播放设置」关闭。保持 Novum 在前台，用同一可信局域网内的手机选择 **Novum TV**。电视需要能直接访问媒体地址。
- **播放**　Media3 优先使用设备硬解，支持切换音轨和字幕。ASS/SSA 由本地 libass 渲染，部分格式可用可选的 FFmpeg 扩展软解。详情见[解码与性能](docs/playback-engines.md)。

Jellyfin 和 DLNA 仍需在真实服务器、手机与电视上验证兼容性。UHDNow 测速会使用账户流量，结果表示所选线路的单连接下载速度。

## 界面方案

首页首焦在「立即播放」，按上进入导航，按下进入「继续观看」。在本地浏览器打开[界面截图集](docs/ui-preview-current/index.html)，或下载仓库后打开[播放控制预览](docs/ui-preview-current/osd-interactive.html)。用方向键移动，回车确认，Esc 返回。两者均使用演示数据。

## 开发

准备 JDK 17 和 Android SDK 37.1 后，在仓库根目录运行以下命令。Linux 和 macOS 使用 `./gradlew`。

```powershell
.\gradlew.bat :app:assembleDebug
```

`app/` 负责入口、导航、设置和投屏，`core/` 提供数据、网络、播放与设计系统，`feature/` 包含首页、详情和播放器。测试、Docker、设备安装与可选扩展见[构建指南](docs/development.md)。

Novum 自有代码采用 [Apache-2.0](LICENSE)。字体、原生库和第三方代码见 [NOTICE](NOTICE) 与[第三方声明](docs/third-party-notices.md)。
