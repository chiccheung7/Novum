#!/usr/bin/env bash
# Rebuild pinned FFmpeg archives; --native-only leaves AAR assembly to the caller.
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
JNI="$HERE/decoder/src/main/jni"
FFMPEG_VERSION="6.0.1"
FFMPEG_SHA256="9b16b8731d78e596b4be0d720428ca42df642bb2d78342881ff7f5bc29fc9623"
FFMPEG_DIR="$JNI/ffmpeg-$FFMPEG_VERSION"
CACHE="$HERE/../.gradle/novum-native"
NDK_VERSION="${NDK_VERSION:-26.3.11579264}"
ANDROID_API="${ANDROID_API:-24}"
NOVUM_FFMPEG_ABIS="${NOVUM_FFMPEG_ABIS:-armeabi-v7a arm64-v8a}"
ENABLED_DECODERS=(ac3 eac3 truehd dca aac mp3 flac opus vorbis h264 hevc vp8 vp9 mpeg2video mpeg4 mjpeg vc1 wmv3 libdav1d)
if [ -z "${HOST_PLATFORM:-}" ]; then
  case "$(uname -s)" in
    MINGW*|MSYS*|CYGWIN*) HOST_PLATFORM="windows-x86_64" ;;
    Darwin*) HOST_PLATFORM="darwin-x86_64" ;;
    *) HOST_PLATFORM="linux-x86_64" ;;
  esac
fi
: "${ANDROID_HOME:=${ANDROID_SDK_ROOT:-}}"
[ -n "$ANDROID_HOME" ] || { echo "Set ANDROID_HOME or ANDROID_SDK_ROOT" >&2; exit 1; }
NDK_PATH="$ANDROID_HOME/ndk/$NDK_VERSION"
[ -d "$NDK_PATH" ] || { echo "NDK missing: $NDK_PATH" >&2; exit 1; }
mkdir -p "$CACHE"
ARCHIVE="$CACHE/ffmpeg-$FFMPEG_VERSION.tar.xz"
if [ ! -f "$ARCHIVE" ] || ! echo "$FFMPEG_SHA256  $ARCHIVE" | sha256sum -c - >/dev/null 2>&1; then
  curl --fail --location --retry 3 "https://ffmpeg.org/releases/ffmpeg-$FFMPEG_VERSION.tar.xz" -o "$ARCHIVE.part"
  echo "$FFMPEG_SHA256  $ARCHIVE.part" | sha256sum -c -
  mv "$ARCHIVE.part" "$ARCHIVE"
fi
echo "$FFMPEG_SHA256  $ARCHIVE" | sha256sum -c -
if [ ! -f "$FFMPEG_DIR/configure" ]; then
  mkdir -p "$FFMPEG_DIR"
  tar -xJf "$ARCHIVE" -C "$FFMPEG_DIR" --strip-components=1
fi
export NOVUM_FFMPEG_ABIS NOVUM_FFMPEG_SOURCE="$FFMPEG_DIR"
export NOVUM_FFMPEG_SOURCE_SHA256="$FFMPEG_SHA256"
command -v pkg-config >/dev/null || { echo "pkg-config missing (MSYS2: pacman -S pkgconf)" >&2; exit 1; }
if [ -z "${PYTHON:-}" ]; then
  if command -v python3 >/dev/null; then PYTHON=python3; else PYTHON=python; fi
fi
command -v "$PYTHON" >/dev/null || { echo "Python 3.10+ missing" >&2; exit 1; }
native_path() {
  if [ "$HOST_PLATFORM" = windows-x86_64 ]; then cygpath -am "$1"; else printf '%s\n' "$1"; fi
}
# Meson runs as native Python on Windows, so its cross-file uses clang.exe + --target,
# not the extensionless NDK shell compiler wrapper. Keep the dependency ABI-private.
read -r -a DAV1D_ABIS <<< "$NOVUM_FFMPEG_ABIS"
"$PYTHON" "$(native_path "$HERE/build_dav1d.py")" \
  --root "$(native_path "$HERE/..")" --ndk "$(native_path "$NDK_PATH")" \
  --host "$HOST_PLATFORM" --api "$ANDROID_API" --abis "${DAV1D_ABIS[@]}" \
  --jobs "${NOVUM_NATIVE_JOBS:-8}"
export NOVUM_DAV1D_ROOT="$JNI/dav1d-1.5.5/android-libs"
bash "$JNI/build_ffmpeg.sh" "$JNI/.." "$NDK_PATH" "$HOST_PLATFORM" "$ANDROID_API" "${ENABLED_DECODERS[@]}"
if [ "${1:-}" = "--native-only" ]; then
  echo "Native FFmpeg ready: $FFMPEG_DIR/android-libs ($NOVUM_FFMPEG_ABIS)"
  exit 0
fi
command -v java >/dev/null || { echo "JDK missing" >&2; exit 1; }
(cd "$HERE/.." && ./gradlew -p ffmpeg-decoder :decoder:assembleRelease \
  -PnovumNdkVersion="$NDK_VERSION" -PnovumFfmpegAbis="${NOVUM_FFMPEG_ABIS// /,}" --no-daemon)
AAR="$HERE/decoder/build/outputs/aar/decoder-release.aar"
[ -f "$AAR" ] || { echo "AAR missing: $AAR" >&2; exit 1; }
mkdir -p "$HERE/../app/libs"
cp "$AAR" "$HERE/../app/libs/media3-ffmpeg-decoder.aar"
sha256sum "$HERE/../app/libs/media3-ffmpeg-decoder.aar"
