# MDK / Flutter FVP 接入

核验日期：2026-12-06。Novum 采用 Media3 默认播放与 Flutter/FVP 的 MDK 实验入口。本文区分已实现的桥接、上游提供的能力和仍需实机验收的项目，不以 SDK 的功能列表替代电视测试。

## 当前实现

Kotlin/Compose 宿主保留控制栏、遥控器焦点、AudioFocus、常亮、自动跳过和 Emby 播放会话。`FvpBackend` 启动真实 FlutterEngine，Dart 的 `VideoPlayerController` 经 FVP 管理 MDK；视频明确选择 `VideoViewType.platformView`，由 Android `SurfaceView` 输出。未提取 FVP 的 key 给独立原生播放器使用。

原生宿主通过 `com.novum.tv/mdk` channel 下发加载、播放/暂停、seek、速度、音量、轨道、字幕延迟和比例命令。Dart 每 500ms 及事件后回传 snapshot。命令与 snapshot 按 media generation 隔离；退出会取消准备并等待 controller 的实际 dispose。音频延迟、字幕样式、直通与画质增强本轮不开放；未知 active decoder、掉帧或缓存值保留为空。

所有主视频、HLS 子请求与外置字幕沿用 `NativeMediaProxy`。MDK 只接收无凭据的 opaque loopback URI，服务器 token、真实片源地址和原始 native 错误不进入 bridge snapshot。可选字幕失败不能把主视频标成网络故障。

构建固定以下输入，Dart 传递依赖另见 `mdk-flutter/pubspec.lock`：

| 输入 | 固定版本或标识 |
| --- | --- |
| Flutter | 3.50.0，官方 tag commit `ab2912035e160d9cad6306df307576da6128ebdb` |
| FVP | 0.40.0，pub archive SHA-256 `1ee9df424ace41988c2e10ed01f35b170d9ef00c62330acd1b97f007ca56ec99` |
| MDK Android | 0.40.1，archive SHA-256 `80079993f308bcd0afb5b34421e9f4034dcefb6d901d0f31e23b8508d694630f` |
| 本地模块 | `com.novum.tv.novum_mdk_flutter:flutter_release:1.0`，ARMv7 / ARM64 Release |
| Native 编译工具链 | NDK 28.2.13676358、CMake 3.22.1；SDK 自带二进制另按 ABI / 符号验证 |

构建入口和 bridge 协议见 [模块说明](../mdk-flutter/README.md)。插件 AAR、Flutter embedding、引擎 ABI AAR 和 Dart AOT 必须按生成的 Maven POM 一起消费，不能只复制模块 AAR。当前 `.android` 和产物均为本地生成，不纳入源码。

## 授权与免费 key

MDK 官方为开源项目和其他非商业用户提供向作者取得免费 key 的类别；Flutter 用户的 key 已包含在插件中。开源项目和 Flutter 类别均允许商业软件。FVP 包装层的 BSD 许可与 MDK 本体授权应分别保留，不能用包装层许可替代 SDK 条款。[MDK 授权说明](https://github.com/wang-bin/mdk-sdk#license)、[FVP 许可](https://github.com/wang-bin/fvp/blob/master/LICENSE)

Novum 目前采用真实 Flutter add-to-app。公开条款未细化原生宿主混合结构的范围，申请信因此同时请求作者确认这种结构，并按 Apache-2.0 开源项目申请包名 key。申请资料和中英文文案见 [MDK key 申请资料](mdk-key-request.md)；本次未联系作者、未发送申请。

## 工程约束与性能边界

| 项目 | 已采用的方式 | 验收边界 |
| --- | --- | --- |
| 电视 ABI | MDK archive 含 ARMv7 和 ARM64，Release 模块同时构建两者 | 雷鸟电视是 API 30、32 位进程，必须安装 ARMv7 包验证出图和音频 |
| Native 库共存 | 显式处理 `libass.so` 与 `libc++_shared.so` 唯一归属，校验输入和必要符号 | 不通过 `pickFirst` 随意选库；最终 APK 还需验证库的来源和 ARM64 16 KB 对齐 |
| 硬解 | FVP decoder 优先序为 `AMediaCodec`，再 FFmpeg / dav1d 兜底 | 仍依赖电视解码器；不能增加芯片不支持的 profile、位深或格式，也不能据优先序宣称已测 active decoder |
| 视频输出 | SurfaceView 平台视图；保留 MDK 字幕合成，未静默开启直接 codec-to-Surface | 平台视图与 Flutter 自身仍有运行时、合成和内存成本，是否比 Media3 流畅要实测 |
| HDR / Dolby Vision | 上游提供 HDR 输出及多种映射、DV 处理能力 | 需验证整条解码/渲染/显示链、精度和电视实际 HDR 模式；普通 SDR 出图不能代替 HDR/DV 验收 |
| 帧率 | 沿用宿主的源帧率与实际显示模式区分、AFR 请求 | 源 FPS 不等于播放吞吐；系统没有公开的 23.976/24 Hz 模式不能由播放器凭空增加 |
| 音频 | 初始桥接开放普通播放与轨道选择 | Android DTS-HD/TrueHD 位流直通尚未实现，界面不报告已启用 |
| 缓冲 | MDK 有界预读，受控传输复用项目缓存及取消机制 | 不会自动修复上游 TLS/401；高码率、长播及网络波动效果仍需同片源比较 |

`libffmpegJNI.so` 是 Media3 的独立扩展，使用私有静态 FFmpeg；MDK 的 `libffmpeg.so` 有独立 API 和依赖，二者不能互相替用。字幕库与 C++ runtime 的最终归属应以构建校验为准。

## 验证顺序

先检查 Flutter 静态分析、bridge 代次/取消/dispose 测试和双 ARM AAR，再验证宿主构建、打包依赖、签名和 ABI。实机覆盖 AVC/HEVC SDR、有声与内外字幕、prepare/seek/暂停/后台/Surface 重建/切内核/退出、主媒体失败和可选字幕失败。对相同片源、相同区间记录首帧、缓冲、CPU/PSS、音画同步和退出资源释放；HDR/DV、AV1 和直通单列。

桥接单元测试使用可控的 pending controller，能验证取消和释放回执，不能证明 MDK native decoder 或电视性能。新的电视验收结论应绑定最终 APK 的 SHA-256，不沿用旧包结果。

## 官方参考

- [Flutter add-to-app](https://docs.flutter.dev/add-to-app) 与 [Android AAR 接入](https://docs.flutter.dev/add-to-app/android/project-setup)
- [FVP 0.40.0](https://pub.dev/packages/fvp/versions/0.40.0) 与 [SurfaceView 实现](https://github.com/wang-bin/fvp/blob/master/android/src/main/java/com/mediadevkit/fvp/FvpVideoView.java)
- [MDK 0.40.1](https://github.com/wang-bin/mdk-sdk/releases/tag/v0.40.1)
- [MDK Android 解码器](https://github.com/wang-bin/mdk-sdk/wiki/Decoders#amediacodec)、[HDR](https://github.com/wang-bin/mdk-sdk/wiki/HDR)、[播放器 API](https://github.com/wang-bin/mdk-sdk/wiki/Player-APIs)
- [Flutter 性能与运行时](https://docs.flutter.dev/add-to-app/performance)
