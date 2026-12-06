#!/usr/bin/env bash
# Build a separately replaceable LGPL FFmpeg runtime for MDK's localhost proxy.
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
COMMIT=464fc8c2ed53648b9ede81555921e3995d32bbe5
SOURCE_SHA=a83944df2ba0758a6fa23e9a9fd1d7ed5fb8ca6771e164eef064f77cf1d2a0bb
NDK_VERSION=28.2.13676358
WORK="${NOVUM_MDK_RUNTIME_WORK:-$ROOT/.gradle/fvp-validation/mdk-lgpl}"
SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"
[ -n "$SDK" ] || { echo 'Set ANDROID_SDK_ROOT to the Android SDK directory' >&2; exit 1; }
case "$(uname -s)" in
  MINGW*|MSYS*|CYGWIN*)
    HOST=windows-x86_64
    SDK="$(cygpath -au "$SDK")"
    # Current FFmpeg generates a few target tables with a native C11 compiler.
    # MSYS2: pacman -S mingw-w64-ucrt-x86_64-gcc
    export PATH="/ucrt64/bin:$PATH"
    ;;
  Darwin*) HOST=darwin-x86_64 ;;
  *) HOST=linux-x86_64 ;;
esac
TOOLCHAIN="$SDK/ndk/$NDK_VERSION/toolchains/llvm/prebuilt/$HOST/bin"
[ -d "$TOOLCHAIN" ] || { echo "Missing NDK $NDK_VERSION: $TOOLCHAIN" >&2; exit 1; }
# Keep the native host compiler's DLLs before NDK's older libwinpthread DLL.
# Every Android compiler/binutil below is selected by its absolute path.
export PATH="$PATH:$TOOLCHAIN"
JOBS="${NOVUM_NATIVE_JOBS:-4}"
API=24
PYTHON="${PYTHON:-python3}"
command -v "$PYTHON" >/dev/null || { echo 'Python 3 is required (set PYTHON for a native Windows interpreter)' >&2; exit 1; }
mkdir -p "$WORK/source" "$WORK/build" "$WORK/output"
ARCHIVE="$WORK/ffmpeg-$COMMIT.tar.gz"
if [ ! -f "$ARCHIVE" ]; then
  curl --fail --location --retry 3 "https://codeload.github.com/FFmpeg/FFmpeg/tar.gz/$COMMIT" -o "$ARCHIVE.part"
  echo "$SOURCE_SHA  $ARCHIVE.part" | sha256sum -c -
  mv "$ARCHIVE.part" "$ARCHIVE"
