// Copyright 2026 Novum contributors. Licensed under the Apache License, Version 2.0.
#include <jni.h>
#include <android/native_window_jni.h>
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <new>
#include "video_conversion_cache.h"
#include "video_surface_renderer.h"
extern "C" {
#include <libavcodec/avcodec.h>
#include <libavutil/imgutils.h>
#include <libavutil/pixdesc.h>
#include <libswscale/swscale.h>
}

namespace {
constexpr int64_t kMaxPixels = 4096LL * 2304;
using novum::VideoConversionCache;
struct VideoContext { AVCodecContext* codec; AVPacket* packet; VideoConversionCache* conversion; };
struct VideoFrame { AVFrame* frame; int width; int height; VideoConversionCache* conversion; };
// Owned by the playback renderer, independently of codec/frame references on the worker thread.
struct SurfaceOutput {
  novum::VideoSurfaceRenderer gpu;
  ANativeWindow* window = nullptr;
  bool cpuOnly = false;
  ~SurfaceOutput() {
    gpu.reset();
    if (window) ANativeWindow_release(window);
  }
};
void fail(JNIEnv* env, const char* text) {
  if (!env->ExceptionCheck()) {
    jclass exception = env->FindClass("androidx/media3/decoder/ffmpeg/FfmpegDecoderException");
    if (exception) env->ThrowNew(exception, text);
  }
}
void failCode(JNIEnv* env, const char* action, int code) {
  char detail[AV_ERROR_MAX_STRING_SIZE];
  av_strerror(code, detail, sizeof(detail));
  char message[256];
  snprintf(message, sizeof(message), "%s: %s", action, detail);
  fail(env, message);
}
void closeContext(VideoContext* ctx) {
  if (!ctx) return;
  av_packet_free(&ctx->packet);
  avcodec_free_context(&ctx->codec);
  if (ctx->conversion) ctx->conversion->release();
  delete ctx;
}
void closeFrame(VideoFrame* frame) {
  if (!frame) return;
  av_frame_free(&frame->frame);
  frame->conversion->release();
  delete frame;
}
int scale(VideoFrame* decoded, AVPixelFormat targetFormat, uint8_t* const target[4],
          const int strides[4]) {
  return decoded->conversion->scale(decoded->frame, decoded->width, decoded->height,
      targetFormat, target, strides);
}
void renderCpu(JNIEnv* env, VideoFrame* frame, ANativeWindow* window) {
  if (VideoConversionCache::matrixFor(frame->frame) < 0) {
    fail(env, "Unsupported decoded video color matrix"); return;
  }
  int result = ANativeWindow_setBuffersGeometry(window, frame->width, frame->height, WINDOW_FORMAT_RGBA_8888);
  ANativeWindow_Buffer buffer{};
  if (result == 0) result = ANativeWindow_lock(window, &buffer, nullptr);
  if (result != 0) { fail(env, "Unable to lock video surface"); return; }
  uint8_t* planes[] = {static_cast<uint8_t*>(buffer.bits), nullptr, nullptr, nullptr};
  const bool valid = buffer.width >= frame->width && buffer.height >= frame->height && buffer.bits
      && buffer.stride >= frame->width && buffer.stride <= INT32_MAX / 4
      && buffer.format == WINDOW_FORMAT_RGBA_8888;
  int strides[] = {valid ? buffer.stride * 4 : 0, 0, 0, 0};
  int converted = valid ? scale(frame, AV_PIX_FMT_RGBA, planes, strides) : AVERROR(EINVAL);
  int posted = ANativeWindow_unlockAndPost(window);
  if (converted != frame->height) fail(env, "SDR surface conversion failed");
  else if (posted != 0) fail(env, "Unable to post video surface");
}
} // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_androidx_media3_decoder_ffmpeg_FfmpegVideoDecoder_nativeInitialize(
    JNIEnv* env, jclass, jstring name, jbyteArray extra, jint threads, jint width, jint height, jfloat ratio) {
  const char* codecName = env->GetStringUTFChars(name, nullptr);
  if (!codecName) return 0;
  const AVCodec* decoder = avcodec_find_decoder_by_name(codecName);
  env->ReleaseStringUTFChars(name, codecName);
  if (!decoder || decoder->type != AVMEDIA_TYPE_VIDEO) { fail(env, "Missing software video decoder"); return 0; }
  VideoContext* ctx = new(std::nothrow) VideoContext{};
  if (!ctx) { fail(env, "Video context allocation failed"); return 0; }
  ctx->codec = avcodec_alloc_context3(decoder);
  ctx->packet = av_packet_alloc();
  ctx->conversion = VideoConversionCache::create();
  if (!ctx->codec || !ctx->packet || !ctx->conversion) {
    closeContext(ctx); fail(env, "Codec allocation failed"); return 0;
  }
  AVCodecContext* codec = ctx->codec;
  codec->thread_count = std::max(1, std::min(threads, 4));
  codec->thread_type = FF_THREAD_FRAME | FF_THREAD_SLICE;
  codec->pkt_timebase = AVRational{1, 1000000};
  codec->max_pixels = kMaxPixels;
  if (width > 0 && height > 0) {
    if (width > 4096 || height > 4096 || static_cast<int64_t>(width) * height > kMaxPixels) {
      closeContext(ctx); fail(env, "Video dimensions exceed software decoder limit"); return 0;
    }
    codec->width = width; codec->height = height;
  }
  if (std::isfinite(ratio) && ratio > 0 && ratio < 100) codec->sample_aspect_ratio = av_d2q(ratio, 10000);
  const jsize size = env->GetArrayLength(extra);
  if (size > 8 * 1024 * 1024) { closeContext(ctx); fail(env, "Codec extradata too large"); return 0; }
  if (size) {
    codec->extradata = static_cast<uint8_t*>(av_mallocz(static_cast<size_t>(size) + AV_INPUT_BUFFER_PADDING_SIZE));
    if (!codec->extradata) { closeContext(ctx); fail(env, "Extradata allocation failed"); return 0; }
    codec->extradata_size = size;
    env->GetByteArrayRegion(extra, 0, size, reinterpret_cast<jbyte*>(codec->extradata));
    if (env->ExceptionCheck()) { closeContext(ctx); return 0; }
  }
  int result = avcodec_open2(codec, decoder, nullptr);
  if (result < 0) { closeContext(ctx); failCode(env, "Open video decoder", result); return 0; }
  return reinterpret_cast<jlong>(ctx);
}

