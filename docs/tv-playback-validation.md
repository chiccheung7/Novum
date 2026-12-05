# 电视播放验证记录

本记录汇总 2026-12-04 至 2026-12-05（北京时间）的开发与实机调试。正式发布基线为 `0.2.28`（versionCode `34`），当前未发布开发版为 `0.2.29-dev`（versionCode `35`）。部分历史日志来自此前的 `0.2.28-dev`；不同版本和测试修订的结果分别记录，不能将旧结果当作新包已完成同样复测或已发布的证明。

后续 Fongmi 1.1.9 新库的首轮实机结果单列于 [MPV 整合记录](mpvrx-integration.md#2026-12-05集成回归与首轮电视结果)：4K Copy 标准与增强通过，底层 GPU Auto 的低分辨率 H.264 增强仍超时。固定候选 `4d62b62` 的真实片源失败与独立 Direct/OSD 本地功能通过另列于本文末尾，二者不能合并成生产路径或性能验收。本轮已移除 LibVLC，以下对应它的记录均为历史版本。

## 设备与安装

用户设备为雷鸟鹤 7 2024 款 75 寸。ADB 连接为 `192.168.5.25:5555`，系统报告 `tcl_mt5879_cn`、Android 11 / API 30，ABI 只有 `armeabi-v7a,armeabi`。这台电视必须安装 ARMv7 APK；机型使用的处理器能力不能代替实际系统 ABI 判断。

ADB 安装返回 `INSTALL_FAILED_VERIFICATION_FAILURE`，未修改系统安装校验开关。后续使用 `tools/tcast/tcast_push.py`，经电视自带多屏互动的正常确认入口更新，保留应用数据与登录信息。脚本已按电视 serial 选择 ADB 目标，避免电视与模拟器同时在线时误选设备；本次均显式传入 ARMv7 APK 路径。

## 历史 LibVLC：启动退出与 Surface 黑屏分别验证

本节对应移除前版本。2026-12-05 的后续开发已按用户要求移除 LibVLC、设置入口和专属验证脚本；旧报告仅证明其当时检查范围，不表示当前仍包含该内核。新 MPV 原生库的测试单独记录，不能沿用 LibVLC 的门禁结果。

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

`0.2.28` 发布基线的主模块 1340 项测试、166 套件、11 模块全部通过，失败、错误和跳过均为 0；11 份 Release lint 报告均无 Error/Fatal。

`0.2.29-dev` 早期快照 `7c4d7d5` 完整运行 `testDebugUnitTest lintRelease` 后，1407 项测试、172 套件、11 模块通过，失败、错误和跳过均为 0；11 份 Release lint 报告无 Error/Fatal。证据为 `player-029-all-tests-lint-final.log` 与 `player-029-verification-summary.json`。其中包含失败弹窗焦点、同 URL 再次失败、重试、实际切换播放方式及片头片尾自动跳过的回归；后续候选的测试数分别记录，不把这份报告视为最新候选的验证。

## MPV：已确认主线程阻塞，尚未证明 4K 连续播放性能

两份电视 ANR 分别发生在 14:58、15:36。主线程都停在 `MPVLib.getPropertyInt`，原生栈等待 `libmpv` 内部条件变量，遥控器事件超过 10 秒无法处理。真实片源日志同时显示 `OMX.MS.HEVC.Decoder` 已成功初始化，输出尺寸为 3840×2160。由此可以确认同步 JNI 调用把原生等待放大成了整个播放页无响应，不能直接归因为电视芯片性能不足。

当前 `MpvBackend` 通过 `SerialNativeBackend` 把构造、命令、Surface、属性采样和销毁放到共享串行线程。界面只读缓存快照，事件回调只排队，退出不等待原生线程。工作超过 5 秒会产生可见播放错误；队列和采样请求有界，旧媒体快照不能覆盖新媒体状态。配置使用固定上游的 `fast` profile，并降低原生日志量；用户开启的额外缩放画质设置仍显式覆盖默认值。

此前后台隔离的确定性阻塞回归覆盖阻塞构造/采样时的退出、同 worker 换代、迟到快照、Surface 顺序及采样合并；电视低分辨率测试片上的自动、兼容、软件路径也通过了原生功能测试。开发版继续补充调用完成与超时检查竞争的回归；具体新增检查以该版最终测试报告为准。

### `0.2.29-dev`：运行时画质增强及错误恢复

一般路径的画质增强切换在现有 MPV 实例的串行 worker 上更新缩放属性，不通过销毁、重建播放器应用开关；`4c61d04` 的精确设备 Auto 兼容例外会切换有效解码模式并重建，实机结果单列于下文。原生超时、队列满及 worker 不可用使用专门错误类型，不再按片源解码失败进入字幕或转码兜底。最终失败弹窗使用独立模态焦点，只提供“重试”“返回”；返回键直接离开播放页。原生内核不可用时，重试提示并使用本会话的 Media3 恢复，保留全局内核选择。真实电视上旧 native 调用若持续占用硬件资源，该恢复能否立即播放仍未验收。

每次超时的 `NovumMpvWorker` 日志只输出一次固定操作标签，例 `snapshot/get:time-pos`、`load/create`、`waiting-worker/release/destroy`。日志不包含媒体 URL、参数或属性值，便于区分阻塞发生在采样、构造还是旧代销毁；它不能直接定位驱动根因。

| 新增画质增强验证 | 结果及限制 |
| --- | --- |
| 电视 `tv-hq-original.log`、`tv-hq-test-stacks.log` | 旧测试在 90 秒限时后失败，总计 92.105 秒；主线程直接调用测试中的 `MPVLib.getPropertyString` 被阻塞。属于测试 JNI 探测未使用生产 worker 的问题，不能据此判定运行时增强修复成功或失败。 |
| 电视 `tcast-hq-native-safe.log`、`tv-hq-serialized.log` | 此前已安装安全测试包，但当时调用 ADB 报 `device offline`；后续恢复结果单独列于下方。 |
| 电视恢复后旧 EWA 整组 `tv-029-native-restored.log` | 5 项中增强与随后的 copy-back 失败；增强阻塞后共享 worker 不可用，后一项不是独立 copy-back 性能对照。软件、自动、严格 LibVLC 通过。 |
| 电视 EWA 独立进程 `tv-029-hq-probe-isolated.log`、`tv-029-hq-native-probe.log` | 两轮均失败，8.874、8.563 秒；绿色首帧与 READY 后，首次 `get:mpv-version` 超过 6 秒，Java 栈卡在 native。无网络参与，尚未到运行时 off/on。原生 backtrace 被系统拒绝要求 root，未提权。 |
| 电视分离式缩放 `tv-029-hq-separable-isolated.log` | 仅改增强为 Lanczos / Mitchell 后，完整增强单项 5.840 秒通过。 |
| 电视分离式缩放整组 `tv-029-separable-native-all.log`、`tv-029-separable-native-repeat.log` | 严格五项连续两轮通过，25.946、26.690 秒；包含属性 off/on、跳转、Surface 重建及代理资源释放。 |
| 模拟器分离式缩放 `emu-029-separable-native-all.log` | 同候选五项全部通过，22.172 秒。 |
| 模拟器 `emu-hq-runtime.log` | 新运行时增强用例首次失败，12.915 秒；失败点为释放后代理 listener 必须关闭的断言。保留此失败。 |
| 模拟器 `emu-hq-runtime-repeat.log` | 重复同一增强用例 1 项通过，14.804 秒；不能以一次重复通过消除前次释放边界失败。 |
| 开发版旧五项整组 `emu-029-native-all.log` | 5 项中 1 项失败，copy-back 第二代代理释放的旧 TCP 探测断言失败；保留历史失败。 |
| 开发版修正后五项整组 | `emu-029-retirement-all.log`、`emu-029-retirement-repeat.log` 连续两轮各 5 项全部通过，44.675、40.610 秒；包括运行时增强和严格 LibVLC 画面验证。 |

增强用例检查实际缩放属性、画面、跳转、Surface 重建和释放，并验证运行时开关不更换 engine、不重新打开受保护片源。低分辨率模拟器用例与电视真实 4K 性能是不同验证范围。

旧的释放断言只探测 TCP 连接，不能识别是否仍为同一个代理。新断言同时检查原监听器已关闭、接收及工作线程终止、资源计数归零、旧 opaque HTTP 路由不能返回媒体或重定向。生产代码修复关闭与客户端、迟到 Factory 及路由注册的竞态；未宣称通用 DataSource 的检查与 open 之间已实现原子取消。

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

片头片尾操作已并入“播放”页签，移除独立标记页签。`0.2.29-dev` 将“标记片头”“标记片尾”各自与时间和重置操作排在同一行，内核、转码方式在抽屉原位展开列表选择，不使用独立选择弹层。切内核替换播放器并沿用当前实际计划；切转码方式重新协商当前版本、绝对进度与字幕策略；重复选择当前值不重载。这些请求和状态契约有回归覆盖，电视最终交互与实际新内核播放仍需复测。

标记按服务器、账号和 `SeriesId` 共享，跨季分集共用；电影和缺失剧集元数据的条目暂按 item 保存。旧单集标记可迁移，显式清除记录防止另一集旧值复活，异步保存固定原账号归属。

开发版在全局设置与播放抽屉同时提供“自动跳过片头”“自动跳过片尾”，默认开启，使用同一 DataStore 持久设置并实时同步。标记起播不再依赖旧的固定片头秒数开关；旧功能作为“未标记时跳过固定片头”保留，受片头总开关控制。暂停、打开抽屉及播放失败时不触发自动跳过；同一片头标记只应用一次，允许用户手动回退重看片头。无效或反序标记不作为跳过位置。关闭片尾跳过仍保留正常末尾连播；没有下一集或关闭连播时，片尾标记走已完成收尾，不向不可拖动的转码流请求结尾处的新片段。

存储与 ViewModel 回归已经覆盖共享、重启、清除、账号切换及迟到计划；抽屉操作回归通过。改版后的电视实际标记、换集及重启记忆仍待核验。ClearLogo 已在真实播放控制栏显示，不能以详情页海报或仅单元测试代替该项证据。

本轮另行检查《知否知否应是绿肥红瘦》S01E03，片头、片尾均显示未设置，证据为 `tv-029-cleanup-zf-marker.png`，因此无需清理该集测试标记。这只证明检查时的标记状态，不代表已经验证整剧设置、跨集跳过或重启记忆；也不能据此声明测试偏好已恢复，偏好恢复仍待单独处理。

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
| 正式基线严格电视两轮通过 | `tv-strict-native-final.log`、`tv-strict-native-repeat.log` |
| 开发版电视旧增强测试及测试主线程阻塞 | `tv-hq-original.log`、`tv-hq-test-stacks.log` |
| 开发版安全测试安装及 ADB 离线 | `tcast-hq-native-safe.log`、`tv-hq-serialized.log` |
| 开发版模拟器增强首次失败与重复通过 | `emu-hq-runtime.log`、`emu-hq-runtime-repeat.log` |
| 开发版旧整组释放断言失败 | `emu-029-native-all.log` |
| 开发版修正后原生五项连续两轮通过 | `emu-029-retirement-all.log`、`emu-029-retirement-repeat.log` |
| 开发版全模块测试与 Release lint | `player-029-all-tests-lint-final.log`、`player-029-verification-summary.json` |
| 真实服务器转码不可用 | `tv-real-media3-force.log` |
| 真实片源规格及直连方式截图 | `tv-force-real-info.png` |
| 播放页 ClearLogo 截图 | `tv-play-clearlogo.png` |


## 2026-12-05 补充：真实 4K 与统一失败弹层

`12128d1` 的 ARMv7 release 开发包已通过 TCast 安装，并核对电视 APK SHA256 与本地产物一致。真实《信号》S01E01、3840×2160、HEVC、SDR、29.97 fps、约 15 Mbps、MKV，在 MPV 自动解码和增强开启的设置下仍出现原生等待超时。日志确认硬解已创建并报告 10 bit 输出，随后 `snapshot/get:dwidth` 超时；这个标签表示当时等待的 API，不足以定位是属性读取、GPU 导入还是驱动内部等待。无 Novum FATAL；同一份系统日志里其他 TCL 进程的异常不能计为本应用闪退。

点击重试后，PID 18549 仍存活，信息抽屉确认当前内核为 Media3，并已恢复变化的画面和字幕。不过实际视频解码器显示 `ffmpeg-Lavc60.3.100-video.hevc`、软件解码；不能用此结果证明硬件解码资源已释放，或 4K 已连续流畅。下一轮 Auto 标准模式先遇到 TLS 失败，没有进入有效解码对照；随后 Copy 实际显示 `mediacodec-copy` 并恢复变化画面，运行时开启增强也继续出图。Copy 输出丢帧仍增长，不能按流畅验收。

后续 UI 修改将网络/页面加载失败与播放失败统一为季选择同款独立模态 Dialog，初始聚焦重试，Back 及返回按钮只导航一次；非重试错误保留禁用重试并聚焦返回。长消息可滚动，标题和按钮保持可达。线路列表已去掉自动行，实际自动结果在去重、展示排序之前解析；没有结果时只聚焦可用行，不虚构“当前”。

`3d025dd` 的统一弹层 7 项、状态视图 10 项、按钮契约 5 项、已有播放失败 5 项均通过；各页面返回接线及全量测试通过。该候选的 `testDebugUnitTest lintRelease` 总计 1426 项、173 套件、11 模块，0 失败/错误/跳过；11 份 lint 报告无 Error/Fatal。`3d025dd` 新包已通过 TCast 安装，并核对电视 APK SHA256 与本地 v7 产物一致。电视首页真实网络失败已显示紧凑弹层，初始聚焦重试、方向键没有漏到底层；右键移到返回后按一次 Back 即回电视桌面。线路列表不再有自动行，移到其他线路后 Back 取消，再打开仍聚焦原实际线路。这些是 `3d025dd` 的首页弹层与线路选择证据，不替代后续候选的播放稳定性验证。

本轮本地证据：`tv-029-real-mpv-hq-timeout.log`、`tv-029-real-mpv-hq-menu.png`、`tv-029-retry-media3-info.png`、`tv-029-retry-media3-info-engine.png`、`error-navigation-targeted-tests.log`、`error-dialog-route-all-tests-lint.log`。原始日志仍保留在忽略目录，不上传。


4K Main10 受控独立进程对照进一步定位了兼容边界：Auto 标准通过 5.560 秒，Auto 增强在首帧与规格验证后 native 时钟探测超时，8.746 秒失败；两项实际均为 `mediacodec`。Copy 标准与增强分别 11.211、7.038 秒通过，实际均为 `mediacodec-copy`。完整条件、固定资产哈希与解释见 [MPV 排查说明](mpv-playback.md)。最初外置 fixture 因电视存储拒绝导致 0.059 秒准备失败，未进入解码，不计为 native 失败；改为测试 APK 自包含资产后才取得以上结果。

`4c61d04` 当时新增精确 MODEL 与 BOARD 的 Auto+增强→有效 Copy 兼容策略，标准 Auto 不变，用户保存值不变。播放页面以有效模式作为真实播放器 key，运行时 HQ 开关沿已有绝对进度、暂停与轨道交接链重建。策略及已有状态/轨道/失败/抽屉回归共 65 项通过；该候选的后续实机状态交接及恢复标准直出后的失败见下节。原始四项 characterization APK 与素材不改，避免用新策略掩盖旧路径的失败证据。

受控 4K 对照的本地证据：`tv-029-4k-auto-standard-assets.log`、`tv-029-4k-autoEnhanced-assets.log`、`tv-029-4k-copyStandard-assets.log`、`tv-029-4k-copyEnhanced-assets.log`。`3d025dd` 首页弹层与线路选择的截图为 `tv-029-network-modal-return-focus.png`、`tv-029-network-modal-back-result.png`、`tv-029-new-line-focus-moved.png`、`tv-029-new-line-focus-restored.png`，保留原候选归属。

`4c61d04` 兼容候选全模块 `testDebugUnitTest lintRelease`：1434 项、174 套件、11 模块通过，0 失败/错误/跳过；11 份 Release lint 无 Error/Fatal。日志为 `mpv-device-compatibility-all-tests-lint.log`。该候选产物及其验证记录保持独立归档，不用后续候选覆盖。

### `4c61d04`：状态交接已观察，标准直出恢复后未通过

该候选 ARMv7 release 开发包已通过 TCast 安装；电视 APK SHA256 为 `677cdcb659271d9bd90d66c908f166b13f0abf18b4275d5daaa3f45a81ed47d3`，与本地产物匹配。测试进程 PID 为 32726。兼容条件只认 `Build.MODEL=tcl_mt5879_cn` 与 `Build.BOARD=tcl_mt5879_cn_db` 同时精确匹配；实测 `Build.HARDWARE=mt9952` 不用于扩大匹配范围。

| 操作与状态 | 实际硬解与可观察结果 |
| --- | --- |
| Auto、关闭增强，播放后于 45:04 暂停 | 实际 `mediacodec`；记录韩语 `ko` 音轨和简中 SRT 字幕 |
| 暂停时开启增强 | 仍为 45:04 暂停、相同画面；音轨和字幕保留，实际变为 `mediacodec-copy` |
| 主动恢复播放，再主动暂停 | 画面变化，进度从 45:04 推进到 45:17；未把这段主动播放误算为恢复位置偏移 |
| 暂停时关闭增强 | 仍为 45:17 暂停、相同画面；`ko` 与简中 SRT 保留，实际恢复 `mediacodec` |
| 再恢复 HQ 关闭的标准 Auto 播放 | 随后发生 HTTP/2 传输错误及 codec 重开，最终原生 `snapshot/get:dwidth` 超时，显示错误弹层；完整运行验收未通过 |

全局解码选择保持 Auto。暂停状态下本轮已能取得实际硬解统计；不能仅根据抽屉选择项推定生效。日志另有旧 codec 停止/释放、新 codec 初始化和 `start err:0`，关闭增强后的实例记录到首视频输出，证明实际重建，并非只改变开关文案或旧实例缩放参数。初始化过程中存在中间实例的停止/释放，不简化为一次创建完成。

早期三份限定日志截至 18:15:00 未检出 MPV 原生超时，但已有 18:12:23.068 的受保护媒体请求错误。后续 `tv-029-4c-standard-resumed.log` 新增 18:20:41.094 的同类错误，均为 `ERROR_CODE_IO_UNSPECIFIED(2000)`，release mapping 还原 cause 为 `HttpDataSourceException` → HTTP/2 `StreamResetException(PROTOCOL_ERROR)`。截图修改时间显示：第一次在 HQ 开启后恢复播放截图 18:12:15.692 之后、再次暂停截图 18:13:02.536 之前；第二次在 HQ 关闭后恢复截图 18:20:37.528 之后。两次均先报错、后停止 codec，不能归为 HQ 开关瞬间的正常退出，也不能从现有日志断言重置由哪一方发起。

18:20:41.401 codec 停止，18:20:44.041 重新初始化并成功启动，18:20:46.411 记录首视频输出；18:20:55.468 随后 `snapshot/get:dwidth` 超时，报 `ERROR_CODE_TIMEOUT(1003)`。测试者没有手动点击重试、没有切到 Media3，出现的是恢复标准直出后的实际错误弹层。这一新失败推翻“精确设备只在增强时回拷即可完成闭环”的结论。所检查的 PID 32726 限定日志没有 Java FATAL、native fatal signal、Novum ANR、TLS 异常或 HTTP 401/403；未见这些错误不能抹去已记录的 HTTP/2 错误和 MPV 超时。时间先后也不等于已证明两类错误的因果，更不能据此归因于纯芯片性能不足或并行缓冲。

取消过滤的只读检查显示，整个代理退休时先置 `closed` 再取消源，错误回调还检查播放器的 `closed` 和媒体 attempt 代次；已退休实例有双层过滤。当前异常码为 `PROTOCOL_ERROR`，不是 `CANCEL`。现有日志可以确认错误被仍活动的播放器代次接收，但没有逐请求标识，尚不能证明对应 socket 是当前正在使用的读请求，或排除同代理中已被 native 放弃的旧请求；未据此确认取消过滤代码缺陷。

当前只保留切换时进度、暂停、轨道曾正确交接，以及 HQ 开启回拷曾短时恢复出图的观察，不将 `4c61d04` 记为完整运行验收通过。`fa2f64e` 随后实现同一精确型号+板型的 Auto 全时有效 Copy，以及播放专用的受限 HTTP/2→HTTP/1.1 恢复；该包已构建、安装并核对哈希，但 fresh 实机仍失败，见下文。暂停截图中的丢帧 0 不构成性能证据；此前 Copy 呈现丢帧增长、长期音画同步及同条件并行缓冲开关吞吐 A/B 继续保留为未验收。本轮《知否》S01E03 的两项标记均未设置，无需清理；测试偏好恢复仍待单独核验。

标准直出超时后另行验证了新失败弹层：方向键可将焦点移到“返回”，按一次 Back 回到《信号》详情，没有触发底层退出播放确认。该项是错误交互的功能证据，不将它作为播放稳定通过的依据。

本地截图：`tv-029-4c-actual-paused.png`、`tv-029-4c-hq-on-paused-position.png`、`tv-029-4c-hq-on-tracks.png`、`tv-029-4c-hq-on-hwdec.png`、`tv-029-4c-hq-on-resume-first.png`、`tv-029-4c-hq-on-after-resume-paused.png`、`tv-029-4c-hq-off-paused-position.png`、`tv-029-4c-hq-off-tracks.png`、`tv-029-4c-hq-off-hwdec.png`、`tv-029-4c-standard-resume.png`、`tv-029-4c-standard-after-resume.png`、`tv-029-4c-failure-return-focused.png`、`tv-029-4c-failure-back-stable.png`。限定日志：`tv-029-4c-auto-before-hq.log`、`tv-029-4c-hq-on-verified.log`、`tv-029-4c-hq-off-verified.log`、`tv-029-4c-standard-resumed.log`。均位于忽略目录 `.gradle/mpv-validation/`；原始日志不随文档发布。

### `4c61d04` 的 Media3 短期对照

另在旧候选 `4c61d04` 上进行同片源 Media3 短期对照（PID 3532），实际解码器为 `OMX.MS.HEVC.Decoder`，观察到硬解画面与进度从 45:24 推进到 47:38，之后画面仍变化，最终主动暂停。一份累计样本为 dropped 40、rendered 6094，不能从单点计算持续帧率。限定日志未检出应用 FATAL/native signal、Novum ANR、`PROTOCOL_ERROR`、原生超时或 `error_code`；这只是此窗口内的对照，不证明长期稳定，也不能证明后续 MPV/HTTP 恢复候选已生效。

本地证据为 `tv-029-4c-media3-baseline-start.png`、`tv-029-4c-media3-baseline-later.png`、`tv-029-4c-media3-baseline-decoder.png`、`tv-029-4c-media3-baseline-drops.png`、`tv-029-4c-media3-baseline-end.png`、`tv-029-4c-media3-baseline-paused.png` 与 `tv-029-4c-media3-baseline.log`，仍仅保留在忽略的本地证据目录。

### `fa2f64e`：全时 Copy 与播放协议恢复

精确设备的 Auto 全时有效 Copy 已实现，保存的全局选择仍为 Auto；HQ 开关只更新同一 Copy 实例的缩放，不再导致有效解码模式切回直出。其他设备、近似型号/板型及显式 Copy/Software 选择不变。该调整没有修复零拷贝路径本体；已构建的 `fa2f64e` fresh 实机仍发生粗粒度 event 超时，不能记录为运行验收通过。

播放专用 `Http2RecoveryDataSource` 已实现：默认保留受保护 HTTP/2 协商，仅对一次逻辑 GET 中的 `PROTOCOL_ERROR` 提供一次 HTTP/1.1 恢复；部分续传必须验证强 ETag、同 URI/总长、Range 和 identity 编码，并携带 `If-Match`。HTTP 401/403、TLS、普通超时和取消均不触发该恢复，失败响应 metadata 与取消/代次隔离合同保留。新取消修订同时跟踪 open/read 在途代次，覆盖 open 内部读取和响应采样与 close 的竞态；只有退休工作的运行时异常按中断处理，活动请求的真实运行时错误仍抛出。具体边界见 [MPV 排查说明](mpv-playback.md)。

`fa2f64e` 最终定向回归 53 项通过：22 项合同、5 项本地真实 TLS 集成、20 项 Range、6 项代理回归，0 失败/错误/跳过，18 秒，证据为 `http2-recovery-open-cancellation-tests.log`；该定向范围不包含 Release 构建或实机恢复。上述改动不属于 `4c61d04`，不覆盖其失败事实、产物或归档；两类错误的因果关系、持续 4K 表现和网络吞吐仍未确定。

候选 `fa2f64e` 已完成全模块 `testDebugUnitTest lintRelease`：1461 项测试、176 套件、11 模块通过，0 失败/错误/跳过；11 份 Release lint 报告无 Error/Fatal。最终日志为 `http2-recovery-final-full-checks.log`，耗时 1 分 37 秒，709 项任务中 51 项执行、658 项 up-to-date。该包后续构建、安装与实机结果单列如下；`4c61d04` 的 1434 项历史报告保持原归属。

### `fa2f64e` fresh 实机失败与同进程重试

`fa2f64e` 已完成干净 app Release 构建（1 分 50 秒）、双 ABI 签名/16K zipalign/LibVLC 136 类 JNI 门禁，并通过 GitHub API 同步精确源码提交 `fa2f64e7726ef23e24b20359f9abeee43f5d7be8`，没有创建正式 tag 或 Release。TCast 安装后电视 ARMv7 APK 的 SHA256 为 `5331a13205ed131f24a87a32e5c4ff3aefb2186fa4f70733c3507d22a769ffbb`，与本地包一致；以下是该包的实机失败记录。

fresh 进程 PID 5114 先将全局内核从 Media3 切到 MPV，保留 Auto、关闭 HQ，在同一《信号》S01E01 真实 4K 片源续播 51:28。19:33:39.121 实际 `OMX.MS.HEVC.Decoder` 以 3840×2160 启动，19:33:42.171 日志出现 ByteBuffer/image-data、10 bit 输出；这些强烈支持回拷路径，但未捕获直接的 `hwdec-current` 值，不能把设置或输出形式冒充实际属性采样。19:33:44.640 发生原生 `operation=event` 超时，错误码 1003，故 `fa2f64e` 完整运行验收仍失败。

该 PID 的限定初始失败日志没有 StreamReset、协议恢复日志、TLS 异常、应用 FATAL/native signal 或 Novum ANR。它没有证明真实 HTTP/2→HTTP/1.1 恢复已成功，也不能把此次原生超时归因网络或 GPU；粗粒度 `event` 标签尚不能指出内部哪次调用阻塞。

随后点击重试，在同一 PID 5114 成功切到 Media3；实际解码器为 `OMX.MS.HEVC.Decoder` 硬解，韩语 `ko` 与简中 SRT 一并恢复。这证明本次同进程重试可用，不保证长期稳定、全部旧原生资源已释放或 MPV 已恢复，更不是吞吐提速结论。

本地证据为 `tv-029-fa-install.log`、`tv-029-fa-auto-start.png`、`tv-029-fa-auto-info-first.png`、`tv-029-fa-initial-failure.log`、`tv-029-fa-retry-media3-engine.png`、`tv-029-fa-retried-media3.log`，仍在忽略目录 `.gradle/mpv-validation/`。原始日志可能包含敏感媒体 URL，不复制或发布；安全结果另存于该候选归档的 `tv-validation-summary.json`。

### 下一候选：只细化事件诊断，自动化已通过

下一候选只细化事件阶段诊断：为 FILE_LOADED、sub-add、END_FILE、eof 增加固定阶段标签，并记录字幕总数/序号，以区分粗粒度 `event` 内的等待位置。不改变超时阈值或原生命令行为；这些计数和标签没有证明字幕是根因，也没有修复性或性能结论。本轮诊断变更已取得下列独立自动化结果；它仍未构建或实机验证，不沿用 `fa2f64e` 的 1461 项报告。

该诊断候选独立定向 19 项通过（Diagnostics 4 项、Serial 15 项），0 失败/错误/跳过，18 秒，日志为 `mpv-event-subtitle-diagnostics-tests.log`。随后完整 `testDebugUnitTest lintRelease`：1463 项测试、176 套件、11 模块通过，0 失败/错误/跳过；11 份 Release lint 无 Error/Fatal。最终日志为 `mpv-event-diagnostics-full-checks.log`，耗时 2 分 10 秒，709 项任务中 64 项执行、19 项来自缓存、626 项 up-to-date。该结果仅验证诊断与既有自动化合同；构建、固定标签在真实等待中的定位效果及电视实机仍待验证，不构成字幕根因或 MPV 修复证明。

## `4d62b62`：新库真实片源与独立 Direct 实验

本节对应固定源码 `4d62b623629c3f902ee2db6b3c21eaaddf449950` 的 ARMv7 Release，
APK SHA-256 为 `af1e2f5800a595619a7c1ed2cfaf962bfd821540210e1c04ac48f9c23fe91e1d`，
经 TCast 安装并核对；其双 ARM 产物分别通过新版 MPV 57 方法 JNI/cohort 等静态门禁。
这不是后续工作树修订或当前 HEAD 的完整验收，既有历史失败与各自归档保持原归属。

北京时间 2026-12-05，PID 8915 的可用日志覆盖 20:55:51.123–21:19:36.472，首次
file-loaded 为 21:03:47.248、外部字幕 1 条。HQ 关闭时真实 4K 信息页直接显示
`vo=gpu`、`hwdec-current=mediacodec-copy`、decoder-drop 0、缓存约 2 秒、网络瓶颈否。
21:06:31→21:07:52，output-drop 1067→1629，约 81 秒增加 562；没有从此反推精确
render FPS。该网络标志和 decoder-drop 0 不能排除呈现掉帧或之后的网络错误。

HQ 在暂停时开启，暂停意图保留，恢复后画面曾继续；后来约 205 KB/s 与 spinner 并存。
21:18:46.097 出现受保护媒体读取错误 2000，原因是 HTTP/2
`StreamResetException(INTERNAL_ERROR)`，已用 Release R8 mapping 核对。
21:18:52.012 再次 file-loaded 不等于协议恢复成功，限定日志未见 recovery started/completed。
该 PID 窗口未检出 native worker timeout、TLS/401/403、FATAL/native fatal 或 ANR；
这不抵消已发生的 I/O 错误。HQ 后续关闭、UI 正常退出后 force-stop，不记为连续 HQ 通过。
安全摘要位于 ignored 的 `.gradle/mpv-validation/tv-029-4d-real-summary.json`，不发布原始
媒体日志、地址或凭据。

独立本地 `direct4kWithOsd` 使用另一测试 APK，SHA-256 为
`613a71ad55a6f133564c7ccaab013232d028ce928577828dcebeb60fed213033`。
其 `vo=mediacodec_embed` 与 `hwdec=mediacodec` 严格断言通过，JUnit 为 `OK (1 test)`、
8.792 秒；exercise 8025 ms，native warning 0、stalled false。固定低复杂度 4K Main10
SDR 无音频片段配本地 SRT，18 张 PNG 已还原、哈希回读并由操作者视检：绿底字幕
on/off/restored 和透明 OSD 正确，红色暂停点为 12.0 秒，蓝色恢复点为 23.0667 秒。

它是普通源码集之外的 raw-JNI harness，不经过生产播放器工厂，不启用生产 Direct 入口，
也不改变精确 TCL 的 Auto 有效 Copy 保护。仅覆盖本地路由、像素/OSD、时钟、跳转与清理，
不证明真实网络、鉴权、吞吐、复杂片源、长期音画同步或性能提升。测试日志及像素结果在
ignored 的 `.gradle/mpvrx-reference/direct-harness/`；完整配置与断言见
[MPV 整合记录](mpvrx-integration.md)。真实片源的掉帧和 I/O 失败、首轮 GPU Auto 超时
均未被这一单项通过消除。
