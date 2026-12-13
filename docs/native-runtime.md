# APK 原生库检查

| 运行库 | 提供者 |
| --- | --- |
| `libass.so`、`libasskt.so` | [ass-kt 0.5.1](libass.md)，渲染 ASS/SSA 字幕 |
| `libc++_shared.so` | 由同一个 ass-kt AAR 唯一提供 |
| `libffmpegJNI.so` | 可选的 [Media3 FFmpeg 扩展](ffmpeg.md)，静态链接 C++ 运行库及 dav1d |

[校验工具](../tools/verify-native-ownership.py)面向**包含 FFmpeg 扩展**的 ARM 安装包，使用分析专用 NDK `28.2.13676358`。它校对库归属、ABI、重复文件、ELF 对齐和共享符号。构建 FFmpeg 或 libass 时使用各自文档指定的 NDK。

```sh
python tools/verify-native-ownership.py \
  --apk app/build/outputs/apk/debug/app-arm64-v8a-debug.apk \
  --abi arm64-v8a --ndk "$ANDROID_HOME/ndk/28.2.13676358" \
  --output build/native-arm64.json
```

另用 `armeabi-v7a` 分包和对应参数检查 32 位版本。依赖缓存位置变化时添加 `--ass-aar` 或 `--ffmpeg-aar` 指向实际文件。发布前复查最终 APK 的 ZIP 对齐、签名和[第三方材料](third-party-notices.md)，在电视上检查安装、播放和字幕表现。