extern "C" JNIEXPORT jint JNICALL
Java_androidx_media3_decoder_ffmpeg_FfmpegVideoDecoder_nativeSend(
    JNIEnv* env, jclass, jlong handle, jobject data, jint size, jlong pts, jboolean key) {
  auto* ctx = reinterpret_cast<VideoContext*>(handle);
  if (!ctx) { fail(env, "Video decoder released"); return -1; }
  int result;
  if (!data) result = avcodec_send_packet(ctx->codec, nullptr); // Drain delayed B-frames.
  else {
    uint8_t* input = static_cast<uint8_t*>(env->GetDirectBufferAddress(data));
    jlong capacity = env->GetDirectBufferCapacity(data);
    // Media3 flips buffers with position=0. Packet copy guarantees required zero tail padding.
    if (!input || size < 0 || size > capacity || size > 64 * 1024 * 1024) {
      fail(env, "Invalid video packet"); return -1;
    }
    av_packet_unref(ctx->packet);
    result = av_new_packet(ctx->packet, size);
    if (result < 0) { failCode(env, "Allocate video packet", result); return -1; }
    memcpy(ctx->packet->data, input, size);
    ctx->packet->pts = pts;
    ctx->packet->dts = AV_NOPTS_VALUE;
    if (key) ctx->packet->flags |= AV_PKT_FLAG_KEY;
    result = avcodec_send_packet(ctx->codec, ctx->packet);
    av_packet_unref(ctx->packet);
  }
  if (result == AVERROR(EAGAIN)) return 1;
  if (result < 0) { failCode(env, "Send video packet", result); return -1; }
  return 0;
}

