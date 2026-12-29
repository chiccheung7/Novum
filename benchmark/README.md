# 电视性能测量

`StartupBenchmark` 包含进程冷启动、首页上下及横向浏览、继续观看行的冷图片缓存起步和热磁盘缓存起步四项测量，每项五轮。测试需要已登录且包含推荐内容和带剩余时长的继续观看卡片的首页，不会确认播放或修改账号。

## 编译状态与应用数据

四项测量显式采用 `CompilationMode.Ignore()`，保留目标应用现有编译状态。AndroidX Benchmark 1.5.0 在未 root 的 Android 13 及以下设备上使用其他编译模式时可能卸载重装应用，清除登录和本地偏好。运行前后应核对安装时间、UID、账号、设置及续播记录。

结果须同时记录 APK 摘要、签名、设备、系统版本和 `dumpsys package com.novum.tv` 中的 Dexopt 状态。结果反映该安装的现有编译状态，不能当作统一 AOT 或 Baseline Profile 条件下的基线。

## 构建与运行

构建 `:app:assembleBenchmark :benchmark:assembleBenchmark`。应用的 benchmark 构建开启 profileable，使用 R8。构建环境须提供项目使用的 NDK，原生库应按正式打包流程剥离调试符号，签署后逐项核对其内容与正式包一致。默认调试签名与正式签名不同。在已有正式账号的电视上，应在宿主机以原正式证书签署目标 benchmark APK，覆盖安装并保留数据。勿卸载正式应用来解决签名差异。 独立 R8 构建的 DEX 可能与正式包不同。发布测量前须记录并核对差异。本次验证从正式包保留全部代码、原生库、资源与 Baseline Profile，仅替换为多出 profileable shell 分析声明的等价清单，重新对齐签署，并核对清单其余语义及全部内容文件一致。临时包仅用于本地测量，不作为发布资产。

安装 benchmark 测试 APK 后运行以下指定测试类。测试包名和 runner 以生成 APK 的清单为准。

```sh
adb shell am instrument -w -r -e class com.novum.tv.benchmark.StartupBenchmark com.novum.tv.benchmark/androidx.test.runner.AndroidJUnitRunner
```

基准运行期间无需操作遥控器。完成后保存测试输出、设备端 JSON 及 Perfetto 文件，覆盖安装版本号不低于测量包的正式 APK，再核对账号、设置和续播记录。若测量下一版本的构建，应同时准备该版本的正式包，避免需要降级恢复。原始 trace 可能包含媒体库信息，仅保存在本地。

## 图片缓存口径

- `resumeRowColdImageScroll` 每轮通过应用「设置」→「关于」→「清除图片缓存」操作，确认清理完成提示后重建进程，再定位继续观看行。清理不涉及账号数据和播放记录。
- `resumeRowFirstScroll` 在准备阶段先走右八左八的相同路线预热，随后重建进程再测量，保留图片磁盘缓存。
- 两项均只测量右八左八区间的帧耗时。首页启动、页面加载、缓存清理和预热均在测量区间外。冷图片缓存起步时，首页首屏仍可能在正式滚动前完成加载，因此结果不能直接代表图片下载或解码耗时。测试不逐张验证实际缓存命中来源，预热路线也不保证所有异步下载已写入磁盘。
- 每次进入首页先检查首焦位于 Hero 播放按钮，不通过返回键纠正错误首屏。移入继续观看行后检查卡片图像和剩余时长焦点，横向往返后核对回到起始卡片，兼容推荐分页指示位于 Hero 与卡片之间的布局。不会用盲移焦后的确认键进入内容。

网络、媒体库内容、图片服务缓存及设备热状态仍会影响结果。顺序运行的冷、热样本不能用来宣称某项代码修改的性能收益。需要判断收益时，应使用相同内容和采样顺序做版本交替对照。

## 单独生成 Profile

`BaselineProfileGeneration` 独立于四项性能测量，只覆盖首页和继续观看行的遥控浏览，不按确认键打开媒体。使用符合 `BaselineProfileRule` 要求的设备单独运行。未 root 的 Android 11 电视不执行生成，现有 `app/src/main/baseline-prof.txt` 保留。
