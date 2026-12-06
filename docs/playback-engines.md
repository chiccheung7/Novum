# 播放架构

Media3 是默认内核。开发分支另接入真正 Flutter/fvp 的 MDK 实验路径；该路径保持独立，
不能以菜单出现或依赖下载成功作为实机验收。已移除的内核偏好自动回退为 Media3。

## 共享播放契约

界面依赖 `IEmbyPlayerEngine` 和 Media3 `Player`：控制栏、进度、重试/返回、抽屉、轨道选择、
自动跳过与剧集标记共用同一套交互。切换内核或播放方式须重建实际播放实例，并交接位置、
暂停意图及可匹配音字幕轨。旧 attempt 的迟到状态不能覆盖新片源。

播放模式为本地直连、智能转码、强制转码。本地直连禁止服务器转码；服务器拒绝、未提供
能力或未返回有效地址时，仍按真实错误及已有恢复策略处理，不假定更换内核能够解决鉴权。
失败弹层只提供重试和返回，弹层期间隔离播放页焦点，Back 直接离开失败播放。

## Media3

- `DefaultRenderersFactory` 保持平台解码器优先，FFmpeg 音视频扩展作为本地兜底。
  只修改扩展源码不会改变应用；必须重建并接入 `app/libs/media3-ffmpeg-decoder.aar`。
- FFmpeg 视频输出只声明已实现的 SDR 格式/矩阵；HDR、Dolby Vision 和不支持的实际帧被拒绝。
  软件解码不保证高码率 4K 实时性，具体边界见 [FFmpeg](ffmpeg.md)。
- ASS/SSA 使用独立 libass 图层，保持原视频 Surface 硬解路径，避免默认叠加视频 Effect 管线。
  普通字幕和 libass 的样式控制分别处理，见 [libass](libass.md)。
- 直通由设置、当前音频路由及具体格式共同决定。关闭直通时使用 PCM；offload 是另一项
  能力，不用“可以直通”推定 DSP offload。增强范围见 [Media3](media3-enhancements.md)。
- 缓冲上限根据设备内存收敛，默认不加载高成本着色器或无限扩大视频内存。

## MDK / Flutter fvp 实验路径

宿主继续使用 Kotlin/Compose；Flutter module 运行实际 Dart/FVP controller 与视频 widget，
以 MethodChannel 接收控制、每约 500ms 回传状态。视频选择 FVP 的 Android SurfaceView
平台视图，Compose 保持遥控器焦点、控制栏与抽屉。未提供或未核验的 decoder/丢帧信息保持
不可用，不把容器帧率当作渲染性能。

MDK 仅接收受保护代理生成的 opaque loopback URI。字幕按 MediaItem 的显式配置注册，
与必需视频请求区分：可选字幕失败不终止整段视频，视频/分片/密钥失败继续走原错误链。
Surface、FlutterEngine、controller、网络请求和迟到回调须按同一媒体代次退休。

不支持的控制项应隐藏，不提供不生效的占位开关。工程方案与授权范围见
[接入评估](mdk-evaluation.md)，免费 key 申请资料和邮件模板见 [申请说明](mdk-key-request.md)。

## 网络与刷新率

媒体访问沿用鉴权、重定向和跨域凭据剥离规则。有限 DirectPlay 文件可以使用有界并行
Range 预取；需要精确范围响应、总长和强 ETag，失败则按既有策略回到单路。
HLS/DASH、字幕、未知时长和转码不套用同一预取算法，见 [并行缓冲](parallel-buffering.md)。

`Surface.setFrameRate()` 提供帧率提示，Window 请求可用显示模式；实际切换仍受电视系统
策略控制。分别显示片源 fps、系统显示模式 Hz 和请求/实际状态，不把 Android UI 报告的
1080p 当作物理面板或视频解码尺寸。

## 构建与验收

主工程输出 ARM64 与 ARMv7 独立 APK；32 位电视必须测试 ARMv7。Flutter module 需要先
构建其实际 AAR 与插件产物，再编译宿主；固定依赖、构建步骤和未执行检查以接入记录为准。

每次候选记录源码提交、库摘要、签名、非 debug 状态、ABI、JNI/符号与 16KB 对齐。
单测验证状态与所有权，原生出图、字幕、音画同步、直通、HDR、后台恢复和性能须在设备
验证，不能由编译、模拟器或低复杂度样片外推。清单见 [电视验证](tv-playback-validation.md)。