extern "C" JNIEXPORT jint JNICALL
Java_androidx_media3_decoder_ffmpeg_FfmpegVideoDecoder_nativeReceive(
    JNIEnv* env, jclass, jlong handle, jobject output, jint mode) {
  auto* ctx = reinterpret_cast<VideoContext*>(handle);
  if (!ctx) { fail(env, "Video decoder released"); return -1; }
  AVFrame* frame = av_frame_alloc();
  if (!frame) { fail(env, "Video frame allocation failed"); return -1; }
  int result = avcodec_receive_frame(ctx->codec, frame);
  if (result < 0) {
    av_frame_free(&frame);
    if (result == AVERROR(EAGAIN)) return 0;
    if (result == AVERROR_EOF) return 2;
    failCode(env, "Receive video frame", result); return -1;
  }
  if (frame->color_trc == AVCOL_TRC_SMPTE2084 || frame->color_trc == AVCOL_TRC_ARIB_STD_B67
      || frame->color_primaries == AVCOL_PRI_BT2020 || frame->colorspace == AVCOL_SPC_BT2020_NCL
      || frame->colorspace == AVCOL_SPC_BT2020_CL || av_frame_get_side_data(frame, AV_FRAME_DATA_DOVI_METADATA)) {
    av_frame_free(&frame); fail(env, "HDR/Dolby Vision requires an HDR capable output path"); return -1;
  }
  result = av_frame_apply_cropping(frame, 0);
  const AVPixFmtDescriptor* pixel = av_pix_fmt_desc_get(static_cast<AVPixelFormat>(frame->format));
  // Codec strings/color metadata can be absent or wrong. Enforce the AV1 contract on actual
  // decoded pixels too; dav1d's wider profile/12-bit capability is not our display guarantee.
  const int matrix = VideoConversionCache::matrixFor(frame);
  if (ctx->codec->codec_id == AV_CODEC_ID_AV1
      && ((ctx->codec->profile != FF_PROFILE_UNKNOWN && ctx->codec->profile != FF_PROFILE_AV1_MAIN)
          || (frame->format != AV_PIX_FMT_YUV420P && frame->format != AV_PIX_FMT_YUV420P10LE)
          || matrix < 0)) {
    av_frame_free(&frame); fail(env, "AV1 requires supported SDR matrices and Main profile 8/10-bit 4:2:0"); return -1;
  }
  if (result < 0 || !pixel || (pixel->flags & AV_PIX_FMT_FLAG_HWACCEL) || frame->width < 1 || frame->height < 1
      || frame->width > 4096 || frame->height > 4096 || static_cast<int64_t>(frame->width) * frame->height > kMaxPixels) {
    av_frame_free(&frame); fail(env, "Unsupported decoded video frame"); return -1;
  }
  if (matrix < 0) {
    av_frame_free(&frame); fail(env, "Unsupported decoded video color matrix"); return -1;
  }
  int width = frame->width;
  AVRational sar = frame->sample_aspect_ratio;
  if (sar.num > 0 && sar.den > 0) {
    int64_t displayWidth = av_rescale_rnd(width, sar.num, sar.den, AV_ROUND_NEAR_INF);
    if (displayWidth < 1 || displayWidth > 4096 || displayWidth * frame->height > kMaxPixels) {
      av_frame_free(&frame); fail(env, "Invalid video sample aspect ratio"); return -1;
    }
    width = static_cast<int>(displayWidth);
  }
  auto* decoded = new(std::nothrow) VideoFrame{frame, width, frame->height, ctx->conversion};
  if (!decoded) { av_frame_free(&frame); fail(env, "Video frame allocation failed"); return -1; }
  decoded->conversion->retain();
  jclass cls = env->GetObjectClass(output);
  // best_effort_timestamp is in codec.pkt_timebase, including reordered frames. Never substitute input PTS.
  int64_t pts = frame->best_effort_timestamp;
  if (pts == AV_NOPTS_VALUE) pts = frame->pts;
  if (pts == AV_NOPTS_VALUE) { closeFrame(decoded); fail(env, "Video frame has no presentation timestamp"); return -1; }
  jmethodID init = env->GetMethodID(cls, "init", "(JILjava/nio/ByteBuffer;)V");
  env->CallVoidMethod(output, init, static_cast<jlong>(pts), mode, nullptr);
  if (env->ExceptionCheck()) { closeFrame(decoded); return -1; }
  env->SetIntField(output, env->GetFieldID(cls, "width", "I"), width);
  env->SetIntField(output, env->GetFieldID(cls, "height", "I"), frame->height);
  if (mode == 0) { // C.VIDEO_OUTPUT_MODE_YUV: optional Media3 YUV output consumer.
    const int uvStride = (width + 1) / 2;
    jmethodID initYuv = env->GetMethodID(cls, "initForYuvFrame", "(IIIII)Z");
    bool ready = env->CallBooleanMethod(output, initYuv, width, frame->height, width, uvStride,
        matrix == SWS_CS_ITU709 ? 2 : 1);
    if (!ready || env->ExceptionCheck()) { closeFrame(decoded); fail(env, "YUV output allocation failed"); return -1; }
    jobject buffer = env->GetObjectField(output, env->GetFieldID(cls, "data", "Ljava/nio/ByteBuffer;"));
    auto* y = static_cast<uint8_t*>(env->GetDirectBufferAddress(buffer));
    if (!y) { closeFrame(decoded); fail(env, "Missing YUV output buffer"); return -1; }
    const size_t yLength = static_cast<size_t>(width) * frame->height;
    const size_t uvLength = static_cast<size_t>(uvStride) * ((frame->height + 1) / 2);
    uint8_t* planes[] = {y, y + yLength, y + yLength + uvLength, nullptr};
    int strides[] = {width, uvStride, uvStride, 0};
    if (scale(decoded, AV_PIX_FMT_YUV420P, planes, strides) != frame->height) {
      closeFrame(decoded); fail(env, "YUV conversion failed"); return -1;
    }
  }
  env->SetLongField(output, env->GetFieldID(cls, "decoderPrivate", "J"), reinterpret_cast<jlong>(decoded));
  if (env->ExceptionCheck()) { closeFrame(decoded); return -1; }
  return 1;
}

