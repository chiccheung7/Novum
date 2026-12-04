# 电视播放验证记录

本记录面向正式版本 `0.2.28`（versionCode `34`），汇总 2026-12-04（北京时间）的开发与实机调试。部分历史日志来自此前的 `0.2.28-dev`，不能把它们当作正式包已完成同样复测或已发布的证明。记录区分代码回归、原生测试片验证和真实服务器播放；未完成项须在新一轮实测后更新。

## 设备与安装

用户设备为雷鸟鹤 7 2024 款 75 寸。ADB 连接为 `192.168.5.25:5555`，系统报告 `tcl_mt5879_cn`、Android 11 / API 30，ABI 只有 `armeabi-v7a,armeabi`。这台电视必须安装 ARMv7 APK；机型使用的处理器能力不能代替实际系统 ABI 判断。

ADB 安装返回 `INSTALL_FAILED_VERIFICATION_FAILURE`，未修改系统安装校验开关。后续使用 `tools/tcast/tcast_push.py`，经电视自带多屏互动的正常确认入口更新，保留应用数据与登录信息。脚本已按电视 serial 选择 ADB 目标，避免电视与模拟器同时在线时误选设备；本次均显式传入 ARMv7 APK 路径。

## LibVLC：启动退出与 Surface 黑屏分别验证

旧 release 切入 LibVLC 时，日志出现 `FindClass(org/videolan/libvlc/MediaPlayer$Title) failed`，随后 `JNI_OnLoad` 失败，LibVLC 主动退出进程。该 AAR 没有附带所需 consumer rules，release 收缩删除了由原生代码按名称查找的 Java API。普通 Java 异常捕获不能修复这类原生库载入失败。

`core/player/consumer-rules.pro` 现在保留 LibVLC API 及描述符引用的类。`tools/verify-libvlc-release.py` 对照固定的 LibVLC 3.7.8 AAR 检查真实 DEX 类定义、成员及原生库中的 JNI 类引用。当前 ARMv7、ARM64 两个 release APK 均保留全部 136 个上游类，检查均通过。电视上的新版也已成功初始化 LibVLC，不再出现同一缺类退出。

屏幕取样改为 `UiAutomation.takeScreenshot()`，检查合成后的实际画面，并要求窗口有焦点、Surface 有效及播放时钟推进。最新断言在每个阶段要求至少 3 次连续绿色取样、跨越至少 350 ms，并且该区间的原生时钟变化至少 250 ms，避免把重建事务完成前的瞬间旧帧当作新 Surface 已持续出图。原始 Surface 的 `PixelCopy` 在这台电视上曾返回成功却与实际显示的绿色画面不一致，现只作失败诊断。

Surface 重建还有独立问题：视频时钟和解码计数继续增长时，合成画面仍可能变黑。当前恢复实现等待旧 native Vout 退出后再绑定新 Surface；测试保留字幕 Surface 与视频 Surface 的四轮重建。

| 已运行检查 | 结果及限制 |
| --- | --- |
| 历史电视 `tv-native-worker.log` | 旧快速取样断言下 4 项通过，10.966 秒，包含 LibVLC 重建和 MPV 三种解码模式。 |
| 历史模拟器 `emu-vlc-retire-isolated.log` | 旧快速取样断言下 LibVLC 单项通过，3.695 秒。 |
| 历史模拟器 `emu-native-worker-retry.log` | 旧快速取样版重复测试有 1 项失败：LibVLC 在 `cycle-0.video` 出现黑色合成画面。保留此失败，不能只选择通过记录。 |
| 模拟器 `emu-strict-vlc-diag.log` | 新连续取样断言下 4 项通过，16.572 秒。 |
| 模拟器 `emu-strict-vlc-diag-repeat.log` | 同一版再次运行，4 项通过，16.539 秒。 |
| 电视 `tv-strict-native-final.log` | 新连续取样断言下 4 项通过，14.75 秒。 |
| 电视 `tv-strict-native-repeat.log` | 同一版再次运行，4 项通过，14.445 秒。 |

新严格版本已在模拟器和 ARMv7 电视分别连续两轮通过，覆盖每轮四次字幕及视频 Surface 重建。它比旧的单次命中取样提供更强的持续出图证据，不能据此宣称所有设备上的重建竞态均已解决，也不能外推真实 4K 播放性能。

本轮主模块 1340 项测试、166 套件、11 模块全部通过，失败、错误和跳过均为 0；11 份 Release lint 报告均无 Error/Fatal。

## MPV：已确认主线程阻塞，尚未证明 4K 连续播放性能

两份电视 ANR 分别发生在 14:58、15:36。主线程都停在 `MPVLib.getPropertyInt`，原生栈等待 `libmpv` 内部条件变量，遥控器事件超过 10 秒无法处理。真实片源日志同时显示 `OMX.MS.HEVC.Decoder` 已成功初始化，输出尺寸为 3840×2160。由此可以确认同步 JNI 调用把原生等待放大成了整个播放页无响应，不能直接归因为电视芯片性能不足。

当前 `MpvBackend` 通过 `SerialNativeBackend` 把构造、命令、Surface、属性采样和销毁放到共享串行线程。界面只读缓存快照，事件回调只排队，退出不等待原生线程。工作超过 5 秒会产生可见播放错误；队列和采样请求有界，旧媒体快照不能覆盖新媒体状态。配置使用固定上游的 `fast` profile，并降低原生日志量；用户开启的额外缩放画质设置仍显式覆盖默认值。

11 项确定性阻塞回归全部通过，包括阻塞构造/采样时的退出、同 worker 换代、迟到快照、Surface 顺序及采样合并。电视低分辨率测试片上的自动、兼容、软件路径也通过了原生功能测试。

