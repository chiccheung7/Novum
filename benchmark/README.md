# 电视性能测量

`StartupBenchmark` 包含进程冷启动、首页上下及横向浏览、继续观看行的冷图片缓存起步、热磁盘缓存起步和详情返回首页五项测量，每项五轮。测试需要已登录且包含推荐内容和带剩余时长的继续观看卡片的首页，只从已核对的卡片打开详情并返回，不确认播放或修改账号。

## 编译状态与应用数据

五项测量显式采用 `CompilationMode.Ignore()`，保留目标应用现有编译状态。AndroidX Benchmark 1.5.0 在未 root 的 Android 13 及以下设备上使用其他编译模式时可能卸载重装应用，清除登录和本地偏好。运行前后应核对安装时间、UID、账号、设置及续播记录。

结果须同时记录 APK 摘要、签名、设备、系统版本和 `dumpsys package com.novum.tv` 中的 Dexopt 状态。结果反映该安装的现有编译状态，不能当作统一 AOT 或 Baseline Profile 条件下的基线。

## 构建与运行

构建 `:app:assembleBenchmark :benchmark:assembleBenchmark`。应用的 benchmark 构建开启 profileable，使用 R8。构建环境须提供项目使用的 NDK，原生库应按正式打包流程剥离调试符号，签署后逐项核对其内容与正式包一致。默认调试签名与正式签名不同。在已有正式账号的电视上，应在宿主机以原正式证书签署目标 benchmark APK，覆盖安装并保留数据。勿卸载正式应用来解决签名差异。独立 R8 构建的 DEX 可能与正式包不同。发布测量前须记录并核对差异。本次验证从正式包保留全部代码、原生库、资源与 Baseline Profile，仅替换为多出 profileable shell 分析声明的等价清单，重新对齐签署，并核对清单其余语义及全部内容文件一致。临时包仅用于本地测量，不作为发布资产。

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

## 单独验收详情选集

`DetailEpisodeNavigationTest` 在已登录电视上单独运行，最多检查八张续播卡以寻找含选集的剧集。确认键仅用于打开已核对的首页卡片。进入选集行后执行快速左右连按，以及相同 downTime、递增 repeatCount 的长按事件，停稳后核对分集焦点与播放目标，再返回原卡片。不会确认集卡或播放按钮。

```sh
adb shell am instrument -w -r -e class com.novum.tv.benchmark.DetailEpisodeNavigationTest com.novum.tv.benchmark/androidx.test.runner.AndroidJUnitRunner
```

结果由 instrumentation 的 `episodeNavigation` JSON 给出。缺少首页内容或剧集时会报告 `prerequisiteMissing`，不能计为通过。此项覆盖焦点、目标与返回交互，请求次数和图片加载时序由仓储及 Coil 回归测试另行验证。该测试不产生性能样本，也不验证电视背景图画质。

## 单独生成 Profile

`BaselineProfileGeneration` 独立于五项性能测量，只覆盖首页和继续观看行的遥控浏览，不按确认键打开媒体。使用符合 `BaselineProfileRule` 要求的设备单独运行。未 root 的 Android 11 电视不执行生成，现有 `app/src/main/baseline-prof.txt` 保留。

## 启动与返回的计时范围

- 冷启动保留 `timeToInitialDisplayMs`，表示系统记录的初次显示。
- `homeFirstFocusFirstMs` 从测试开始调用启动方法计时，结束于首页播放或推荐加载控件获得焦点。包括启动调用及 UIAutomator 轮询开销，用于相同脚本的版本对照。
- `timeToFullDisplayMs` 使用 Activity 的 `reportFullyDrawn`。已登录启动等待首页推荐结束加载且内容获得焦点，再等待绘制。推荐为空时允许续播、分库卡或空态重试控件就绪。首页错误态允许错误界面绘制后完成报告，测量脚本会另外要求有推荐的首页，失败场景不混入正常采样。
- 该就绪信号不等待所有图片下载、全部媒体库请求或入场动画结束，不代表全库数据与图片全部加载完毕。未登录时报告已绘制的登录页，不把后续人工登录等待计入首页启动。Activity 直接恢复到详情、设置或播放器时，等待当前目的地恢复到 RESUMED 后的一帧完成报告，该恢复场景不属于首页冷启动采样。
- `detailReturnFrameTiming` 在准备阶段核对续播卡身份后打开详情，只在返回阶段采集帧。`detailReturnFocusFirstMs` 从按返回前计到原卡重新获得焦点，包含输入与轮询开销。随后等待界面空闲以覆盖退出动画的帧。没有播放真实媒体，也不代表退出播放器的耗时。

