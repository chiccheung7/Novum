#!/usr/bin/env bash
# Linux/macOS entry point for the same fixed Flutter/FVP Android module.
set -euo pipefail
: "${FLUTTER_ROOT:?Set FLUTTER_ROOT to the official Flutter 3.50.0 checkout}"
: "${JAVA_HOME:?Set JAVA_HOME to JDK 17}"
: "${ANDROID_HOME:?Set ANDROID_HOME to the Android SDK}"
repo="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
module="$repo/mdk-flutter"
runtime_work="${NOVUM_MDK_RUNTIME_WORK:-$repo/.gradle/fvp-validation/mdk-lgpl}"
export PUB_CACHE="${PUB_CACHE:-$repo/.gradle/flutter-pub-cache}"
export PATH="$FLUTTER_ROOT/bin:$JAVA_HOME/bin:$PATH"
export FVP_DEPS_URL='https://github.com/wang-bin/mdk-sdk/releases/download/v0.40.1'
export FVP_DEPS_SHA256='80079993f308bcd0afb5b34421e9f4034dcefb6d901d0f31e23b8508d694630f'
unset FVP_DEPS_LATEST
expected_flutter='ab2912035e160d9cad6306df307576da6128ebdb'
test "$(git -C "$FLUTTER_ROOT" rev-parse HEAD)" = "$expected_flutter" || {
    echo 'Unreviewed Flutter revision' >&2; exit 1;
}
test -f "$runtime_work/runtime-verification.json" || {
    echo 'Prepare both ARM runtimes with tools/mdk-runtime/build.sh first; see tools/mdk-runtime/README.md.' >&2; exit 1;
}
python3 "$repo/tools/mdk-runtime/verify.py" --work "$runtime_work" \
  --ndk "$ANDROID_HOME/ndk/28.2.13676358" --cache-valid
python3 "$repo/tools/mdk-runtime/verify.py" --work "$runtime_work" \
  --ndk "$ANDROID_HOME/ndk/28.2.13676358" \
  --source-bundle "$runtime_work/Novum-MDK-FFmpeg-corresponding-source.zip"
cd "$module"
flutter pub get --enforce-lockfile
python3 "$repo/tools/prepare-fvp-video-player.py" --pub-cache "$PUB_CACHE"
python3 "$repo/tools/prepare-fvp-surface.py" --pub-cache "$PUB_CACHE"
python3 - "$repo" "$PUB_CACHE" <<'PY'
import hashlib, pathlib, re, shutil, sys
repo, cache = map(pathlib.Path, sys.argv[1:])
module = repo / 'mdk-flutter'
properties = module / '.android/gradle.properties'
text = properties.read_text()
text = re.sub(r'(?m)^org.gradle.jvmargs=.*$',
              'org.gradle.jvmargs=-Xmx3G -XX:MaxMetaspaceSize=1G -Dfile.encoding=UTF-8', text)
text = re.sub(r'(?m)^org.gradle.workers.max=.*\n?', '', text)
properties.write_text(text + '\norg.gradle.workers.max=2\n')
gradle = module / '.android/build.gradle'
text = gradle.read_text()
if '// Novum fixed native toolchain' not in text:
    gradle.write_text(text + '''
// Novum fixed native toolchain
allprojects {
    plugins.withId('com.android.library') {
        android.ndkVersion = '28.2.13676358'
        android.externalNativeBuild.cmake.version = '3.22.1'
    }
}
''')
archive = repo / '.gradle/fvp-validation/mdk-sdk-android.7z'
if '// Novum single ASS provider' not in gradle.read_text():
    with gradle.open('a') as output:
        output.write('''
// Novum single ASS provider
allprojects {
    plugins.withId('com.android.library') {
        if (project.name == 'fvp') {
            android.packaging.jniLibs.excludes.add('**/libass.so')
        }
    }
}
''')
if archive.exists():
    digest = hashlib.sha256(archive.read_bytes()).hexdigest()
    if digest != '80079993f308bcd0afb5b34421e9f4034dcefb6d901d0f31e23b8508d694630f':
        raise SystemExit('Cached MDK archive has an unexpected digest')
    shutil.copyfile(archive, cache / 'hosted/pub.dev/fvp-0.40.0/android/mdk-sdk-android.7z')
PY
dart format --output=none --set-exit-if-changed lib test
flutter analyze --no-pub
flutter test --no-pub
platforms='android-arm,android-arm64'
if [[ "${1:-}" == '--include-emulator' ]]; then platforms+=',android-x64'; fi
flutter build aar --no-debug --no-profile "--target-platform=$platforms" --build-number=1.0
python3 "$repo/tools/mdk-runtime/package-fvp.py" \
  --fvp-aar "$module/build/host/outputs/repo/com/mediadevkit/fvp/fvp_release/1.0/fvp_release-1.0.aar" \
  --runtime-work "$runtime_work"
python3 - "$repo" "$platforms" "$expected_flutter" "$runtime_work" <<'PY'
import hashlib, json, pathlib, sys
repo, platforms, revision = pathlib.Path(sys.argv[1]), sys.argv[2], sys.argv[3]
runtime = pathlib.Path(sys.argv[4])
module = repo / 'mdk-flutter'
digest = lambda p: hashlib.sha256(p.read_bytes()).hexdigest()
artifacts = [dict(path=p.relative_to(module).as_posix(), bytes=p.stat().st_size,
                  sha256=digest(p)) for p in sorted((module / 'build/host/outputs/repo').rglob('*'))
             if p.suffix in ('.aar', '.pom', '.module')]
inputs = [dict(path=name, sha256=digest(module / name)) for name in
          ('pubspec.lock', 'lib/main.dart', 'lib/mdk_bridge.dart', 'test/mdk_bridge_test.dart', 'test/fvp_surface_retirement_test.dart')]
receipt = dict(flutterRevision=revision, flutterVersion='3.50.0', fvpVersion='0.40.0',
               mdkVersion='0.40.1', mdkArchiveSha256='80079993f308bcd0afb5b34421e9f4034dcefb6d901d0f31e23b8508d694630f',
               mdkFfmpegSourceCommit='464fc8c2ed53648b9ede81555921e3995d32bbe5',
               mdkFfmpegSourceBundleSha256=digest(runtime / 'Novum-MDK-FFmpeg-corresponding-source.zip'),
               ndkVersion='28.2.13676358', cmakeVersion='3.22.1',
               media3Version='1.11.1', videoPlayerAndroidVersion='2.13.0',
               moduleCoordinate='com.novum.tv.novum_mdk_flutter:flutter_release:1.0',
               targetPlatforms=platforms, checked=True, inputs=inputs, artifacts=artifacts)
receipt['fvpSurfacePatch'] = json.loads((repo / '.gradle/fvp-validation/fvp-surface-source-patch.json').read_text())
target = repo / '.gradle/fvp-validation/module-build-receipt.json'
target.parent.mkdir(parents=True, exist_ok=True)
target.write_text(json.dumps(receipt, ensure_ascii=False, indent=2) + '\n')
print('Flutter module repository:', module / 'build/host/outputs/repo')
PY
