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
- The production ARM `libffmpeg.so` replacement is built from official FFmpeg
  commit `464fc8c2ed53648b9ede81555921e3995d32bbe5`; source archive SHA-256
  `a83944df2ba0758a6fa23e9a9fd1d7ed5fb8ca6771e164eef064f77cf1d2a0bb`,
  NDK 28.2.13676358 / Android API 24. It has no external TLS dependency.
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

Before building Flutter, prepare both ARM runtimes from the repository root in
MSYS2 on Windows, or a Unix shell with the corresponding SDK path:

```sh
export ANDROID_SDK_ROOT=D:/Novum-sdk
bash tools/mdk-runtime/build.sh
```

This requires a native C11 compiler, Python 3 and the fixed NDK; Windows uses
MSYS2 bash/make and UCRT GCC. See [the runtime build instructions](../tools/mdk-runtime/README.md).
The output and its `runtime-verification.json` remain in the ignored
`.gradle/fvp-validation/mdk-lgpl` directory. Set `NOVUM_MDK_RUNTIME_WORK` for a
different directory, or pass `-MdkRuntimeWork` to the PowerShell module build.

Then run `./tools/build-fvp.ps1` from the repository root. This builds ARMv7 and
ARM64 Release AARs in this module's `build/host/outputs/repo`;
`-IncludeEmulator` adds x86_64 for device tests. Consume
`com.novum.tv.novum_mdk_flutter:flutter_release:1.0` and its generated
POM dependencies from that local Maven repository. Do not copy only the module AAR:
Flutter embedding, engine ABIs and plugin AARs are required. The host's AGP build
does not compile this module's generated `.android` project.

The module's own `.gitignore` excludes `.android`, `.dart_tool`, downloaded SDKs
and build products. The generated project may be recreated with `flutter pub get`.
The build script applies worker/memory limits and pins MDK's upstream archive.
It first checks the existing native build fingerprint (`verify.py --cache-valid`),
then validates it and generates
`Novum-MDK-FFmpeg-corresponding-source.zip` in the runtime work directory.
This bundle contains the complete fixed FFmpeg source archive, exact build
recipes/adaptation, licenses, ABI configurations, exports and verification receipt.

On Linux or macOS, use `bash tools/build-fvp.sh` from the repository root after
setting `FLUTTER_ROOT`, `JAVA_HOME` (JDK 17), and `ANDROID_HOME`. `PUB_CACHE` may be
set to a private dependency cache; otherwise the script uses the ignored
`.gradle/flutter-pub-cache`. Install Android SDK platform 36, NDK 28.2.13676358 and
CMake 3.22.1 before building, in addition to the main Android host's own SDK needs.
Flutter bootstrap needs git, curl, unzip and standard archive tools. FVP extracts
its MDK `.7z` through `cmake -E tar`; no separately installed 7-Zip is required.
The independent ARM runtimes must already have been built in that environment.
Both scripts pin the native toolchain in the generated project. Reviewed pub-cache
changes comprise the Android dependency version patch described below and the
FVP Surface readiness/retirement patch described at the end of this file.
The scripts validate their upstream identities and exact patch hashes.
The shell entry's optional `--include-emulator`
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

After Flutter publishes the generated Maven repository, `package-fvp.py` replaces
only the two ARM `libffmpeg.so` entries in its FVP AAR. It embeds the source,
configuration and recipe identities plus license files, and refreshes the Maven
module's sizes/hashes and checksum sidecars. The SDK download/cache and all
`libmdk.so` entries stay unchanged. FVP's x86 / x86_64 FFmpeg entries retain the
upstream SDK versions for development; they are outside the production ARM
replacement's license/source conclusions and must not be shipped as that
production configuration. The original SDK's static wolfSSL dependency and its
unresolved source/redistribution details are recorded in
[the distribution investigation](../docs/mdk-distribution.md).

The host's `verifyFvpNativeArtifact` rejects stale recipes, original ARM FFmpeg,
unexpected SDK libraries and configuration/payload mismatches. After building the
host APK, run `tools/verify-native-ownership.py` for each production ABI as described
in [the native library contract](../docs/native-runtime.md). Distribute the
corresponding source ZIP with the ARM APK. To replace the runtime, rebuild it and
the generated Maven repository, then rebuild and sign the Android host; the
Media3 `libffmpegJNI.so` cannot be renamed into this independently loaded runtime.

