# 开发与构建

安装 JDK 17、Android SDK Platform 37.1 和 Build Tools 36.0.0。将 `ANDROID_HOME` 指向 SDK，或在本机 `local.properties` 中填写 `sdk.dir`。使用项目自带的 Gradle Wrapper，依赖版本见[版本目录](../gradle/libs.versions.toml)。

## 日常按范围测试

使用 Python 3.11 或更高版本在仓库根目录运行。日常改动先用 `affected`，同一次 Gradle 调用完成受影响模块的全部单元测试，包含 Compose 测试。`changed` 是相同入口的别名。

```powershell
python tools/test-scope.py affected --list
python tools/test-scope.py affected
python tools/test-scope.py affected --base v0.4.12 --json
python tools/test-scope.py full
```

已有 `novum` Docker 包装命令的本机可以运行 `python3 tools/test-scope.py affected --runner novum gradle`。`--runner` 放在最后，工具测试仍由宿主 Python 执行，全部选中的 Gradle 任务交给同一个容器。

默认读取相对 HEAD 的暂存、未暂存和未跟踪文件。`--base REF` 还包含该提交之后已提交的改动，适合连续开发或 CI。重命名同时检查旧、新路径。`--list` 和 `--json` 只输出计划，不执行检查，列出变更文件、选中模块、原因及命令。没有改动时成功结束，不启动 Gradle。

| 改动范围 | 自动选择 |
| --- | --- |
| 模块生产源码或资源 | 本模块及反向依赖闭包内模块的全部单元测试 |
| 模块 `src/test` | 本模块全部单元测试 |
| `src/androidTest` 或 benchmark 源码 | 对应测试包编译，设备测试另行执行 |
| 普通文档 | 跳过 Android 和工具测试 |
| 工具源码 | 全部 Python 工具测试，跳过 Android |
| 构建配置、Docker 构建工具、共享测试、原生或无法识别的输入 | 完整检查 |

依赖从实际 `settings.gradle.kts` 和各模块 `build.gradle.kts` 的字面量 `project(...)` 声明读取，包含测试依赖。两个共享配置脚本 `gradle/android-library.gradle` 与 `gradle/compose-metrics.gradle` 仅在保持无依赖声明时参与静态分析，其他脚本或解析失败时回退完整检查。`core/testing` 为多个模块提供替身，并依赖 common、network 和 data，因此这些核心模块的生产改动可能影响全部单元测试。`docs/licenses/*.txt` 是打包输入，会纳入 libass-media 及其消费者检查。原生边界的完整检查覆盖主应用回归，原生库重编与设备兼容性仍按对应说明单独验收。

一次功能改动完成后复核计划与结果，在准备发布或跨公共边界整体验收时运行 `full`。完整检查包含工具测试、全部 Android 单元测试、Debug Lint 和 Debug 打包。该命令不执行签名审计、Release 打包、设备操作或发布。局部结果仅代表列出的测试范围，历史报告不能充当本次全量结果。

需要快速验证具体类时，原有 `quick` 和 `ui` 仍可使用。

```powershell
python tools/test-scope.py quick core/data core/network
python tools/test-scope.py ui feature/home feature/detail
python tools/test-scope.py quick --tests GridViewModelTest PlayerNetworkRecoveryTest
python tools/test-scope.py ui feature/detail --tests DetailActionRowTest --list
```

- `quick` 选择非 Compose 测试，`ui` 选择导入 Compose 测试 API 的测试。它们按 `*Test.kt` 文件分组，测试类名应与文件名一致，用于显式缩小调试范围。
- `--tests` 可以使用类名或完整类名。指定模块时只在这些模块内匹配，省略模块时查找所有模块，拼错类名或选择了不匹配的分组会在启动 Gradle 前报错。
- `quick` 不指定模块时沿用直接改动模块的选择方式。`ui` 不指定模块时运行全部界面测试。公共组件变更优先使用 `affected` 计算消费者范围。
- 三种弹窗材质预览随 `ui app` 生成，也可以给 Gradle 显式传入 `-Pnovum.dialogPreviews=true`。它们不参与日常受影响回归。

## 本地构建与检查

在 Windows PowerShell 运行以下命令。Linux 或 macOS 将 `.\gradlew.bat` 换成 `./gradlew`，将 `python` 换成 `python3`。

```powershell
.\gradlew.bat :app:assembleDebug
.\gradlew.bat testDebugUnitTest :app:lintDebug :app:assembleDebug --max-workers=2 --console=plain
python -m unittest discover -s tools -p 'test_*.py'
python -m unittest discover -s tools/tcast -p 'test_*.py'
```

两个 ARM 架构的 APK 在 `app/build/outputs/apk/debug/`。Release 签名使用本机未跟踪的 `keystore.properties`。不同签名的安装包不能互相覆盖。

## GitHub Actions 与电视验收

已启用的 [Android checks](../.github/workflows/ci.yml) 在推送和拉取请求时按上表选择检查。纯文档和工具改动跳过 JDK、Android SDK 与 Gradle。标签推送、手动触发或无法确定 Git 起点时使用完整检查。

工作流不连接电视。日常改动先看自动化结果，发布前按风险挑选[电视实机检查](tv-playback-validation.md)。例如修改首页焦点和滚动时，验证遥控器导航、背景切换和详情返回。涉及播放器、字幕或解码时，再选相应片源和设备验证。

源码仓库不提交预编译 FFmpeg AAR。未安装扩展时仍可用平台解码。需要本地软解回退时，先按 [FFmpeg 说明](ffmpeg.md)构建 `app/libs/media3-ffmpeg-decoder.aar`，再打包应用。

## Docker 构建

阅读并接受 Android SDK 许可后，可以运行以下命令。开发镜像默认构建 Debug APK，也可在 `dev` 后追加 Gradle 任务。

```sh
docker compose build --build-arg ACCEPT_ANDROID_SDK_LICENSES=yes dev
docker compose run --rm dev
docker compose run --rm dev testDebugUnitTest :app:lintDebug :app:assembleDebug
```

[容器配置](../compose.yaml)只读挂载源码，独立保存工作副本和缓存，将 APK 和报告导出到 `docker-output/`。本机 SDK 路径和签名材料不随源码同步，详见[排除清单](../tools/docker/sync-excludes)。

更新 `tools/docker/entrypoint.sh` 或 `tools/docker/prepare-ksp.sh` 后，请重新构建所用镜像。容器运行 Gradle 前会移除 KSP 在各变体下留下的空 `classes` 目录，覆盖 Debug、Release、benchmark 和测试变体，避免增量编译时类路径快照数量发生变化。已有类文件、非空目录、目录符号链接和编译缓存均保留。

## TCL 电视安装

支持 T-Cast 的电视可通过宿主机上的[安装工具](../tools/tcast/tcast_push.py)接收 APK。这个工具用于安装应用，手机投送影片请看 [DLNA 使用指南](services.md)。准备 Python 3.11 及以上版本和 Android Platform Tools，确认电视与电脑可以互访、已授权 ADB 连接，并把下面的示例地址和 APK 路径换成实际值。

```powershell
$env:ADB_PATH = Join-Path $env:ANDROID_HOME 'platform-tools\adb.exe'
$tvIp = '192.0.2.10'
python .\tools\tcast\tcast_push.py $tvIp .\app\build\outputs\apk\debug\app-arm64-v8a-debug.apk
```

32 位系统请改用 `app-armeabi-v7a-debug.apk`。容器产物路径加上 `docker-output/` 前缀。设置 `TV_AUTO_CONFIRM=0` 可改为在电视上手动确认安装。
