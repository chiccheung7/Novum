#!/usr/bin/env bash
# Rebuild the unmodified, pinned upstream shared libraries. No publishing tasks.
set -euo pipefail
root="$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)"
upstream="$root/upstream"
if [[ ! -f "$upstream/gradlew" ]]; then
    echo 'Run this script from an extracted Novum-libass-source bundle.' >&2
    exit 1
fi
: "${ANDROID_HOME:?Set ANDROID_HOME to an accepted/licensed Android SDK.}"
: "${JAVA_HOME:?Set JAVA_HOME to JDK 17 or later.}"
for tool in make pkg-config autoconf automake libtoolize autopoint gperf python3 cmake ninja; do
    command -v "$tool" >/dev/null || { echo "Missing build tool: $tool" >&2; exit 1; }
done
cmake_source="$upstream/lib_ass/src/main/cpp/libass-cmake"
for library in unibreak fribidi fontconfig; do
    (cd "$cmake_source/src/$library" && NOCONFIGURE=1 bash ./autogen.sh)
done
(cd "$cmake_source/src/expat/expat" && bash ./buildconf.sh)
(cd "$cmake_source/src/ass" && NOCONFIGURE=1 bash ./autogen.sh)
chmod +x "$upstream/gradlew"
cd "$upstream"
# SDK Platform 36 / NDK 28.1.13356709 / CMake 3.22.1 are pinned by upstream.
# Accept SDK licences and install those components before this command.
./gradlew :lib_ass_kt:assembleRelease --no-configuration-cache --max-workers=2 --console=plain
printf '%s\n' 'Rebuilt AAR: upstream/lib_ass_kt/build/outputs/aar/lib_ass_kt-release.aar'
printf '%s\n' 'Keep the modified sources/build configuration with any redistributed replacement.'
