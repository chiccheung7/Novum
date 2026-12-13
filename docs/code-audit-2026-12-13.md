# 代码检查与缺陷修复（2026-12-13）

本次在现有界面改动基础上检查项目自有代码，修复以下 9 类有明确复现依据的问题。没有重置已有改动。

## 已修复

| 问题 | 修复与回归覆盖 |
| --- | --- |
| 详情页标记分集或整季已看时，服务端缺少季序号会改错季的未看计数 | 操作开始时捕获季 ID，完成后按 ID 更新；覆盖第二季缺序号及请求期间切季。 |
| 较早的分集加载结果覆盖较新的观看进度刷新 | 用刷新代次保留新状态，同时继续处理 NextUp 定位；覆盖旧请求成功与失败。 |
| UHD 已看内容仍带旧续播点，重看从结尾开始 | 统一电影详情、分集详情和分集列表的进度映射，已看归零、负值归零。 |
| 同播房间旧切片请求污染后来加入的房间 | 绑定账号、房间和成员代次，并与加入/退出操作串行核验；覆盖离开后重新加入同一房间。 |
| JSON 日志敏感值带转义引号时脱敏不完整，且遗漏 Emby 的 Pw 字段 | 正确匹配 JSON 字符串转义并补全敏感键；覆盖引号、反斜线和多个敏感字段。 |
| 播放计划慢请求覆盖刚调整的弹幕设置和手动搜索状态 | 首次读取后保留用户已采用的开关、配置、偏移和实时搜索状态；覆盖初载及重载。 |
| 多路缓冲在同一次媒体读取中使用变化后的请求头 | 每次 open 固定请求头快照，大小写无关地合并优先级，分块与顺序恢复共用；下一次 open 才采用新值。 |
| 搜索结果从详情返回时被输入框抢焦点，列表更新后抽屉返回目标可能失效 | 保存卡片 ID、位置与视口，目的地恢复后再还原；保留页面入口注册并跟随当前卡，覆盖删除、空列表、抽屉往返及长按导航。 |
| 团队连接期间授权流更新提前清除 loading，允许重复操作 | 授权更新和读取失败保留在途操作状态，由操作结束解锁；覆盖首发延迟、无关设置更新、授权读取失败。 |

网格修复同时缓存焦点目标和宽度派生状态，避免滚动时反复扫描整个列表、因无关布局更新重新计算宽度。

## 检查范围

检查覆盖 app 登录、搜索、设置、更新、导航与页面状态；core/common、network、data、designsystem、player；feature/home、detail、player；libass-media 和 FFmpeg 解码桥接代码，以及构建、基准与 Python 工具脚本。重点核查异步请求归属、状态合并、进度映射、焦点恢复、网络读取和现有测试。

第三方 FFmpeg/dav1d/libass 上游实现、生成产物和全部静态矢量路径未作逐行审计。当前没有连接 Android TV 设备，未执行真机遥控器、物理解码及 Macrobenchmark 测量。

## 验证

本次新增 19 个测试方法，分别位于 `LogRedactionTest`、`UhdRepositoriesTest`、`UhdWatchPartyRepositoryTest`、`ParallelRangeDataSourceTest`、`PlayerViewModelPlanReloadTest`、`DetailViewModelTest`、`PosterGridReturnFocusTest` 和 `UhdTeamViewModelTest`。测试包含受控慢响应、失败响应和真实 Compose NavHost/导航抽屉。

工具脚本测试已通过：根 `tools` 的 8 项、`tools/tcast` 的 45 项，共 53 项。

最终 Gradle 命令（JDK 17）：

```powershell
.\gradlew.bat testDebugUnitTest :app:lintDebug :app:lintRelease :app:assembleRelease --continue --no-daemon --no-parallel --no-configuration-cache "-Pkotlin.incremental=false" "-Pksp.incremental=false" --console=plain
```

最终命令成功（`BUILD SUCCESSFUL in 3m 50s`）。全项目单元测试 1,647 项，失败、错误和跳过均为 0：

| 模块 | 通过项数 |
| --- | ---: |
| app | 345 |
| core/common | 24 |
| core/data | 362 |
| core/designsystem | 192 |
| core/network | 89 |
| core/player | 111 |
| feature/detail | 104 |
| feature/home | 82 |
| feature/player | 321 |
| libass-media | 17 |

Debug/Release lint 均为 0 errors、0 warnings；各有一项既有 `AutoboxingStateCreation` 提示，位于 `NovumTabNavigation.contentTargetRevision`。`git diff --check` 通过。

Release 构建成功，生成 `app/build/outputs/apk/release/app-arm64-v8a-release.apk` 和 `app-armeabi-v7a-release.apk`。本地完整 Gradle 日志位于 `build/verification-code-audit-final.log`；各模块 XML 位于各自的 `build/test-results/testDebugUnitTest/`。

后续新旧实现衔接复查、性能调整及最新的 1,662 项验证结果见 [第二轮复查记录](compatibility-audit-2026-12-13.md)。