fi
echo "$SOURCE_SHA  $ARCHIVE" | sha256sum -c -
echo '41df5650fc89853c0ce151ec8da8f8368396e5a2f575fbf518a0a3aefb25f275  '"$HERE/vendor/mklibffmpeg.sh" | sha256sum -c -
echo '0b58d517d91402e142c211251cd6e71943b11b8429fd106d65e84896136419bf  '"$HERE/vendor/libffmpegres.rc.in" | sha256sum -c -
"$PYTHON" "$HERE/prepare_merge.py" --vendor "$HERE/vendor" --output "$WORK/merge"
SOURCE="$WORK/source/FFmpeg-$COMMIT"
[ -f "$SOURCE/configure" ] || tar -xzf "$ARCHIVE" -C "$WORK/source"
# Do not auto-detect host libraries: the standalone runtime deliberately has no
# external TLS/crypto dependency. HTTPS is verified by the Android host proxy.
COMMON=(
  --target-os=android --enable-cross-compile --enable-shared --disable-static
  --enable-pic --disable-autodetect --disable-gpl --disable-version3 --disable-nonfree
  --disable-doc --disable-programs --disable-debug --disable-avdevice
  --disable-vulkan --disable-v4l2-m2m --disable-openssl --disable-gnutls --disable-mbedtls --disable-libtls
  --enable-jni --enable-mediacodec --enable-zlib --enable-small --enable-runtime-cpudetect
  --extra-version=novum-lgpl-464fc8c --disable-encoders --disable-muxers --disable-filters
  '--enable-encoder=pcm_s16le,rawvideo,wrapped_avframe,mjpeg,png'
  '--enable-muxer=wav,image2,mjpeg,null,rawvideo'
  '--enable-filter=anull,null,aformat,aresample,atempo,volume,format,scale,crop,pad,transpose,hflip,vflip,rotate,overlay,tonemap'
  --disable-protocols '--enable-protocol=file,pipe,fd,http,httpproxy,tcp,crypto,data,concat,concatf,subfile,cache,async'
  --extra-cflags=-fPIC
  '--extra-ldflags=-Wl,-z,max-page-size=16384 -Wl,-z,relro -Wl,-z,now'
)
# Native FFmpeg decoders/demuxers/parsers remain enabled, including subtitle
# demuxing. GPL and external-only implementations stay disabled by configure.
for ABI in ${NOVUM_MDK_RUNTIME_ABIS:-armeabi-v7a arm64-v8a}; do
  EXTRA=()
  case "$ABI" in
    armeabi-v7a) ARCH=arm; CPU=armv7-a; TARGET=armv7a-linux-androideabi; EXTRA+=(--enable-neon --enable-thumb '--extra-cflags=-fPIC -march=armv7-a -mfloat-abi=softfp') ;;
    arm64-v8a) ARCH=aarch64; CPU=armv8-a; TARGET=aarch64-linux-android ;;
    *) echo "Unsupported production ABI: $ABI" >&2; exit 1 ;;
  esac
  BUILD="$WORK/build/$ABI"
  OUT="$WORK/output/$ABI"
  mkdir -p "$BUILD" "$OUT"
  if "$PYTHON" "$HERE/verify.py" --work "$WORK" --ndk "$SDK/ndk/$NDK_VERSION" --abis "$ABI" --cache-valid >"$BUILD/cache-check.log" 2>&1; then
    cat "$BUILD/cache-check.log"
    continue
  fi
  (
    cd "$BUILD"
    "$SOURCE/configure" --prefix="$OUT" --arch="$ARCH" --cpu="$CPU" \
      --cc="$TOOLCHAIN/${TARGET}${API}-clang" --cxx="$TOOLCHAIN/${TARGET}${API}-clang++" \
      --ar="$TOOLCHAIN/llvm-ar" --nm="$TOOLCHAIN/llvm-nm" \
      --ranlib="$TOOLCHAIN/llvm-ranlib" --strip="$TOOLCHAIN/llvm-strip" \
      "${COMMON[@]}" "${EXTRA[@]}"
    make -j"$JOBS"
    bash "$WORK/merge/mklibffmpeg.sh" "$BUILD" "$OUT"
    cp config.h config_components.h ffbuild/config.mak ffbuild/config.log "$OUT/"
    cp "$SOURCE/COPYING.LGPLv2.1" "$SOURCE/LICENSE.md" "$OUT/"
    cp "$HERE/build.sh" "$OUT/build.sh"
    "$TOOLCHAIN/${TARGET}${API}-clang" -std=c11 -fPIE -pie \
      -I"$BUILD" -I"$SOURCE" "$HERE/smoke.c" -L"$OUT/lib" -lffmpeg \
      '-Wl,-rpath,$ORIGIN' -Wl,-z,max-page-size=16384 -o "$OUT/mdk-ffmpeg-smoke"
    sha256sum "$OUT/lib/libffmpeg.so"
  )
  "$PYTHON" "$HERE/verify.py" --work "$WORK" --ndk "$SDK/ndk/$NDK_VERSION" --abis "$ABI"
done
"$PYTHON" "$HERE/verify.py" --work "$WORK" --ndk "$SDK/ndk/$NDK_VERSION" --abis ${NOVUM_MDK_RUNTIME_ABIS:-armeabi-v7a arm64-v8a}
echo "Built isolated MDK FFmpeg runtime: $WORK/output"
