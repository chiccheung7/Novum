# 电视播放验证记录

本记录汇总 2026-12-04 至 2026-12-05（北京时间）的开发与实机调试。正式发布基线为 `0.2.28`（versionCode `34`），当前未发布开发版为 `0.2.29-dev`（versionCode `35`）。部分历史日志来自此前的 `0.2.28-dev`；不同版本和测试修订的结果分别记录，不能将旧结果当作新包已完成同样复测或已发布的证明。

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

`0.2.28` 发布基线的主模块 1340 项测试、166 套件、11 模块全部通过，失败、错误和跳过均为 0；11 份 Release lint 报告均无 Error/Fatal。

`0.2.29-dev` 完整运行 `testDebugUnitTest lintRelease` 后，当前 1407 项测试、172 套件、11 模块通过，失败、错误和跳过均为 0；11 份 Release lint 报告无 Error/Fatal。证据为 `player-029-all-tests-lint-final.log` 与 `player-029-verification-summary.json`。其中包含失败弹窗焦点、同 URL 再次失败、重试、实际切换播放方式及片头片尾自动跳过的回归。

## MPV：已确认主线程阻塞，尚未证明 4K 连续播放性能

两份电视 ANR 分别发生在 14:58、15:36。主线程都停在 `MPVLib.getPropertyInt`，原生栈等待 `libmpv` 内部条件变量，遥控器事件超过 10 秒无法处理。真实片源日志同时显示 `OMX.MS.HEVC.Decoder` 已成功初始化，输出尺寸为 3840×2160。由此可以确认同步 JNI 调用把原生等待放大成了整个播放页无响应，不能直接归因为电视芯片性能不足。

当前 `MpvBackend` 通过 `SerialNativeBackend` 把构造、命令、Surface、属性采样和销毁放到共享串行线程。界面只读缓存快照，事件回调只排队，退出不等待原生线程。工作超过 5 秒会产生可见播放错误；队列和采样请求有界，旧媒体快照不能覆盖新媒体状态。配置使用固定上游的 `fast` profile，并降低原生日志量；用户开启的额外缩放画质设置仍显式覆盖默认值。

此前后台隔离的确定性阻塞回归覆盖阻塞构造/采样时的退出、同 worker 换代、迟到快照、Surface 顺序及采样合并；电视低分辨率测试片上的自动、兼容、软件路径也通过了原生功能测试。开发版继续补充调用完成与超时检查竞争的回归；具体新增检查以该版最终测试报告为准。

### `0.2.29-dev`：运行时画质增强及错误恢复

画质增强切换改为在现有 MPV 实例的串行 worker 上更新缩放属性，不再通过销毁、重建播放器应用开关。原生超时、队列满及 worker 不可用使用专门错误类型，不再按片源解码失败进入字幕或转码兜底。最终失败弹窗使用独立模态焦点，只提供“重试”“返回”；返回键直接离开播放页。原生内核不可用时，重试提示并使用本会话的 Media3 恢复，保留全局内核选择。真实电视上旧 native 调用若持续占用硬件资源，该恢复能否立即播放仍未验收。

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

统一弹层 7 项、状态视图 10 项、按钮契约 5 项、已有播放失败 5 项均通过；各页面返回接线及全量测试通过。最新 `testDebugUnitTest lintRelease` 总计 1426 项、173 套件、11 模块，0 失败/错误/跳过；11 份 lint 报告无 Error/Fatal。`3d025dd` 新包已通过 TCast 安装，并核对电视 APK SHA256 与本地 v7 产物一致。电视真实网络失败已显示紧凑弹层，初始聚焦重试、方向键没有漏到底层；右键移到返回后按一次 Back 即回电视桌面。线路列表不再有自动行，移到其他线路后 Back 取消，再打开仍聚焦原实际线路。

本轮本地证据：`tv-029-real-mpv-hq-timeout.log`、`tv-029-real-mpv-hq-menu.png`、`tv-029-retry-media3-info.png`、`tv-029-retry-media3-info-engine.png`、`error-navigation-targeted-tests.log`、`error-dialog-route-all-tests-lint.log`。原始日志仍保留在忽略目录，不上传。


4K Main10 受控独立进程对照进一步定位了兼容边界：Auto 标准通过 5.560 秒，Auto 增强在首帧与规格验证后 native 时钟探测超时，8.746 秒失败；两项实际均为 `mediacodec`。Copy 标准与增强分别 11.211、7.038 秒通过，实际均为 `mediacodec-copy`。完整条件、固定资产哈希与解释见 [MPV 排查说明](mpv-playback.md)。最初外置 fixture 因电视存储拒绝导致 0.059 秒准备失败，未进入解码，不计为 native 失败；改为测试 APK 自包含资产后才取得以上结果。

因此新增精确 MODEL 与 BOARD 的 Auto+增强→有效 Copy 兼容策略，标准 Auto 不变，用户保存值不变。播放页面以有效模式作为真实播放器 key，运行时 HQ 开关沿已有绝对进度、暂停与轨道交接链重建。策略及已有状态/轨道/失败/抽屉回归共 65 项通过；候选新包运行时迁移仍待实机验证。原始四项 characterization APK 与素材不改，避免用新策略掩盖旧路径的失败证据。

新增本地证据：`tv-029-4k-auto-standard-assets.log`、`tv-029-4k-autoEnhanced-assets.log`、`tv-029-4k-copyStandard-assets.log`、`tv-029-4k-copyEnhanced-assets.log`、`tv-029-network-modal-return-focus.png`、`tv-029-network-modal-back-result.png`、`tv-029-new-line-focus-moved.png`、`tv-029-new-line-focus-restored.png`。

兼容候选最新全模块 `testDebugUnitTest lintRelease`：1434 项、174 套件、11 模块通过，0 失败/错误/跳过；11 份 Release lint 无 Error/Fatal。日志为 `mpv-device-compatibility-all-tests-lint.log`。