五项每项五轮，最终应有 25 份轨迹。不得把新增指标与旧版本没有记录的同名估计值作比较。需要播放器返回时间时，使用独立合成媒体测试另外记录。

## 可复用的本地工具

`tools/benchmark_artifacts.py` 使用 Python 3.11 及以上版本。除 `restore-formal` 外，所有子命令只处理本地文件，不连接电视。报告和轨迹可能包含媒体库信息，应放在 Git 忽略的本地目录。

先构建同版本正式包及 benchmark 清单模板，再使用原正式签名密钥生成本地测量包。密码通过 `NOVUM_KS_PASSWORD` 和 `NOVUM_KEY_PASSWORD` 环境变量提供，不写入命令、脚本或仓库。以下路径变量由当前机器指定。

```sh
python3 tools/benchmark_artifacts.py profileable \
  --formal "$FORMAL_APK" --template "$BENCHMARK_TEMPLATE" --output "$TARGET_APK" \
  --aapt2 "$BUILD_TOOLS/aapt2" --zipalign "$BUILD_TOOLS/zipalign" \
  --apksigner "$BUILD_TOOLS/apksigner" --keystore "$KEYSTORE" --key-alias "$KEY_ALIAS" \
  --report "$LOCAL_RESULTS/payload.json"

python3 tools/benchmark_artifacts.py verify-target \
  --formal "$FORMAL_APK" --target "$TARGET_APK" \
  --aapt2 "$BUILD_TOOLS/aapt2" --apksigner "$BUILD_TOOLS/apksigner" \
  --report "$LOCAL_RESULTS/payload-recheck.json"

python3 tools/benchmark_artifacts.py verify-results \
  --data "$LOCAL_RESULTS/device/com.novum.tv.benchmark-benchmarkData.json" \
  --traces "$LOCAL_RESULTS/device" --target "$TARGET_APK" \
  --report "$LOCAL_RESULTS/results.json"
```

测量包从正式包保留每个内容文件，只使用模板中的清单。工具核对包名与版本、清单其余语义、签名证书、所有 DEX、原生库、资源和元数据。独立编译的模板 DEX 不会进入测量包。结果校验要求方法集合、每项五轮、每轮指标和对应的完整轨迹，启动就绪与详情返回指标缺失会报错。正常的负 frameOverrunMs 可以通过，非有限数及其他耗时的负值会报错。报告输出不得覆盖原始轨迹，包括通过链接或目录别名指向同一文件的路径。复查旧版四项结果时，显式传入 `--methods coldStartupTiming dpadScrollFrameTiming resumeRowColdImageScroll resumeRowFirstScroll`。

测量完成后，用以下命令恢复同版本或更高版本的正式包。此命令会操作指定设备，观看电视时不要运行。TCL 安装可附加 `--tv-host "$TV_IP"`，只有本次允许自动确认时再添加 `--auto-confirm`。

```sh
python3 tools/benchmark_artifacts.py restore-formal \
  --serial "$TV_SERIAL" --adb "$ADB" --formal "$FORMAL_APK" \
  --aapt2 "$BUILD_TOOLS/aapt2" --apksigner "$BUILD_TOOLS/apksigner" \
  --report "$LOCAL_RESULTS/formal-restored.json"
```

恢复前核对原证书和版本，恢复后核对 UID、首次安装时间与电视 APK 的完整摘要。不卸载应用、不清数据、不允许降级，也不自动启动应用。随后另外检查账号、偏好和原卡焦点，UID 与安装时间不能代替这些功能检查。
