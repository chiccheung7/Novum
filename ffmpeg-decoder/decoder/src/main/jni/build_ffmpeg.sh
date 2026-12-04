#!/usr/bin/env bash
set -euo pipefail
FFMPEG_MODULE_PATH="$1"
NDK_PATH="$2"
HOST_PLATFORM="$3"
ANDROID_API="$4"
ENABLED_DECODERS=("${@:5}")
FFMPEG_SOURCE="${NOVUM_FFMPEG_SOURCE:-$FFMPEG_MODULE_PATH/jni/ffmpeg-6.0.1}"
TOOLCHAIN_PREFIX="$NDK_PATH/toolchains/llvm/prebuilt/$HOST_PLATFORM/bin"
JOBS="${NOVUM_NATIVE_JOBS:-8}"
ABIS="${NOVUM_FFMPEG_ABIS:-armeabi-v7a arm64-v8a}"
export PATH="$TOOLCHAIN_PREFIX:$PATH"
[ -d "$TOOLCHAIN_PREFIX" ] || { echo "NDK toolchain missing: $TOOLCHAIN_PREFIX" >&2; exit 1; }
COMMON_OPTIONS=(
  --target-os=android --enable-cross-compile --enable-static --disable-shared
  --enable-pic --disable-doc --disable-programs --disable-everything
  --disable-avdevice --disable-avformat --disable-postproc --disable-avfilter
  --disable-symver --enable-swresample --enable-swscale --disable-v4l2-m2m --disable-vulkan
  --extra-cflags=-fPIC --extra-ldflags=-Wl,-z,max-page-size=16384
)
for decoder in "${ENABLED_DECODERS[@]}"; do COMMON_OPTIONS+=("--enable-decoder=$decoder"); done
COMMON_OPTIONS+=(--enable-libdav1d --pkg-config=pkg-config --pkg-config-flags=--static)
for parser in h264 hevc mpegvideo mpeg4video vc1 vp8 vp9 av1; do COMMON_OPTIONS+=("--enable-parser=$parser"); done
cd "$FFMPEG_SOURCE"
for abi in $ABIS; do
  extra=()
  case "$abi" in
    armeabi-v7a) arch=arm; cpu=armv7-a; target=armv7a-linux-androideabi; extra+=("--extra-cflags=-fPIC -march=armv7-a -mfloat-abi=softfp") ;;
    arm64-v8a) arch=aarch64; cpu=armv8-a; target=aarch64-linux-android ;;
    x86) arch=x86; cpu=i686; target=i686-linux-android; extra+=(--disable-asm) ;;
    x86_64) arch=x86_64; cpu=x86-64; target=x86_64-linux-android; extra+=(--disable-asm) ;;
    *) echo "Unsupported ABI: $abi" >&2; exit 1 ;;
  esac
  compiler="$TOOLCHAIN_PREFIX/${target}${ANDROID_API}-clang"
  [ -f "$compiler" ] || { echo "Compiler missing: $compiler" >&2; exit 1; }
  dav1d="${NOVUM_DAV1D_ROOT:?Run ffmpeg-decoder/build.sh to prepare dav1d}/$abi"
  [ -s "$dav1d/.novum-build-fingerprint" ] && [ -s "$dav1d/lib/libdav1d.a" ] || {
    echo "Missing verified dav1d static library: $abi" >&2; exit 1;
  }
  export PKG_CONFIG_LIBDIR="$dav1d/lib/pkgconfig" PKG_CONFIG_PATH=
  pkg-config --atleast-version=1.5.5 dav1d || { echo "dav1d pkg-config failed for $abi" >&2; exit 1; }
  fingerprint="$(
    { printf '%s\n' "${NOVUM_FFMPEG_SOURCE_SHA256:-unverified}" "$abi" "$ANDROID_API" "${COMMON_OPTIONS[*]}" "${extra[*]}";
      cat "$NDK_PATH/source.properties" "$dav1d/.novum-build-fingerprint";
      sha256sum "$FFMPEG_SOURCE/configure" "$0" "$dav1d/lib/libdav1d.a"; } | sha256sum | cut -d' ' -f1
  )"
  stamp="android-libs/$abi/.novum-build-fingerprint"
  if [ -f "$stamp" ] && [ "$(cat "$stamp")" = "$fingerprint" ] &&
     [ -s "android-libs/$abi/libavcodec.a" ] && [ -s "android-libs/$abi/libswscale.a" ] &&
     [ -s "android-libs/$abi/libavutil.a" ] && [ -s "android-libs/$abi/libswresample.a" ]; then
    echo "Verified native cache: $abi ($fingerprint)"
    continue
  fi
  echo "Building FFmpeg $abi: ${ENABLED_DECODERS[*]} ($fingerprint)"
  [ ! -f ffbuild/config.mak ] || make distclean >/dev/null
  ./configure --libdir="android-libs/$abi" --incdir="$(pwd)/android-libs/$abi/include" --arch="$arch" --cpu="$cpu" \
    --cc="$compiler" --cxx="$TOOLCHAIN_PREFIX/${target}${ANDROID_API}-clang++" \
    --nm="$TOOLCHAIN_PREFIX/llvm-nm" --ar="$TOOLCHAIN_PREFIX/llvm-ar" \
    --ranlib="$TOOLCHAIN_PREFIX/llvm-ranlib" --strip="$TOOLCHAIN_PREFIX/llvm-strip" \
    "${COMMON_OPTIONS[@]}" "${extra[@]}"
  make -j"$JOBS"
  make install-libs install-headers
  printf '%s\n' "$fingerprint" > "$stamp"
done
