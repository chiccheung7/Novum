# Novum Flutter / MDK video module

This is a real Flutter add-to-app module. Its Dart code calls the official FVP
plugin, and renders `VideoPlayer` using `VideoViewType.platformView`, which creates
an Android `SurfaceView`. The native Android host owns the Compose controls,
remote focus, AudioFocus, wake policy and protected HTTP transport. No FVP key is
extracted or passed to a separate native player.

Pinned inputs:

- Flutter 3.50.0, official tag commit `ab2912035e160d9cad6306df307576da6128ebdb`,
  engine revision `371f77202a73e8dff57a8b3bff75bca55c090aee`.
- FVP 0.40.0; pub archive SHA-256
  `1ee9df424ace41988c2e10ed01f35b170d9ef00c62330acd1b97f007ca56ec99`.
- MDK 0.40.1 Android archive SHA-256
  `80079993f308bcd0afb5b34421e9f4034dcefb6d901d0f31e23b8508d694630f`.
- Other Dart dependency versions and archive digests are in `pubspec.lock`.

Install the official Flutter tag in a dedicated toolchain directory:

```powershell
git clone --depth 1 --branch 3.50.0 https://github.com/flutter/flutter.git D:/Novum-toolchain/flutter
git -C D:/Novum-toolchain/flutter rev-parse HEAD
D:/Novum-toolchain/flutter/bin/flutter.bat --version
```

The revision must match above. Bootstrap downloads use Flutter's fixed engine
revision. On this workstation the older official release metadata endpoints
returned 404, so no unverified SDK zip or mirror was substituted.

From the repository root, run `./tools/build-fvp.ps1`. This builds ARMv7 and ARM64
Release AARs in `build/host/outputs/repo`; `-IncludeEmulator` adds x86_64 for device
tests. Consume `com.novum.tv.novum_mdk_flutter:flutter_release:1.0` and its generated
POM dependencies from that local Maven repository. Do not copy only the module AAR:
Flutter embedding, engine ABIs and plugin AARs are required. The host's AGP build
does not compile this module's generated `.android` project.

The module's own `.gitignore` excludes `.android`, `.dart_tool`, downloaded SDKs
and build products. The generated project may be recreated with `flutter pub get`.
The build script applies worker/memory limits and pins MDK's upstream archive.

On Linux or macOS, use `bash tools/build-fvp.sh` from the repository root after
setting `FLUTTER_ROOT`, `JAVA_HOME` (JDK 17), and `ANDROID_HOME`. `PUB_CACHE` may be
set to a private dependency cache; otherwise the script uses the ignored
`.gradle/flutter-pub-cache`. Install Android SDK platform 36, NDK 28.2.13676358 and
CMake 3.22.1 before building, in addition to the main Android host's own SDK needs.
Flutter bootstrap needs git, curl, unzip and standard archive tools. FVP extracts
its MDK `.7z` through `cmake -E tar`; no separately installed 7-Zip is required.
Both scripts pin the native toolchain in the generated project. The only change
to a pub package is the explicit Android dependency version patch described below;
Dart and plugin implementation sources remain intact. The shell entry's optional `--include-emulator`
adds x86_64. Build receipts are written to the ignored
`.gradle/fvp-validation/module-build-receipt.json`.

The locked `video_player_android` 2.13.0 plugin normally compiles against Media3
1.9.2. Both scripts apply the reviewed
`tools/patches/video-player-android-media3.patch` to its private pub-cache source,
checking the official archive stamp and exact original/patched build-file hashes,
then compile the plugin against Novum's Media3 1.11.1. This produces a matching
Maven POM; it does not force a precompiled 1.9.2 binary onto a different runtime.
Unknown local modifications fail the build. Keep the upstream package license and
notices. Use a dedicated `PUB_CACHE` because this changes its Android build file.

The current Docker quick-build image does not install Flutter or perform this
module prebuild. Prepare the complete Maven repository first or extend the image
with the fixed Flutter/NDK/CMake inputs; a host-only Gradle build cannot generate
the missing Dart AOT and plugin artifacts.

The generated FVP Android build explicitly excludes its bundled `libass.so`.
The combined application uses the audited ass-kt library as its sole ASS provider;
C++ runtime ownership, symbol checks and final APK validation are described in
[the native library contract](../docs/native-runtime.md). Rebuild the full Maven
repository with these scripts before compiling the host.

## Bridge protocol 1

Channel: `com.novum.tv/mdk`. Dart sends `ready {protocol:1}` on startup and
`snapshot` maps at most twice per second plus command completions. Android calls
`initialize`, `load`, `play`, `seek`, `speed`, `volume`, `track`, `subtitleDelay`,
`aspect`, `stop`, and `dispose`. Every media command has a monotonic `generation`;
late command/snapshot generations are ignored. `dispose` always cancels creation
and waits for the real controller disposal before acknowledging, even if the host
has already advanced its generation.

`load` takes an opaque `http://127.0.0.1:port/path` URI, `positionMs`, `play`,
`subtitlesEnabled`, and optional `subtitles[{id,uri,label,language,mimeType}]`.
Credentials, upstream URLs and raw native errors do not enter snapshots/logs.
`track` uses Media3 type numbers (audio 1, text 3), IDs from snapshots, and null/off
to disable text. External subtitle selection uses its explicit registered route.
Only one external subtitle source is active at a time; the input choices remain
available for switching.

Snapshots contain generation, idle/buffering/ready/ended state, timing in
milliseconds, source dimensions/frame rate, tracks and fixed error codes/messages.
Unavailable active decoder/drop statistics remain null. Source FPS is container
metadata, not measured playback throughput. Audio delay, encoded audio passthrough,
subtitle style and high quality modes are not enabled by this initial bridge.
Subtitle delay is in milliseconds and is converted to MDK's seconds.

The default SurfaceView path uses MDK's GL renderer for subtitle composition;
direct codec-to-Surface mode is not silently enabled. HDR/DV, ARMv7 throughput,
long playback and lifecycle results must be recorded against actual app artifacts.
