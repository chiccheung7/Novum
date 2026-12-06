# MDK / Flutter FVP 接入

核验日期：2026-12-06。Novum 采用 Media3 默认播放与 Flutter/FVP 的 MDK 实验入口。本文区分已实现的桥接、上游提供的能力和仍需实机验收的项目，不以 SDK 的功能列表替代电视测试。

## 当前实现

Kotlin/Compose 宿主保留控制栏、遥控器焦点、AudioFocus、常亮、自动跳过和 Emby 播放会话。`FvpBackend` 启动真实 FlutterEngine，Dart 的 `VideoPlayerController` 经 FVP 管理 MDK；视频明确选择 `VideoViewType.platformView`，由 Android `SurfaceView` 输出。未提取 FVP 的 key 给独立原生播放器使用。

原生宿主通过 `com.novum.tv/mdk` channel 下发加载、播放/暂停、seek、速度、音量、轨道、字幕延迟和比例命令。Dart 每 500ms 及事件后回传 snapshot。命令与 snapshot 按 media generation 隔离；退出会取消准备并等待 controller 的实际 dispose。音频延迟、字幕样式、直通与画质增强本轮不开放；未知 active decoder、掉帧或缓存值保留为空。

宿主等待 `initialize` 回执后再加载媒体；Dart controller 初始化后先通知 Flutter 创建平台视图，再等待对应 Android Surface 绑定回执，未绑定时不报告 ready。重复选择已生效音轨或字幕会被去重，避免无意义的解码器 flush。FVP 本地补丁负责 Surface ready/retirement 确认和生命周期隔离，详见[模块说明](../mdk-flutter/README.md#android-surface-readiness-and-retirement-patch)。Surface 已绑定只证明输出目标存在，不等于首帧已经显示。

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
| 硬解 | 默认优先 `AMediaCodec`，再 FFmpeg 兜底；下述特定电视使用 copied MediaCodec 兼容配置 | 合成 AVC 实测日志记录 `OMX.MS.AVC.Decoder`，不能外推其他编码/设备；当前 MDK 包未提供独立 dav1d 软件解码库 |
| 视频输出 | SurfaceView 平台视图；保留 MDK 字幕合成，未静默开启直接 codec-to-Surface | 平台视图与 Flutter 自身仍有运行时、合成和内存成本，是否比 Media3 流畅要实测 |
| HDR / Dolby Vision | 上游提供 HDR 输出及多种映射、DV 处理能力 | 需验证整条解码/渲染/显示链、精度和电视实际 HDR 模式；普通 SDR 出图不能代替 HDR/DV 验收 |
| 帧率 | 沿用宿主的源帧率与实际显示模式区分、AFR 请求 | 源 FPS 不等于播放吞吐；系统没有公开的 23.976/24 Hz 模式不能由播放器凭空增加 |
| 音频 | 初始桥接开放普通播放与轨道选择 | Android DTS-HD/TrueHD 位流直通尚未实现，界面不报告已启用 |
| 缓冲 | MDK 有界预读，受控传输复用项目缓存及取消机制 | 不会自动修复上游 TLS/401；高码率、长播及网络波动效果仍需同片源比较 |

`libffmpegJNI.so` 是 Media3 的独立扩展，使用私有静态 FFmpeg；MDK 的 `libffmpeg.so` 有独立 API 和依赖，二者不能互相替用。字幕库与 C++ runtime 的最终归属应以构建校验为准。

## 2026-12-06 电视故障与有限验收

已复现的原生闪退来自 `avsync.audio='true'`：MDK 0.40.1 将该属性按整数解析，抛出未捕获的 `std::invalid_argument: stoi: no conversion` 并以 `SIGABRT` 退出；这不是可由 Dart 捕获的普通加载错误。桥接已改为字符串 `'1'`。独立 option probe 中 `audio-true` 退出码 134、`audio-one` 退出码 0，证据为本地 `.gradle/fvp-validation/mdk-option-probe-results.json` 与 `tv-latest-mdk-crash.log`。

同一台 Android 11 / API 30、32 位雷鸟电视上，默认、`legacy-yuv`、`AMediaCodec:image=0`、`AMediaCodec:async=0`、shared-context 及 FFmpeg MediaCodec 硬解路径均曾出现 PixelCopy 成功但像素全黑；播放时钟推进不能证明出图。`AMediaCodec:surface=0:copy=1` 的 copied-codec 路径完成一次 `FvpPlaybackIntegrationTest`：`Time: 54.582`、`OK (1 test)`，日志记录了 `OMX.MS.AVC.Decoder`，不是以 FFmpeg 软件解码冒充硬解。证据保存在本地忽略目录：

- `tv-mdk-copied-codec-test.log`：instrumentation 结果；`tv-mdk-copied-codec-window.log`：同期设备日志。
- `mdk-device-fixture/fixture.json`：合成素材命令和哈希；30 秒、640×360、24 fps AVC、双 AAC 音轨，内封文本字幕并另供外置 SRT。视频 SHA-256 为 `703c48df29e863b1bd3d97407cd254e34108a20c69fc48b0afff2beaa5d1a5e2`。
- 测试断言覆盖实际 SurfaceView 非黑且变化的像素、暂停、暂停中 seek、1.25 倍速命令、第二音轨选择回执、外置字幕启用/关闭及延迟命令、保留暂停位置的 reload、重复 release 和新 FlutterEngine 播放。轨道回执不代替听音、字幕字形或精确延迟测量。

生产配置的兼容门由 `MdkVideoCompatibility` 限定：仅当 DEVICE / MODEL / BOARD 任一值精确匹配 `tcl_mt5879_cn` 或 `tcl_mt5879_cn_db`、SDK 为 30、ABI 列表含 `armeabi-v7a` 且不含 `arm64-v8a` 时采用 copied MediaCodec；其他设备维持默认路径。该模式仍用硬件解码与 MDK GL 字幕合成，但增加视频帧复制成本，不能宣称零拷贝或性能改善。

随后同日重建的隔离测试 APK 包含最后一轮 Surface ready、生命周期 token、进程唯一负 Surface ID、选轨去重、`initialize` 回执及实际生产设备门。`diagnosticProfile=production` 复测为 `Time: 54.644`、`OK (1 test)`，同期日志记录 `OMX.MS.AVC.Decoder`；同包 `default` 对照仍因全黑像素而失败（17.853 秒），因此保留窄范围 copied MediaCodec 兼容门。测试 APK SHA-256 为 `fd7a2bf680f9be32d300aabb5fbd06cfc25d0f265a6a2d872bc1a34b5675c6fd`；证据为 `.gradle/fvp-validation/tv-mdk-production-policy-test.log` 和 `tv-mdk-production-policy-window.log`。

54.582 / 54.644 秒均为测试执行耗时，不是长播结论。两次测试使用相同的 30 秒低分辨率合成素材，未证明 4K、高码率、HEVC、AV1、HDR/Dolby Vision、位流直通、复杂字幕、音画同步精度或持续稳定性。生产设备门在隔离测试包中通过，不代表正式主应用 APK 或真实片源已验收；`0.2.29 / versionCode 36` 正式候选仍须绑定其最终签名 APK 和单独设备结果，不能沿用测试包的哈希或结论。

### 本机复现命令

先完成[模块构建](../mdk-flutter/README.md)并执行 `./gradlew.bat :core:player:assembleDebugAndroidTest`。测试 APK 为 `core/player/build/outputs/apk/androidTest/debug/player-debug-androidTest.apk`，须通过已批准的设备安装通道安装；它使用独立测试包，不替换主应用或账号。仅使用无凭据的本机合成素材和支持 HTTP Range 的测试服务。

当前工作站保留了忽略目录内的 `serve_mdk_fixture.py`、`motion.mp4` 和 `subtitle.srt`。在独立终端从仓库根目录启动服务，再在另一终端执行以下命令；全新检出需按 fixture 回执重新生成素材并准备同等 Range 服务，这些本机辅助文件不属于源码附件：

```powershell
python .gradle/fvp-validation/serve_mdk_fixture.py
```

```powershell
$adb = 'D:/Novum-sdk/platform-tools/adb.exe'
# 连接多台设备时，先将 ANDROID_SERIAL 设为本次获准测试的设备。
& $adb reverse tcp:18770 tcp:18770
Get-FileHash core/player/build/outputs/apk/androidTest/debug/player-debug-androidTest.apk -Algorithm SHA256
& $adb shell am instrument -w -r -e class com.novum.tv.core.player.FvpPlaybackIntegrationTest -e fixtureUrl http://127.0.0.1:18770/motion.mp4 -e subtitleUrl http://127.0.0.1:18770/subtitle.srt -e diagnosticProfile copied-codec com.novum.tv.core.player.test/androidx.test.runner.AndroidJUnitRunner
```

`copied-codec` 显式复测此前成功的诊断路径；最终验收还须将该参数改为 `production`，验证实际设备门选出的解码配置。`default` 则绕过生产设备门，便于对照默认零拷贝路径。`production` 在隔离测试包中仍可开启诊断日志，不等于已验证正式包。测试前后单独保存进程日志窗口、APK 哈希及 module build receipt；诊断日志仅可用于合成素材，发布验证附件前需检查并剔除敏感信息。

## 验证顺序

先检查 Flutter 静态分析、bridge 代次/取消/dispose 测试和双 ARM AAR，再验证宿主构建、打包依赖、签名和 ABI。实机覆盖 AVC/HEVC SDR、有声与内外字幕、prepare/seek/暂停/后台/Surface 重建/切内核/退出、主媒体失败和可选字幕失败。对相同片源、相同区间记录首帧、缓冲、CPU/PSS、音画同步和退出资源释放；HDR/DV、AV1 和直通单列。

桥接单元测试使用可控的 pending controller，能验证取消和释放回执，不能证明 MDK native decoder 或电视性能。新的电视验收结论应绑定最终 APK 的 SHA-256，不沿用旧包结果。

## 官方参考

- [Flutter add-to-app](https://docs.flutter.dev/add-to-app) 与 [Android AAR 接入](https://docs.flutter.dev/add-to-app/android/project-setup)
- [FVP 0.40.0](https://pub.dev/packages/fvp/versions/0.40.0) 与 [SurfaceView 实现](https://github.com/wang-bin/fvp/blob/master/android/src/main/java/com/mediadevkit/fvp/FvpVideoView.java)
- [MDK 0.40.1](https://github.com/wang-bin/mdk-sdk/releases/tag/v0.40.1)
- [MDK Android 解码器](https://github.com/wang-bin/mdk-sdk/wiki/Decoders#amediacodec)、[HDR](https://github.com/wang-bin/mdk-sdk/wiki/HDR)、[播放器 API](https://github.com/wang-bin/mdk-sdk/wiki/Player-APIs)
- [Flutter 性能与运行时](https://docs.flutter.dev/add-to-app/performance)