这些结果不证明真实 4K 片源已经流畅。若原生调用永久阻塞，超时只能保持界面可响应，无法安全强制终止该 JNI 调用或释放它占用的硬件解码器。退出后切回 Media3 是否能立即恢复、长时间丢帧增量和音画同步，仍须同片源实机确认。当前没有依据把底层等待进一步确定为单一 GPU、音频输出或其他驱动问题。

## 片源帧率与显示刷新率

本次实际检查的《知否知否应是绿肥红瘦》S01E03 版本为 3840×2160、HEVC、SDR、25.00 fps、约 17.2 Mbps、MP4。它与用户提到的约 23.99 fps 版本不能视作同一份编码文件，须按所选版本比较。

电视 `Display.supportedModes` 只向应用公开以下模式：

| modeId | 分辨率 | 刷新率 |
| --- | --- | --- |
| 1 | 1920×1080 | 50 Hz |
| 2 | 1920×1080 | 约 60 Hz（原当前模式） |
| 3 | 1920×1080 | 100 Hz |
| 4 | 1920×1080 | 约 120 Hz |

这表示 Android 显示 API 的公开模式，不等于片源解码尺寸，也不能据此断言电视物理面板只有 1080p。信息抽屉应分别显示片源 fps 与系统报告的实际显示模式 Hz。

原模式选择只在分辨率不足时工作，当前尺寸足够便跳过了独立刷新率匹配。代码现已补上同分辨率模式选择，按开关及倍速重新计算，并协调 Media3 与手动 Surface 提示。纯策略回归覆盖该电视的四种模式：25 fps 可请求 50 Hz，23.976/24 fps 可请求 120 Hz。23.976→120 是近似整数倍，不能标为精确 119.88 Hz。

修复后的电视 `tv-display-after-match.txt` 已显示 `PRIORITY_APP_REQUEST_REFRESH_RATE` 收到 50 Hz 请求，但更高优先级的 `PRIORITY_TCL_CUSTOM_RATE` 同时把最小、最大刷新率都限制为 60 Hz。`DisplayDeviceInfo` 和基础显示信息仍为 60 Hz；同一份 dump 的应用覆盖信息还出现 120 Hz。这证明应用请求已到达系统，也说明框架不同层的报告可能不一致，不能把窗口请求或应用侧反馈等同于物理面板已经切换。

信息抽屉已接入“帧率匹配”状态：关闭、片源未知、无兼容模式、请求值与系统仍报告值，以及“系统报告目标 … Hz”。“系统报告目标”仅表示公开 `Display.mode` 反馈与目标一致，并非对面板时序的独立测量。应用保留真实系统报告，不伪造 23.976 Hz 或 4K 输出，也不通过修改电视全局策略绕过这个 60 Hz 限制。

## 转码拒绝、网络与缓冲

真实片源已复现强制转码不可用：服务器返回 `transcodingSupported=false`，且没有转码 URL。客户端保持 Media3，采用直连计划，PID 23474 未退出；随后画面、字幕继续变化，信息抽屉显示“直连播放”。已移除因转码回退便无条件切入 LibVLC 的逻辑。

这次证据覆盖“服务器没有提供转码能力或地址”的实际路径，不能替代所有 HTTP 拒绝场景的电视验证。HTTP 400/500 回退及 401/403 终止行为另有仓库回归测试。此前真实请求曾出现 TLS 中断及 HTTP 401；当前能出图也不代表整条线路已持续稳定。

Media3 真实播放仍频繁等待网络缓冲，画面间歇推进不能当作连续流畅播放结论。本次没有完成同片段、同线路、同设置的并行缓冲开关吞吐对照，因此没有可报告的提速比例。并行预取的身份校验、取消和资源预算契约见 [parallel-buffering.md](parallel-buffering.md)。

## 片头片尾与 ClearLogo

片头片尾的四个设置/清除操作已并入“播放”页签，移除独立标记页签。标记按服务器、账号和 `SeriesId` 共享，跨季分集共用；电影和缺失剧集元数据的条目暂按 item 保存。旧单集标记可迁移，显式清除记录防止另一集旧值复活，异步保存固定原账号归属。

存储与 ViewModel 回归已经覆盖共享、重启、清除、账号切换及迟到计划；抽屉操作回归通过。改版后的电视实际标记、换集及重启记忆仍待核验。ClearLogo 已在真实播放控制栏显示，不能以详情页海报或仅单元测试代替该项证据。

## 本地证据索引

以下文件位于被忽略的 `.gradle/mpv-validation/`，只用于本机调试，不随源码提交或直接对外发布。原始日志可能含服务器信息，发布前必须另行脱敏。

| 证据 | 文件 |
| --- | --- |
| 电视公开显示模式及请求后的厂商限制 | `tv-display.txt`、`tv-display-after-match.txt` |
| 两次 MPV ANR 堆栈 | `tv-dropbox-anr.txt` |
| ARMv7 / ARM64 JNI 检查 | `vlc-jni-worker-v7.json`、`vlc-jni-worker-v8.json` |
| 历史电视原生功能测试（旧快速取样） | `tv-native-worker.log` |
| 历史模拟器重复失败与单项通过 | `emu-native-worker-retry.log`、`emu-vlc-retire-isolated.log` |
| 新严格模拟器两轮通过 | `emu-strict-vlc-diag.log`、`emu-strict-vlc-diag-repeat.log` |
| 真实服务器转码不可用 | `tv-real-media3-force.log` |
| 真实片源规格及直连方式截图 | `tv-force-real-info.png` |
| 播放页 ClearLogo 截图 | `tv-play-clearlogo.png` |