extern "C" JNIEXPORT void JNICALL
Java_androidx_media3_decoder_ffmpeg_FfmpegVideoDecoder_nativeFlush(JNIEnv*, jclass, jlong handle) {
  auto* ctx = reinterpret_cast<VideoContext*>(handle);
  if (ctx) { avcodec_flush_buffers(ctx->codec); av_packet_unref(ctx->packet); }
}
extern "C" JNIEXPORT void JNICALL
Java_androidx_media3_decoder_ffmpeg_FfmpegVideoDecoder_nativeRelease(JNIEnv*, jclass, jlong handle) {
  closeContext(reinterpret_cast<VideoContext*>(handle));
}
extern "C" JNIEXPORT void JNICALL
Java_androidx_media3_decoder_ffmpeg_FfmpegVideoDecoder_nativeReleaseFrame(JNIEnv*, jclass, jlong handle) {
  closeFrame(reinterpret_cast<VideoFrame*>(handle));
}
extern "C" JNIEXPORT void JNICALL
Java_androidx_media3_decoder_ffmpeg_FfmpegVideoDecoder_nativeRender(
    JNIEnv* env, jclass, jlong handle, jobject surface) {
  auto* frame = reinterpret_cast<VideoFrame*>(handle);
  if (!frame) return;
  ANativeWindow* window = ANativeWindow_fromSurface(env, surface);
  if (!window) { if (!env->ExceptionCheck()) fail(env, "Video surface unavailable"); return; }
  renderCpu(env, frame, window);
  ANativeWindow_release(window);
}

extern "C" JNIEXPORT jlong JNICALL
Java_androidx_media3_decoder_ffmpeg_FfmpegVideoSurface_nativeCreate(JNIEnv*, jclass) {
  return reinterpret_cast<jlong>(new(std::nothrow) SurfaceOutput);
}

extern "C" JNIEXPORT jint JNICALL
Java_androidx_media3_decoder_ffmpeg_FfmpegVideoSurface_nativeRender(
    JNIEnv* env, jclass, jlong outputHandle, jlong frameHandle, jobject surface) {
  auto* output = reinterpret_cast<SurfaceOutput*>(outputHandle);
  auto* frame = reinterpret_cast<VideoFrame*>(frameHandle);
  if (!output || !frame) { fail(env, "Video output released"); return 0; }
  if (VideoConversionCache::matrixFor(frame->frame) < 0) {
    fail(env, "Unsupported decoded video color matrix"); return 0;
  }
  ANativeWindow* window = ANativeWindow_fromSurface(env, surface);
  if (!window) { if (!env->ExceptionCheck()) fail(env, "Video surface unavailable"); return 0; }
  if (window != output->window) {
    output->gpu.reset();
    if (output->window) ANativeWindow_release(output->window);
    output->window = window;  // Adopt the fromSurface reference for the lifetime of this binding.
    output->cpuOnly = false;
  } else ANativeWindow_release(window);
  if (!output->cpuOnly) {
    if (output->gpu.render(output->window, frame->frame, frame->width, frame->height)) return 1;
    // An EGL producer must be disconnected before CPU lock. Once CPU is connected, do not
    // repeatedly attempt to connect EGL to the same native window on every following frame.
    output->gpu.reset();
    output->cpuOnly = true;
  }
  renderCpu(env, frame, output->window);
  return 0;
}

extern "C" JNIEXPORT void JNICALL
Java_androidx_media3_decoder_ffmpeg_FfmpegVideoSurface_nativeRelease(
    JNIEnv*, jclass, jlong output) {
  delete reinterpret_cast<SurfaceOutput*>(output);
}
