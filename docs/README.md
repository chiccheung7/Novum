# 项目文档

项目说明统一维护在 `docs/`；根目录仅保留项目 README，许可原件仍与源码资产放在原位。过期审查报告已经删除，不再建立历史文档副本。

| 文档 | 内容 |
| --- | --- |
| [项目 README](../README.md) | 当前功能、构建入口、源码结构与限制 |
| [开发与 Docker 环境](development.md) | 本机安装、容器构建、缓存、产物和验证状态 |
| [代码贡献](contributing.md) | 变更、测试、实机验证和提交要求 |
| [代码质量与性能维护](code-quality.md) | 模块审查、性能修复、回归入口和设备验证边界 |
| [工作区维护](workspace-maintenance.md) | 源码、工具链、构建结果与过时文件的整理规则 |
| [FFmpeg 音视频扩展](ffmpeg.md) | 固定 6.0.1/SHA-256 的可选 AAR 构建、SDR 视频边界、版本对齐和许可 |
| [FFmpeg 上游来源](ffmpeg-upstream.md) | 导入的 Media3 包装层与原生构建参考 |
| [Media3 播放架构](playback-engines.md) | 本地直连策略、解码回退、字幕渲染、依赖取舍与验证范围 |
| [Media3 增强](media3-enhancements.md) | 当前音频路由、直通、offload、字幕和视频边界 |
| [libass 字幕渲染](libass.md) | 原生 ASS/SSA 管道、Media3 对齐、硬件解码隔离、完整源码与许可 |
| [品牌资源](brand.md) | 图标和 TV banner 的母版与生成工具 |
| [登录流程](login-redesign.md) | 服务与方式选择、服务器配置、凭据输入和焦点返回路径 |
| [Android TV 原生组件复用](android-tv-components.md) | 官方组件与项目用途映射，以及轮播和播放器面板的保留范围 |
| [安全问题](security.md) | 敏感数据处理和漏洞报告 |
| [第三方资产与许可](third-party-notices.md) | 字体、FFmpeg、libass 和 Maven 依赖许可说明 |
| [0.2.39 发布说明](releases/v0.2.39.md) | TV 界面与遥控器、详情返回焦点、搜索语音入口、弹幕和导航修复 |
| [0.2.38 发布说明](releases/v0.2.38.md) | 顶部标签随页面滚动、左右移焦切页与 Hero 标题顺序 |
| [0.2.37 发布说明](releases/v0.2.37.md) | 固定浏览导航、遥控器确认切页和详情重复演职员崩溃修复 |
| [0.2.36 发布说明](releases/v0.2.36.md) | 960×540 TV 界面、固定标签导航、沉浸式选集与手机扫码登录码 |
| [0.2.33 发布说明](releases/v0.2.33.md) | 播放设置、同播与账户竞态修复，警告清理及依赖升级 |
| [0.2.34 发布说明](releases/v0.2.34.md) | 分步登录、分类设置入口、UHDNow 测速档位与请求归属保护 |
| [0.2.24 发布说明](releases/v0.2.24.md) | 真实 FFmpeg 视频软解与播放设置同步 |
| [0.2.23 发布说明](releases/v0.2.23.md) | 播放器、详情页、搜索与字幕体验调整 |
| [0.2.22 发布说明](releases/v0.2.22.md) | ASS 字幕高度与避让、逐作品播放标记及快进步长 |
| [0.2.21 发布说明](releases/v0.2.21.md) | 电视端交互与浏览体验优化 |
| [0.2.20 发布说明](releases/v0.2.20.md) | libass 原生字幕、播放与图片性能、数据可靠性 |
| [0.2.19 发布说明](releases/v0.2.19.md) | 上一发布版本的字幕控制与 Docker 文档更新 |
| [0.2.18 发布说明](releases/v0.2.18.md) | 历史版本的修复与验证记录 |

构建版本以代码为准：应用版本见 [`gradle/libs.versions.toml`](../gradle/libs.versions.toml)，Gradle 版本及校验值见 [`gradle-wrapper.properties`](../gradle/wrapper/gradle-wrapper.properties)，SDK 和安装版本编号见 [`app/build.gradle.kts`](../app/build.gradle.kts)。

本机路径、媒体信息、日志与密钥不应写入公共文档；测试截图和构建产物也不属于源码文档。

- [原生库归属与验证](native-runtime.md)：共享字幕库、C++ runtime 的固定来源及 APK 校验。
