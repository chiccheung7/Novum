# 开发与构建

安装 JDK 17、Android SDK Platform 37.1 和 Build Tools 36.0.0。将 `ANDROID_HOME` 指向 SDK，或在本机 `local.properties` 中填写 `sdk.dir`。使用项目自带的 Gradle Wrapper，依赖版本见[版本目录](../gradle/libs.versions.toml)。

## 日常按范围测试

使用 Python 3.11 或更高版本在仓库根目录运行以下命令。先加 `--list` 可以只查看模块和测试类数量。

```powershell
python tools/test-scope.py quick
python tools/test-scope.py quick core/data core/network
python tools/test-scope.py ui app
python tools/test-scope.py ui feature/home feature/detail
python tools/test-scope.py quick --tests GridViewModelTest PlayerNetworkRecoveryTest
python tools/test-scope.py ui feature/detail --tests DetailActionRowTest --list
```

- `quick` 默认根据 Git 暂存、未暂存和未跟踪的文件，运行直接改动模块的非 Compose 单元测试。改动公共构建配置、共享测试代码或无法确定范围时，检查所有模块。可以明确指定一个或多个模块。
- 用 `--tests` 选择一个或多个测试类，可以写类名或带包名的完整类名。指定模块时只在这些模块内匹配，省略模块时查找所有模块。选错 `quick` 或 `ui` 分组、拼错任一类名都会在启动 Gradle 前报错。加 `--list` 可以核对选中的完整类名。
- `ui` 运行使用 Compose 测试 API 的界面测试，覆盖遥控焦点、布局、交互和截图。省略模块时运行所有界面测试。只用于检查三种弹窗材质的预览随 `ui app` 生成，直接调用 Gradle 时可加 `-Pnovum.dialogPreviews=true`。
- 脚本按模块 `src/test` 下的 `*Test.kt` 文件和 `androidx.compose.ui.test` 导入分组，测试类名应与文件名一致。改动公共组件时请同时指定受影响的页面模块。提交前仍应运行下方完整检查，Gradle 会独立发现测试，不依赖分组脚本。

## 本地构建与检查

在 Windows PowerShell 运行以下命令。Linux 或 macOS 将 `.\gradlew.bat` 换成 `./gradlew`，将 `python` 换成 `python3`。

```powershell
.\gradlew.bat :app:assembleDebug
.\gradlew.bat testDebugUnitTest :app:lintDebug :app:assembleDebug --max-workers=2 --console=plain
python -m unittest discover -s tools -p 'test_*.py'
python -m unittest discover -s tools/tcast -p 'test_*.py'
```

两个 ARM 架构的 APK 在 `app/build/outputs/apk/debug/`。Release 签名使用本机未跟踪的 `keystore.properties`。不同签名的安装包不能互相覆盖。CI 运行工具测试、单元测试、Debug Lint 和打包，真机范围见[电视检查表](tv-playback-validation.md)。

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
