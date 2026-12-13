# 弹幕性能与刷新率控制修订（2026-12-13）

本轮处理弹幕位移不连续、换集或调节配置后旧任务继续消耗 CPU，以及应用主动刷新率请求在电视上无效的问题。播放器保留硬件 SurfaceView 输出，显示刷新率由电视系统处理。

## 弹幕时钟

旧覆盖层虽然使用 `withFrameNanos`，但又把帧时间取整为毫秒，以相邻更新至少相差 16 ms 为条件。这会跳过部分显示帧；直接读取播放器位置还会把播放器位置采样的台阶带到弹幕横移上。

对旧门控公式做 10 秒理想等间隔帧回调模拟，得到以下更新频率：

| 模拟显示帧回调频率 | 旧门控位置更新次数/秒 |
| ---: | ---: |
| 72 Hz | 36 |
| 90 Hz | 45 |
| 120 Hz | 60 |
| 144 Hz | 48 |

这些数值是旧公式的模拟结果，不是电视实际渲染 FPS，也不代表面板输出、视频解码或本次修改后的实机性能。

新实现的 `DanmuPlaybackClock` 每个显示帧按经过时间和播放速度插值，再用播放器实测位置校正。正常采样误差保留容差，超出容差时限制校正幅度，避免反向跳动；很大的误差、倒退或过长帧间隔会重新对齐播放器位置。

`trackDanmuPlaybackPosition` 将时钟接到每次 `withFrameNanos` 回调，移除 16 ms 门控。拖动和媒体条目切换事件立即重置时钟，包括小幅拖动；暂停、缓冲或播放被抑制时使用真实位置，不继续外推。速度变化影响随后帧的推进速度。退出任务时移除播放器监听，停止后续帧回调。

覆盖层只在 Canvas 绘制阶段读取位置状态，位置更新触发重绘；暂停位置相同时不重复写入状态。

## 解析、排序和时间轴编译

弹幕解析和排序继续运行在 Default dispatcher。此前进入 CPU 循环后没有取消检查，关闭弹幕或换集虽然取消了协程，旧解析及排序仍可能处理完整批数据。

- `parseComments` 每 256 行、每 256 次排序比较以及阶段边界检查取消；仓储传入当前协程的 `ensureActive`，取消异常原样传播。
- 解析结果使用 `ArrayList` 原地稳定排序，避免 `sortedBy` 再复制整张结果列表；同时间弹幕维持原顺序，合法重复弹幕仍保留。
- 时间轴编译每 256 条及阶段边界检查取消，换集或重新配置时旧任务不再继续编译整集。
- 编译先做密度过滤和车道可用性检查。固定弹幕车道已满，或滚动弹幕全部车道仍未留出入场间隙时，直接跳过文本测量；滚动弹幕最终仍按文本宽度执行防追尾检查。
- 保留后台一次编译、绘制阶段二分查找和可见条数上限；跨帧和拖动不重复测量文本。文本宽度缓存仍有 4,096 项上限。

这里的“256”是行数或排序比较次数的检查间隔，不是毫秒或硬实时取消保证。JSON 响应解码仍先构建对象树，原有单集 200,000 条上限在对象树解析后检查；单条显示文本仍清洗控制字符并截断至 160 字。本轮没有改变响应大小策略、去重规则或弹幕协议。

## 刷新率交给电视系统

- 删除 `DisplayModeSwitcher`、显示模式匹配算法及其废弃测试，不再修改 Window 的显示模式偏好，也不在离开播放时恢复应用曾请求的模式。
- 删除应用直接调用的 `Surface.setFrameRate`、Surface 回调及帧率/倍速提示参数。
- 创建播放器时和绑定 Surface 前均明确将 Media3 的 `videoChangeFrameRateStrategy` 设为 `C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF`，关闭其内建的自动 Surface 帧率提示。
- 删除全局设置和播放抽屉中的“匹配视频刷新率”开关，以及应用请求/匹配状态诊断。信息页保留只读的“系统报告显示模式”。
- `AppSettings.frameRateMatching` 和 DataStore 旧键只保留偏好兼容，播放逻辑不再读取或应用该值。

这项变更撤销应用的显示刷新率控制，不承诺电视系统会自动切到片源帧率。视频解码、画面比例、音频和倍速功能继续沿用原有路径。

## 已验证的证据

`build/verification-danmu-targeted.log` 已记录 `BUILD SUCCESSFUL`，本轮定向测试共 127 项通过：

| 模块 | 通过项数 |
| --- | ---: |
| feature/player | 58 |
| core/data | 50 |
| app | 19 |

其中包含 5 项生产时钟绑定函数测试，使用可控帧时钟和模拟播放器覆盖：90/144 Hz 的每帧回调与粗位置采样、小幅拖动和媒体切换重置、暂停/缓冲及恢复、倍速事件、取消后监听与帧回调清理。另有纯时钟测试覆盖长时间校正、异常帧时间和未发事件的大幅位置变化。

解析及编译取消测试在第 129 次读取或测量时取消，验证在下一批检查内退出，而非继续处理整集；排序阶段验证原始取消异常传播。稳定排序测试保留同时间顺序与重复弹幕。车道饱和测试分别为滚动、顶部和底部模式构造 10,000 条同时间弹幕、4 条车道，验证只测量可进入的 4 条文本。

刷新率相关回归覆盖真实 ExoPlayer 的 Surface 挂载、播放器替换和倍速调整后策略保持 OFF；设置页与播放抽屉验证旧开关不存在，信息页仅显示系统报告值。旧偏好兼容测试仍保留。

## 全量测试与构建

`testDebugUnitTest :app:assembleDebug :app:assembleRelease` 已成功完成（`BUILD SUCCESSFUL in 7m 14s`），日志为 `build/verification-danmu-final.log`。全量共 1,655 项通过，失败、错误、跳过均为 0：

| 模块 | 通过项数 |
| --- | ---: |
| app | 348 |
| core/common | 27 |
| core/data | 369 |
| core/designsystem | 193 |
| core/network | 89 |
| core/player | 111 |
| feature/detail | 105 |
| feature/home | 82 |
| feature/player | 314 |
| libass-media | 17 |

Debug 与 Release 均生成 ARM64、ARMv7 APK，位于 `app/build/outputs/apk/debug/` 和 `app/build/outputs/apk/release/`。Release 的压缩、资源裁剪和 lintVital 已通过。

另以 `--max-workers=1` 顺序执行完整 `:app:lintDebug :app:lintRelease`，成功完成（`BUILD SUCCESSFUL in 4m 40s`），日志为 `build/verification-danmu-lint.log`。Debug、Release 均为 0 errors、0 warnings，各保留一项既有 `AutoboxingStateCreation` 提示；没有关闭检测规则。`git diff --check` 通过。

## 实机验证边界

当前 adb 没有连接设备。尚未进行本轮 Android TV 的实际帧时间、CPU、PSS、解码丢帧或面板输出测量；上述模拟与 JVM/绑定测试不能替代实机验收。