Both ARM runtimes passed configuration/export/ELF checks. The standalone ARMv7
FFmpeg smoke test on the API 30 television passed video/audio decode, seek and
local AES-128 HLS. Those standalone checks do not exercise MDK or Flutter rendering.
A separate copied-codec instrumentation run on the same 32-bit API 30 television
passed in 54.582 seconds with a 30-second synthetic 640x360 AVC/dual-AAC fixture
and external SRT. It sampled changing, nonblack SurfaceView pixels and exercised
pause, seek, speed/track/subtitle commands, reload and engine replacement; native
logs recorded `OMX.MS.AVC.Decoder`. This is neither a 4K/HDR/long-play result nor
acceptance of the final production APK. A later rebuilt test APK, including the
last Surface-ready/lifetime patch, process-wide Surface IDs and the production
device gate, passed the same test in 54.644 seconds with `diagnosticProfile=production`.
Its SHA-256 is `fd7a2bf680f9be32d300aabb5fbd06cfc25d0f265a6a2d872bc1a34b5675c6fd`;
the default-path control in that APK still sampled black pixels. Formal app APKs
and real media require separate acceptance. Evidence,
limitations and workstation reproduction commands are in
[the device evaluation](../docs/mdk-evaluation.md#2026-12-06-电视故障与有限验收).
The real add-to-app structure and FVP's included key do not imply separate author
confirmation of this mixed host; see [the key request](../docs/mdk-key-request.md).

## Bridge protocol 1

Channel: `com.novum.tv/mdk`. Dart sends `ready {protocol:1}` on startup and
`snapshot` maps at most twice per second plus command completions. Android calls
`initialize`, `load`, `play`, `seek`, `speed`, `volume`, `track`, `subtitleDelay`,
`aspect`, `stop`, and `dispose`. Every media command has a monotonic `generation`;
late command/snapshot generations are ignored. `dispose` always cancels creation
and waits for the real controller disposal before acknowledging, even if the host
has already advanced its generation.

The host waits for the `initialize` acknowledgement before loading. Initialization
accepts `videoProfile`; the shipping host chooses `copied-mediacodec` only for the
exact API 30 / 32-bit TCL identifiers gated by `MdkVideoCompatibility`, and uses
`default` elsewhere. The test package alone can opt into fixed diagnostic profiles;
`production` exercises the shipping device gate. No user media or credentials
should be supplied to native diagnostic logging.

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
direct codec-to-Surface mode is not silently enabled. The narrow TV compatibility
profile sets `AMediaCodec:surface=0:copy=1`: hardware decode remains enabled, with
a frame-copy cost instead of the failing zero-copy interop path on the tested TV.
Other devices keep `AMediaCodec` then `FFmpeg`. The player property `avsync.audio`
must remain the integer string `'1'`; MDK 0.40.1 aborts natively when passed
`'true'`, so a Dart error handler cannot repair that configuration. HDR/DV, ARMv7 throughput,
long playback and lifecycle results must be recorded against actual app artifacts.

## Android Surface readiness and retirement patch

`tools/prepare-fvp-surface.py` applies the reviewed patch in
`tools/patches/fvp-surface-lifecycle.patch` to the locked FVP 0.40.0 source.
The script checks the pub archive identity, each original/patched source hash,
and the exact patch hunks before changing files; unrelated local edits fail.
Both module build scripts run this step after `flutter pub get`.

FVP's platform view borrows a native MDK player API. Before deleting that API,
the patched Dart owner awaits `ReleasePlatformPlayer` on Android's main thread.
The Java factory retires all surfaces with that lifetime token, removes their
callbacks, and prevents late platform-view creation from attaching the retired
API. Tokens are independent of native pointer addresses so address reuse cannot
revive an old view or block a new player. Engine detachment also retires the
factory's views. This ordering uses an acknowledgement rather than a delay.

After controller initialization, the bridge notifies Flutter to create the widget,
then awaits the matching Surface binding before publishing a ready snapshot or
continuing playback commands. Binding is not a first-frame measurement. Surface
IDs are allocated from a process-wide monotonic registry so Flutter view-ID reuse
across engines cannot make an old callback detach a new player's output. Redundant
audio/subtitle selections are suppressed instead of flushing active decoders.

The module build receipt binds the preparation tool, patch, source manifest and
FVP AAR hash. `verifyFvpNativeArtifact` checks those inputs and the compiled
Java lifetime fence, rejecting an older AAR even when its native libraries match.
`tools/test_prepare_fvp_surface.py` executes the actual pure Java registry against
existing, late, reentrant and replaced view lifetimes. Flutter tests cover the
method-channel acknowledgement and failure propagation. The opt-in Android
`FvpPlaybackIntegrationTest` separately checks real decoded video, SurfaceView
pixel changes, pause/seek/reload and player recreation. The rebuilt production-gate
test described above covers the final patch in the isolated test APK; native
results must identify the specific test APK, module receipt and device, then be
followed by final app testing.
