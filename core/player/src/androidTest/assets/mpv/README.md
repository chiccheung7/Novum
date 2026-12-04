# Original MPV playback fixture

`h264-color-seek.mp4` is generated entirely from FFmpeg `color` sources. It contains no third-party video,
audio, subtitles, fonts, or other media. The generated fixture is dedicated to the public domain under
CC0-1.0. It is a functional fixture, not a decoding-performance benchmark.

- Container: MP4, fast-start metadata.
- Video: H.264 Constrained Baseline, level 2.1, YUV 4:2:0, 160 x 90, 24 frames/s, 720 frames.
- Duration: 30 seconds; green at 0–10 s, red at 10–20 s, blue at 20–30 s.
- No audio or subtitle tracks. Seek checkpoints at 12 s and 22 s avoid segment boundaries.
- Keyframe interval: one second. File size: 13,803 bytes.
- SHA-256: `a93f5862cd05be43c1df6b1911e884af49e509f7723feddd6651c0601dc80cd9`.

Created with the already verified FFmpeg 7.1 encoder at
`.gradle/av1-fixtures/encoder/ffmpeg-win-x86_64-v7.1.exe` using its `libx264` encoder:

```powershell
& .gradle/av1-fixtures/encoder/ffmpeg-win-x86_64-v7.1.exe `
  -hide_banner -loglevel error `
  -f lavfi -i 'color=c=0x00ff00:s=160x90:r=24:d=10' `
  -f lavfi -i 'color=c=0xff0000:s=160x90:r=24:d=10' `
  -f lavfi -i 'color=c=0x0000ff:s=160x90:r=24:d=10' `
  -filter_complex '[0:v][1:v][2:v]concat=n=3:v=1:a=0,format=yuv420p[v]' `
  -map '[v]' -an -c:v libx264 -preset veryslow -profile:v baseline -level:v 2.1 `
  -crf 24 -g 24 -keyint_min 24 -sc_threshold 0 -threads 1 `
  -map_metadata -1 -metadata creation_time= -movflags +faststart `
  -fflags +bitexact -flags:v +bitexact -y h264-color-seek.mp4
```

The instrumentation reads the fixture from its test APK assets and serves it through the production
`NativeMediaProxy` with a recording `ByteArrayDataSource`, so no external network or server is needed.
All three requested decode modes must produce pixels; Auto/Copy observations may report software
fallback on an emulator. A MediaCodec path on an emulator is not evidence of hardware acceleration
on a television. Missing packaged native libraries fail the test rather than skip it.

For API 35 x86_64 instrumentation, the build must include
`-PnovumMpvIncludeEmulator=true`; otherwise the release defaults contain only ARM native libraries.
