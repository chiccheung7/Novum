# 新旧实现衔接复查（2026-12-13）

在第一轮代码审查及现有界面重设计的基础上，继续核对旧加载、导航、播放和后台任务与新界面的衔接。本轮没有重置已有工作区改动。

## 修复与优化

| 问题 | 处理与回归证据 |
| --- | --- |
| 演员返回请求完成后仍会在后台恢复时重放；导航出场期间还可能提前消费恢复请求 | 把待恢复标志与目标卡片身份分离；直接观察目的地生命周期，并在跨帧索取焦点前检查实时 RESUMED 状态。保留卡片的 FocusRequester，覆盖真实 NavHost 返回、活动状态恢复、慢详情加载、演员删除及后台往返。 |
| 播放退出提醒、倍速或版本选择期间，旧片尾逻辑仍可能完成或切集 | 长生命周期协程读取最新弹窗状态，自动片尾处理和自动连播等待弹窗关闭。新增自然结束、片尾标记和自动下一集的 Stage 回归；弹窗取消后恢复原逻辑。 |
| 日常 OSD 已移除诊断数字，旧定时器仍持续读取诊断 | 抽屉关闭时停止运行统计、显示模式、匹配状态和音频输出格式采集；网络区间采样继续。回归断言关闭时调用数不增长、打开后更新、关闭后再次停止。 |
| 旧横向内容行的图片预取会累积离开窗口的慢请求 | 横向行和海报网格共用有界预取窗口；取消并等待离窗任务后启动新任务，重叠窗口复用，普通重组不重启。旧 app 内的重复实现删除，原 3 条契约测试迁入 core/common。 |
| 收藏页初次加载与首次 ON_RESUME 各自发起请求 | 首次恢复复用初载，后续恢复仍静默刷新。真实导航回归覆盖首个请求暂停时进入收藏、详情取消收藏后返回；ViewModel 回归覆盖两种启动顺序和初载失败后返回。 |
| 推荐来源设置每次开选择框或重新进入分类都强制拉取媒体库 | 复用按会话归属的已加载列表；显式重试及合集保存后的失效刷新继续生效。新增请求计数回归覆盖打开选择框与分类重挂。 |
| 合集保存成功提示被当成一次性刷新事件，重新进入会重放，后续编辑或刷新又会丢失未通知事件 | 保留成功提示，另用单调版本和 ViewModel 消费位置交付保存通知。真实客户端和仓库回归覆盖重新挂载不重复、第二次保存再通知，以及未通知前编辑或刷新。 |
| UHD 旧独立上报锁无法让新详情和首页等到最终观看进度 | UHD 上报与媒体读取共用按会话隔离的 PlaybackProgressSync；报告在 IO 调度前进入屏障，保留原生上报合并。覆盖停播及完成后详情与首页读取新状态、失败与取消释放等待、切账号不受旧报告阻塞。 |
| UHD 原生搜索接旧 offset 分页时，每页重复请求完整结果，页间变化会造成重复或漏项 | 同次搜索后续页切片同一结果快照，最多保存 4 个快照，每个按服务端返回上限 100 条。起始页重新提交必取新结果，按会话、关键词、类型及模式隔离；覆盖分页间插入、重新提交及换账号。 |

海报网格定位已知返回卡片时，优先验证当前索引和 ID，仅在重排或删除后扫描列表，正常焦点移动的目标查找由 O(n) 降为 O(1)。原有返回、删除、抽屉与长按导航测试用于验证行为。

## 性能证据与限制

- 慢图片请求回归在旧实现中复现活动预取数达到 12，超过窗口 6；修改后跨多个远距离窗口始终不超过 6。该计数仅指预取请求。
- 推荐来源选择框旧实现打开后请求数由 1 变为 2；修复后打开及分类重新挂载共用最初的 1 次请求。
- UHD 搜索后续本地页复用首次响应，原有分页测试增加只有 1 次搜索 HTTP 请求的断言。
- 诊断周期为 500 ms；抽屉关闭的一小时可消除约 7,200 次周期运行统计采集及对应显示查询。此为调用路径计数推算，不是 CPU、帧率或功耗实测。
- 没有连接 Android TV 设备；本轮不声称真机解码、遥控器或 Macrobenchmark 性能结论。

## 验证记录

基线和定向日志：

- `build/verification-compat-row-baseline.log`：旧横向行的慢预取请求累积复现。
- `build/verification-compat-targeted.log`：共享预取、收藏、网格及 UHD 仓库回归通过；推荐来源重复请求基线失败，同时发现演员生命周期修补需要进一步修正。
- `build/verification-compat-recheck.log`：修正后演员返回 7 项、播放弹窗及诊断 5 项、推荐来源 5 项全部通过。
- `build/verification-compat-collection-baseline.log`：合集通知的 3 项基线均失败，分别复现重放与丢失。

全项目最终验证命令（JDK 17）：

```powershell
.\gradlew.bat testDebugUnitTest :app:lintDebug :app:lintRelease :app:assembleDebug :app:assembleRelease --continue --no-daemon --no-parallel --no-configuration-cache "-Pkotlin.incremental=false" "-Pksp.incremental=false" --console=plain
```

全项目单元测试共 1,662 项，失败、错误和跳过均为 0：

| 模块 | 通过项数 |
| --- | ---: |
| app | 348 |
| core/common | 27 |
| core/data | 366 |
| core/designsystem | 193 |
| core/network | 89 |
| core/player | 111 |
| feature/detail | 105 |
| feature/home | 82 |
| feature/player | 324 |
| libass-media | 17 |

Debug 与 Release 构建均成功，分别生成 ARM64 和 ARMv7 APK。Debug 与 Release lint 均为 0 errors、0 warnings，各保留一项既有的 `NovumTabNavigation.contentTargetRevision` 装箱提示。`git diff --check` 通过。

合并命令中的 Debug lint 分析遇到工具内部 `FileNotFoundException`：分析单元测试时，Release KSP 生成目录中的 Factory 文件暂时不存在。该次总命令因此显示失败，虽然全部测试、构建及 Release lint 已完成。没有关闭检测规则；另以 `--max-workers=1` 单独运行 `:app:lintDebug`，成功完成（`BUILD SUCCESSFUL in 2m 24s`），日志为 `build/verification-compat-lint-recheck.log`。

完整验证记录为 `build/verification-compat-final.log`、上述 Debug lint 重检日志，以及各模块 `build/test-results/testDebugUnitTest/` 的 XML。
