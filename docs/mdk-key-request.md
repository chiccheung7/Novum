# MDK 免费项目 key 申请资料

核验日期：2026-12-06。当前采用真正的 Flutter add-to-app + FVP，插件自身包含 Flutter 用户免费 key；本项目未提取该 key，也未申请或发送任何消息。以下是供项目维护者自行发送的资料与文案。

MDK 官方还为开源项目提供免费 key（可用于商业软件），需联系作者 Wang Bin。官方 README 公布邮箱为 **wbsecg1@gmail.com**；可从 [MDK 官方仓库授权说明及联系方式](https://github.com/wang-bin/mdk-sdk#license) 核实。如果联系渠道改变，以作者当前公布信息为准。不应提交服务器 token、媒体地址或签名私钥。

| 项目 | 申请信息 |
| --- | --- |
| 项目名 | Novum |
| 源码 | https://github.com/chiccheung7/Novum |
| 项目许可 | Apache License 2.0 |
| 平台 | Android / Android TV；ARMv7 与 ARM64 |
| applicationId | `com.novum.tv` |
| 用途 | Emby 客户端的媒体播放、音轨与字幕；不分发第三方媒体内容 |
| 当前结构 | Kotlin/Compose 原生宿主嵌入 Flutter module，Dart/FVP 实际管理 MDK 播放，Android SurfaceView 输出 |
| 请求 | 确认此 add-to-app 结构是否属于 Flutter/FVP 免费范围；另申请以项目 applicationId 使用的开源项目 key，便于未来原生集成 |
| 待确认 | key 对应平台/包名/有效期、发行渠道或商用限制、二进制重分发及第三方 notices 要求；SDK 自带 FFmpeg/wolfSSL 的对应源码和再分发授权；是否需要签名摘要或其他信息 |

## 中文文案

主题：Novum 开源 Android TV 客户端 — MDK 免费 key 及 Flutter add-to-app 范围确认

Wang Bin 您好，

我们正在开发开源 Android TV Emby 客户端 Novum，源码为 https://github.com/chiccheung7/Novum，项目使用 Apache-2.0 许可，Android applicationId 为 `com.novum.tv`，计划支持 armeabi-v7a 与 arm64-v8a。

目前尝试在 Kotlin/Compose 宿主中嵌入真正的 Flutter module，通过 Dart/FVP 调用 MDK，并使用 Android SurfaceView 输出视频；播放控制和遥控器界面仍由原生宿主管理。我们没有提取 FVP 中的 key 给独立原生播放器使用。

想请您确认这种 add-to-app 集成是否适用您公布的 Flutter/FVP 免费使用范围。同时希望按开源项目类别申请一个适用于 Novum Android 包名的免费 MDK key，以便明确项目授权并保留未来原生集成的可能。

请告知 key 所需信息、适用平台和包名范围、有效期，以及发布 SDK 二进制时需要保留的许可说明或其他要求。如果需要签名摘要或补充项目说明，我们可以提供。项目不分发第三方媒体内容。当前是否商业化及计划发布渠道，我们会在发送前按实际情况补充。

我们还核对到 Android SDK 0.40.1 自带 `libffmpeg.so` 标识为 `git-2026-10-25-464fc8c-avbuild`，配置启用 wolfSSL，并静态包含其代码。请提供这份运行时的完整对应源码、补丁/依赖版本和再分发许可说明，尤其是 wolfSSL 的授权覆盖范围；如果应由应用自行替换 FFmpeg，也请确认推荐构建方式。我们的本地 HTTP 代理可以承担上游 HTTPS 访问，因此可以使用不含 TLS 库的 FFmpeg 运行时。

谢谢！

Novum 项目维护者

## English draft

Subject: Novum open-source Android TV client — free MDK key and Flutter add-to-app scope

Hello Wang Bin,

We are developing Novum, an open-source Android TV Emby client:
https://github.com/chiccheung7/Novum. The project is licensed under Apache-2.0.
Its Android applicationId is `com.novum.tv`, targeting armeabi-v7a and arm64-v8a.

We are currently testing a real Flutter module embedded in a Kotlin/Compose
Android host. Dart/FVP manages MDK playback and renders video through an Android
SurfaceView. The native host retains playback controls and TV remote navigation.
We do not extract FVP's included key for use by a separate native player.

Could you confirm whether this add-to-app structure is covered by your published
free Flutter/FVP usage category? We would also like to request a free MDK key for
Novum under the open-source project category, tied to our Android applicationId,
so the project has an explicit authorization path if we later use native MDK.

Please let us know the required application information, platform/package scope,
validity period, and any license notices or redistribution conditions for shipping
the SDK binaries. We can provide a signing certificate digest or further project
details if required. Novum does not distribute third-party media content. Before
sending this request, we will add the actual commercialization status and intended
distribution channels.

We also found that Android SDK 0.40.1 bundles `libffmpeg.so` identifying itself as
`git-2026-10-25-464fc8c-avbuild`, configured with wolfSSL and containing its code
statically. Could you provide the complete corresponding source, patches,
dependency revisions, and redistribution terms for this runtime, including any
wolfSSL license coverage? If applications should replace the FFmpeg runtime,
please confirm the recommended build path. Our local HTTP proxy handles upstream
HTTPS requests, so we can use a runtime without TLS libraries.

Thank you,
Novum maintainers
