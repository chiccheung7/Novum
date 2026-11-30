# 第三轮代码审查与干净构建（2026-11-30）

本轮按模块逐文件审查应用入口、登录、设置、更新、搜索与分页，数据和网络仓储，首页、详情与共享界面组件，以及播放器、音频处理和可选 FFmpeg Java/JNI 包装层。关联测试与构建脚本一并核对；生成代码、构建产物和下载目录内完整 FFmpeg 上游源码不作为逐行审查范围，仅沿原生缺陷调用链检查必要实现及头文件契约。

## 已修复问题

| 场景 | 原问题与修复 |
| --- | --- |
| 保存播放线路时磁盘写入失败 | 未捕获异常可能使应用崩溃。现在保留取消语义，写盘失败向设置页回报并显示提示；只有写盘成功后才变更 HTTP 授权和失效线路缓存。 |
| 人物作品列表出现整页无有效 ID，或重排后的重叠页 | 原先把“映射后没有新增作品”当作结束，遗漏后续有效作品。改为依据完整原始页识别重放，并按原始条数推进游标；仍停止忽略 StartIndex 的重复响应。 |
| 媒体测速返回 HTTP 401/403 | 原先误归类为普通 HTTP 错误。现在返回 Unauthorized，不读取错误响应体、不产生吞吐率。 |
| 持久化倍速为 NaN、无穷、零或负数 | 非法值可直接传给播放器并触发异常。设置读写统一恢复为 1x；有限正值限制在现有界面的 0.75–2x 范围。 |
| 已取消的播放计划迟到返回 | 加载、换线和强制转码的旧成功或失败结果可能覆盖新计划。挂起依赖返回后补齐取消检查，也保护详情和分集状态写回。 |
| 切换服务器字幕时新旧流复用 PlaySessionId | 成功清理旧流或失败回滚时会误报 Stopped，停止仍在使用的会话。仅在会话 ID 不同时上报停止。 |
| 头像姓名包含增补平面汉字等字符 | 按 UTF-16 Char 截取会产生孤立代理项及乱码。改为按 Unicode code point 判断、截取姓名和提取首字母。 |
| 可选 FFmpeg 的 extradata 分配 | 尾部 padding 未保证清零，违反 FFmpeg 位流读取契约。改用 av_mallocz，并重编四 ABI JNI。 |

新增 13 个测试方法，包含迟到成功/失败、三种播放重载入口、相同及空会话 ID、真实本地 HTTP 服务、真实 DataStore 非法读写、写盘异常与协程取消、增补平面姓名等回归矩阵。

## FFmpeg 重建

首次原生 clean 暴露本地 FFmpeg 被 distclean 后缺少生成头 libavutil/avconfig.h。按现有 build_ffmpeg.sh 最后一轮 x86_64 配置重新运行官方 configure 恢复生成文件；未手写配置，也未更改 CMake 或构建脚本。

使用本机 NDK r26d、CMake 3.22.1 及既有四 ABI FFmpeg 静态库，执行：

```powershell
.\gradlew.bat -p ffmpeg-decoder clean :decoder:assembleRelease --no-build-cache --no-configuration-cache --max-workers=2 --console=plain
```

结果为 BUILD SUCCESSFUL，四 ABI 的 JNI 均重新编译；新 AAR 复制到 app/libs 后再进行主工程干净构建。Java classes.jar 与原 AAR 字节一致。FFmpeg 上游静态库没有重编。

影响范围：当前启用的 AC3/E-AC3/TrueHD/DTS 解码路径传入的 extradata 为 null；padding 修复保护的是依赖 extradata 的扩展编码路径，不能据此声称已复现当前四类编码的相关崩溃。

## 最终验证

```powershell
.\gradlew.bat clean testDebugUnitTest :app:lintDebug :app:lintRelease :app:assembleDebug :app:assembleRelease --no-build-cache --no-configuration-cache --max-workers=2 --console=plain
```

- BUILD SUCCESSFUL，耗时 14 分 6 秒，915 项任务中 841 项执行、74 项为 up-to-date。
- 135 个测试套件、1,062 项测试通过；0 失败、0 错误、0 跳过。应用 215、common 22、network 65、data 245、designsystem 136、core/player 22、home 53、detail 80、feature/player 224。
- Debug / Release Lint 均为 0 错误，各有 26 条 UnusedResources 警告。
- Debug 与启用 R8、资源压缩的签名 Release APK 均生成。
- apksigner verify 验证 Release 签名通过，证书与既有 v0.2.13 参考 APK 相同。
- zipalign -c -P 16 4 通过；Release 内全部 12 个原生库的 ELF LOAD 段均满足 16 KB 对齐。
- Release 内四个 libffmpegJNI.so 的 .text 段与本轮重建 AAR 对应库完全一致。
- git diff --check 通过。主工程日志为 .workbuddy/review-round3-clean.log，原生日志为 .workbuddy/review-round3-ffmpeg-clean.log，结构化验收为 .workbuddy/review-round3-verification.json；这些本地文件不提交。

| 本地产物 | 字节数 | SHA-256 |
| --- | ---: | --- |
| app/build/outputs/apk/debug/app-debug.apk | 27,413,472 | 3a084ded22cd668c2c21b5f120ef9f11b92381e624fe7a8e13c208653e065ca7 |
| app/build/outputs/apk/release/app-release.apk | 8,223,338 | da6fa17e6997f7053b99fbea7e442d5dde81af8af5306ff76ed42e0614baa2dc |
| app/libs/media3-ffmpeg-decoder.aar | 6,288,778 | e7a3ad3b85aadb472199361424e37ed3a49a620b87c7c325b407aa31adefddd5 |

本轮保持版本 0.2.14（versionCode 18），不创建新发布版本。APK、AAR、SDK 本地配置、签名材料和日志均不提交。

GitHub API 核实 Android checks 工作流为 disabled_manually，本轮没有云端 CI 验收结果。本机 adb devices 未列出已连接设备，因此没有进行真实电视上的解码、网络、遥控器或显示输出验证。
