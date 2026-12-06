// Copyright 2026 Novum contributors. Licensed under the Apache License, Version 2.0.
#include <jni.h>
#include <android/native_window_jni.h>
#include <EGL/egl.h>
#include <GLES2/gl2.h>
#include <algorithm>
#include <cmath>
#include <cstdlib>
#include <cstdint>
#include <cstring>
#include <memory>
#include <stdexcept>
#include <vector>
#include "video_surface_renderer.h"
extern "C" {
#include <libavutil/frame.h>
#include <libavutil/imgutils.h>
#include <libavutil/pixdesc.h>
#include <libswscale/swscale.h>
}

namespace {
void check(bool value, const char* message) {
  if (!value) throw std::runtime_error(message);
}
void failure(JNIEnv* env, const char* message) {
  if (!env->ExceptionCheck()) env->ThrowNew(env->FindClass("java/lang/AssertionError"), message);
}
struct Window {
  ANativeWindow* value;
  Window(JNIEnv* env, jobject surface) : value(ANativeWindow_fromSurface(env, surface)) {
    check(value, "ImageReader must provide a native window");
  }
  ~Window() { ANativeWindow_release(value); }
};
struct Session {
  novum::VideoSurfaceRenderer renderer;
  novum::VideoSurfaceRenderer secondary;
  EGLDisplay outerDisplay = eglGetCurrentDisplay();
  EGLContext outerContext = eglGetCurrentContext();
  EGLSurface outerDraw = eglGetCurrentSurface(EGL_DRAW);
  EGLSurface outerRead = eglGetCurrentSurface(EGL_READ);
  EGLDisplay display = EGL_NO_DISPLAY;
  EGLContext context = EGL_NO_CONTEXT;
  EGLSurface pbuffer = EGL_NO_SURFACE;

  Session() {
    try {
      display = eglGetDisplay(EGL_DEFAULT_DISPLAY);
      check(display != EGL_NO_DISPLAY && eglInitialize(display, nullptr, nullptr),
          "Initialize test's independent EGL display reference");
      EGLConfig config;
      EGLint count;
      const EGLint attributes[] = {EGL_SURFACE_TYPE, EGL_PBUFFER_BIT,
          EGL_RENDERABLE_TYPE, EGL_OPENGL_ES2_BIT, EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8,
          EGL_BLUE_SIZE, 8, EGL_ALPHA_SIZE, 8, EGL_NONE};
      check(eglChooseConfig(display, attributes, &config, 1, &count) && count == 1,
          "Select test pbuffer configuration");
      check(eglBindAPI(EGL_OPENGL_ES_API), "Bind test GL API");
      const EGLint contextAttributes[] = {EGL_CONTEXT_CLIENT_VERSION, 2, EGL_NONE};
      context = eglCreateContext(display, config, EGL_NO_CONTEXT, contextAttributes);
      check(context != EGL_NO_CONTEXT, "Create test EGL context");
      const EGLint pbufferAttributes[] = {EGL_WIDTH, 2, EGL_HEIGHT, 2, EGL_NONE};
      pbuffer = eglCreatePbufferSurface(display, config, pbufferAttributes);
      check(pbuffer != EGL_NO_SURFACE, "Create test EGL pbuffer");
      check(eglMakeCurrent(display, pbuffer, pbuffer, context), "Bind independent caller context");
      glViewport(3, 4, 5, 6);
      glClearColor(.125f, .25f, .5f, 1.f);
      verify();
    } catch (...) { clean(); throw; }
  }
  ~Session() { clean(); }
  void verify() const {
    check(eglGetCurrentDisplay() == display && eglGetCurrentContext() == context
        && eglGetCurrentSurface(EGL_DRAW) == pbuffer
        && eglGetCurrentSurface(EGL_READ) == pbuffer,
        "Production render/reset must preserve caller's current EGL context and surfaces");
    check(eglQueryAPI() == EGL_OPENGL_ES_API, "Production render/reset must preserve EGL API");
    GLint viewport[4]{};
    glGetIntegerv(GL_VIEWPORT, viewport);
    check(viewport[0] == 3 && viewport[1] == 4 && viewport[2] == 5 && viewport[3] == 6,
        "Production render/reset changed caller's GL state");
    // A stale EGL display/context handle can compare equal after termination. Execute GL and
    // read back the caller's own target too, so reset cannot silently invalidate another owner.
    glClear(GL_COLOR_BUFFER_BIT);
    uint8_t pixel[4]{};
    glReadPixels(0, 0, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, pixel);
    check(glGetError() == GL_NO_ERROR && std::abs(int(pixel[0]) - 32) <= 1
        && std::abs(int(pixel[1]) - 64) <= 1 && std::abs(int(pixel[2]) - 128) <= 1,
        "Caller's EGL context must remain usable after production render/reset");
  }
  void clean() {
    renderer.reset();
    secondary.reset();
    if (display != EGL_NO_DISPLAY) {
      eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
      if (pbuffer != EGL_NO_SURFACE) eglDestroySurface(display, pbuffer);
      if (context != EGL_NO_CONTEXT) eglDestroyContext(display, context);
      if (outerDisplay != EGL_NO_DISPLAY) eglMakeCurrent(outerDisplay, outerDraw, outerRead, outerContext);
      eglTerminate(display);
    }
    display = EGL_NO_DISPLAY; context = EGL_NO_CONTEXT; pbuffer = EGL_NO_SURFACE;
  }
};

AVPixelFormat formatFor(int fixture) {
  switch (fixture) {
    case 0: return AV_PIX_FMT_YUV420P;
    case 1: return AV_PIX_FMT_YUV422P;
    case 2: return AV_PIX_FMT_YUV444P;
    case 3: return AV_PIX_FMT_NV12;
    case 4: return AV_PIX_FMT_NV21;
    case 5: return AV_PIX_FMT_YUVJ420P;
    case 6: return AV_PIX_FMT_YUVJ422P;
    case 7: return AV_PIX_FMT_YUVJ444P;
    default: throw std::runtime_error("Unknown test pixel layout");
  }
}
AVColorSpace matrixFor(int fixture) {
  switch (fixture) {
    case 0: return AVCOL_SPC_SMPTE170M;
    case 1: return AVCOL_SPC_BT709;
    case 2: return AVCOL_SPC_FCC;
    case 3: return AVCOL_SPC_SMPTE240M;
    case 4: return AVCOL_SPC_UNSPECIFIED;
    default: throw std::runtime_error("Unknown test color matrix");
  }
}
AVChromaLocation chromaFor(int fixture) {
  switch (fixture) {
    case 0: return AVCHROMA_LOC_CENTER;
    case 1: return AVCHROMA_LOC_LEFT;
    case 2: return AVCHROMA_LOC_TOPLEFT;
    case 3: return AVCHROMA_LOC_BOTTOM;
    default: throw std::runtime_error("Unknown chroma siting");
  }
}
struct Frame {
  AVFrame* value = av_frame_alloc();
  Frame(AVPixelFormat format, int width, int height) {
    check(value, "Allocate fixture frame");
    value->format = format; value->width = width; value->height = height;
    value->colorspace = AVCOL_SPC_SMPTE170M;
    value->color_range = AVCOL_RANGE_MPEG;
    if (av_frame_get_buffer(value, 32) < 0) {
      av_frame_free(&value); throw std::runtime_error("Allocate aligned fixture pixels");
    }
  }
  ~Frame() { av_frame_free(&value); }
  Frame(const Frame&) = delete;
  void fill(bool negative, bool ramp = false) {
    const auto format = static_cast<AVPixelFormat>(value->format);
    const AVPixFmtDescriptor* descriptor = av_pix_fmt_desc_get(format);
    const int horizontal = 1 << descriptor->log2_chroma_w;
    const int vertical = 1 << descriptor->log2_chroma_h;
    const bool interleaved = format == AV_PIX_FMT_NV12 || format == AV_PIX_FMT_NV21;
    const uint8_t yValues[] = {40, 90, 150, 210};
    const uint8_t uValues[] = {80, 180, 110, 145};
    const uint8_t vValues[] = {180, 110, 160, 70};
    const int planeCount = interleaved ? 2 : 3;
    for (int plane = 0; plane < planeCount; plane++) {
      const int width = plane == 0 ? value->width : (value->width + horizontal - 1) / horizontal;
      const int height = plane == 0 ? value->height : (value->height + vertical - 1) / vertical;
      const int channels = plane != 0 && interleaved ? 2 : 1;
      for (int y = 0; y < height; y++) {
        uint8_t* row = value->data[plane] + y * value->linesize[plane];
        std::memset(row, 0xe5, value->linesize[plane]); // Visible pixels must never read padding.
        for (int x = 0; x < width; x++) {
          const int lumaX = plane ? x * horizontal : x;
          const int lumaY = plane ? y * vertical : y;
          const int quadrant = (lumaX >= value->width / 2 ? 1 : 0)
              + (lumaY >= value->height / 2 ? 2 : 0);
          const uint8_t u = ramp ? 64 + 14 * x + 3 * y : uValues[quadrant];
          const uint8_t v = ramp ? 160 - 5 * x + 7 * y : vValues[quadrant];
          if (plane == 0) row[x] = ramp ? 128 : yValues[quadrant];
          else if (!interleaved) row[x] = plane == 1 ? u : v;
          else {
            row[channels * x] = format == AV_PIX_FMT_NV12 ? u : v;
            row[channels * x + 1] = format == AV_PIX_FMT_NV12 ? v : u;
          }
        }
      }
      if (negative) {
        value->data[plane] += (height - 1) * value->linesize[plane];
        value->linesize[plane] = -value->linesize[plane];
      }
    }
  }
};

// Independent pixel oracle: fresh libswscale, not production conversion-cache/GPU coefficients.
std::vector<uint8_t> reference(const AVFrame* source, int displayWidth) {
  const auto format = static_cast<AVPixelFormat>(source->format);
  SwsContext* context = sws_getContext(source->width, source->height, format,
      displayWidth, source->height, AV_PIX_FMT_RGBA, SWS_BILINEAR | SWS_ACCURATE_RND,
      nullptr, nullptr, nullptr);
  check(context, "Allocate independent swscale reference");
  const std::unique_ptr<SwsContext, decltype(&sws_freeContext)> owner(context, &sws_freeContext);
  int matrix;
  switch (source->colorspace) {
    case AVCOL_SPC_BT709: matrix = SWS_CS_ITU709; break;
    case AVCOL_SPC_FCC: matrix = SWS_CS_FCC; break;
    case AVCOL_SPC_SMPTE240M: matrix = SWS_CS_SMPTE240M; break;
    case AVCOL_SPC_BT470BG: case AVCOL_SPC_SMPTE170M: matrix = SWS_CS_ITU601; break;
    default: matrix = source->width >= 1280 || source->height > 576
        ? SWS_CS_ITU709 : SWS_CS_ITU601;
  }
  const bool jpeg = format == AV_PIX_FMT_YUVJ420P || format == AV_PIX_FMT_YUVJ422P
      || format == AV_PIX_FMT_YUVJ444P;
  const int* coefficients = sws_getCoefficients(matrix);
  check(sws_setColorspaceDetails(context, coefficients,
      jpeg || source->color_range == AVCOL_RANGE_JPEG, coefficients, 1,
      0, 1 << 16, 1 << 16) >= 0, "Configure reference SDR matrix and range");
  std::vector<uint8_t> result(static_cast<size_t>(displayWidth) * source->height * 4);
  uint8_t* planes[] = {result.data(), nullptr, nullptr, nullptr};
  const int strides[] = {displayWidth * 4, 0, 0, 0};
  check(sws_scale(context, source->data, source->linesize, 0, source->height, planes,
      strides) == source->height, "Convert reference image");
  return result;
}

// Chroma ramp oracle. Texture coordinates and GL code are deliberately not reused here:
// each luma pixel center is located in coded-pixel units relative to the first chroma sample,
// then bilinearly sampled from the fixture's actual logical rows with edge replication.
std::vector<uint8_t> rampReference(const AVFrame* source) {
  const auto format = static_cast<AVPixelFormat>(source->format);
  const AVPixFmtDescriptor* descriptor = av_pix_fmt_desc_get(format);
  const int horizontal = 1 << descriptor->log2_chroma_w;
  const int vertical = 1 << descriptor->log2_chroma_h;
  const int width = (source->width + horizontal - 1) / horizontal;
  const int height = (source->height + vertical - 1) / vertical;
  const bool interleaved = format == AV_PIX_FMT_NV12 || format == AV_PIX_FMT_NV21;
  const bool swap = format == AV_PIX_FMT_NV21;
  double firstX = horizontal / 2.;
  double firstY = vertical / 2.;
  if (source->chroma_location == AVCHROMA_LOC_LEFT
      || source->chroma_location == AVCHROMA_LOC_TOPLEFT) firstX = .5;
  if (source->chroma_location == AVCHROMA_LOC_TOPLEFT) firstY = .5;
  if (source->chroma_location == AVCHROMA_LOC_BOTTOM) firstY = vertical - .5;
  auto sample = [&](bool v, int x, int y) -> double {
    x = std::max(0, std::min(width - 1, x));
    y = std::max(0, std::min(height - 1, y));
    const int plane = interleaved ? 1 : v ? 2 : 1;
    const int offset = interleaved ? 2 * x + (v != swap ? 1 : 0) : x;
    return source->data[plane][static_cast<ptrdiff_t>(y) * source->linesize[plane] + offset];
  };
  auto interpolate = [&](bool v, double x, double y) {
    const int left = static_cast<int>(std::floor(x));
    const int top = static_cast<int>(std::floor(y));
    const double dx = x - left, dy = y - top;
    return (sample(v, left, top) * (1. - dx) + sample(v, left + 1, top) * dx) * (1. - dy)
        + (sample(v, left, top + 1) * (1. - dx) + sample(v, left + 1, top + 1) * dx) * dy;
  };
  const int* coefficients = sws_getCoefficients(SWS_CS_ITU709);
  const double multiplier = (224. / 255.) / 65536.;
  std::vector<uint8_t> result(static_cast<size_t>(source->width) * source->height * 4);
  for (int y = 0; y < source->height; y++) {
    for (int x = 0; x < source->width; x++) {
      const double chromaX = (x + .5 - firstX) / horizontal;
      const double chromaY = (y + .5 - firstY) / vertical;
      const double u = interpolate(false, chromaX, chromaY) - 128.;
      const double v = interpolate(true, chromaX, chromaY) - 128.;
      const double luma = source->data[0][static_cast<ptrdiff_t>(y) * source->linesize[0] + x];
      const double rgba[] = {luma + coefficients[0] * multiplier * v,
          luma - coefficients[2] * multiplier * u - coefficients[3] * multiplier * v,
          luma + coefficients[1] * multiplier * u, 255.};
      for (int channel = 0; channel < 4; channel++) {
        result[4 * (y * source->width + x) + channel] = static_cast<uint8_t>(
            std::max(0., std::min(255., std::round(rgba[channel]))));
      }
    }
  }
  return result;
}

Session* session(jlong value) { check(value != 0, "Live test session required"); return reinterpret_cast<Session*>(value); }
}  // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_androidx_media3_decoder_ffmpeg_FfmpegVideoSurfaceRendererTest_nativeCreate(JNIEnv* env, jclass) {
  try { return reinterpret_cast<jlong>(new Session); }
  catch (const std::exception& error) { failure(env, error.what()); return 0; }
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_androidx_media3_decoder_ffmpeg_FfmpegVideoSurfaceRendererTest_nativeRender(
    JNIEnv* env, jclass, jlong handle, jobject surface, jint format, jint width, jint height,
    jint displayWidth, jint matrix, jint range, jboolean negativeStride, jint chromaLocation) {
  try {
    auto* state = session(handle);
    Frame frame(formatFor(format & 15), width, height);
    frame.value->colorspace = matrixFor(matrix);
    frame.value->color_range = range == 0 ? AVCOL_RANGE_MPEG
        : range == 1 ? AVCOL_RANGE_JPEG : AVCOL_RANGE_UNSPECIFIED;
    const bool ramp = (chromaLocation & 16) != 0;
    frame.value->chroma_location = chromaFor(chromaLocation & 15);
    frame.value->sample_aspect_ratio = {displayWidth, width};
    frame.fill(negativeStride, ramp);
    auto expected = ramp ? rampReference(frame.value) : reference(frame.value, displayWidth);
    Window window(env, surface);
    auto& renderer = (format & 32) != 0 ? state->secondary : state->renderer;
    check(renderer.render(window.value, frame.value, displayWidth, height),
        "Production EGL/YUV path must successfully draw and swap; no CPU fallback is used here");
    state->verify();
    jbyteArray result = env->NewByteArray(expected.size());
    if (result) env->SetByteArrayRegion(result, 0, expected.size(), reinterpret_cast<const jbyte*>(expected.data()));
    return result;
  } catch (const std::exception& error) { failure(env, error.what()); return nullptr; }
}

extern "C" JNIEXPORT void JNICALL
Java_androidx_media3_decoder_ffmpeg_FfmpegVideoSurfaceRendererTest_nativeReject(
    JNIEnv* env, jclass, jlong handle, jobject surface, jint invalid) {
  try {
    auto* state = session(handle);
    const AVPixelFormat format = invalid == 0 ? AV_PIX_FMT_RGB24
        : invalid == 1 ? AV_PIX_FMT_YUV420P10LE : AV_PIX_FMT_YUV420P;
    Frame frame(format, 64, 48);
    if (format == AV_PIX_FMT_YUV420P) frame.fill(false);
    int displayWidth = 64;
    switch (invalid) {
      case 0: case 1: break;
      case 2: displayWidth = 0; break;
      case 3: frame.value->color_trc = AVCOL_TRC_SMPTE2084; break;
      case 4: frame.value->color_trc = AVCOL_TRC_ARIB_STD_B67; break;
      case 5: frame.value->color_primaries = AVCOL_PRI_BT2020; break;
      case 6: frame.value->colorspace = AVCOL_SPC_BT2020_NCL; break;
      case 7: frame.value->colorspace = AVCOL_SPC_BT2020_CL; break;
      case 8: frame.value->linesize[0] = 1; break;
      case 9: break; // Missing output exercises validation before touching EGL.
      case 10: frame.value->colorspace = AVCOL_SPC_YCGCO; break;
      case 11: frame.value->colorspace = AVCOL_SPC_RGB; break; // Inconsistent with YUV pixels.
      case 12: frame.value->colorspace = AVCOL_SPC_RESERVED; break;
      case 13: frame.value->colorspace = static_cast<AVColorSpace>(255); break;
      case 14: frame.value->colorspace = AVCOL_SPC_CHROMA_DERIVED_NCL; break;
      default: throw std::runtime_error("Unknown rejection fixture");
    }
    Window window(env, surface);
    check(!state->renderer.render(invalid == 9 ? nullptr : window.value, frame.value, displayWidth, 48),
        "Unsupported output/frame must not be accepted by the GPU path");
    state->verify();
  } catch (const std::exception& error) { failure(env, error.what()); }
}

extern "C" JNIEXPORT void JNICALL
Java_androidx_media3_decoder_ffmpeg_FfmpegVideoSurfaceRendererTest_nativeReset(
    JNIEnv* env, jclass, jlong handle) {
  try { auto* state = session(handle); state->renderer.reset(); state->verify(); }
  catch (const std::exception& error) { failure(env, error.what()); }
}

extern "C" JNIEXPORT void JNICALL
Java_androidx_media3_decoder_ffmpeg_FfmpegVideoSurfaceRendererTest_nativeResetSecondary(
    JNIEnv* env, jclass, jlong handle) {
  try { auto* state = session(handle); state->secondary.reset(); state->verify(); }
  catch (const std::exception& error) { failure(env, error.what()); }
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_androidx_media3_decoder_ffmpeg_FfmpegVideoSurfaceRendererTest_nativeRenderCpuAfterReset(
    JNIEnv* env, jclass, jlong handle, jobject surface, jboolean negativeStride) {
  try {
    auto* state = session(handle);
    state->renderer.reset();
    state->verify();
    Frame frame(AV_PIX_FMT_YUV420P, 64, 48);
    frame.fill(negativeStride);
    const auto expected = reference(frame.value, 64);
    Window window(env, surface);
    check(ANativeWindow_setBuffersGeometry(window.value, 64, 48, WINDOW_FORMAT_RGBA_8888) == 0,
        "Set geometry for CPU producer after EGL disconnect");
    ANativeWindow_Buffer buffer{};
    check(ANativeWindow_lock(window.value, &buffer, nullptr) == 0,
        "CPU producer must lock the same native window after EGL reset");
    // Always unlock the acquired buffer even if a native assertion fails below.
    struct LockOwner {
      ANativeWindow* window;
      bool locked = true;
      explicit LockOwner(ANativeWindow* acquired) : window(acquired) {}
      ~LockOwner() { if (locked) ANativeWindow_unlockAndPost(window); }
    } lock(window.value);
    check(buffer.bits && buffer.width >= 64 && buffer.height >= 48
        && buffer.stride >= 64 && buffer.format == WINDOW_FORMAT_RGBA_8888,
        "CPU fallback window must provide valid RGBA rows");
    SwsContext* context = sws_getContext(64, 48, AV_PIX_FMT_YUV420P, 64, 48,
        AV_PIX_FMT_RGBA, SWS_BILINEAR | SWS_ACCURATE_RND, nullptr, nullptr, nullptr);
    check(context, "Create real CPU fallback scaler");
    const std::unique_ptr<SwsContext, decltype(&sws_freeContext)> owner(context, &sws_freeContext);
    const int* coefficients = sws_getCoefficients(SWS_CS_ITU601);
    check(sws_setColorspaceDetails(context, coefficients, 0, coefficients, 1,
        0, 1 << 16, 1 << 16) >= 0, "Configure CPU fallback scaler");
    uint8_t* planes[] = {static_cast<uint8_t*>(buffer.bits), nullptr, nullptr, nullptr};
    const int strides[] = {buffer.stride * 4, 0, 0, 0};
    check(sws_scale(context, frame.value->data, frame.value->linesize, 0, 48,
        planes, strides) == 48, "Convert into real CPU fallback buffer stride");
    const int posted = ANativeWindow_unlockAndPost(window.value);
    lock.locked = false;
    check(posted == 0, "Post real CPU fallback image after EGL disconnect");
    state->verify();
    jbyteArray result = env->NewByteArray(expected.size());
    if (result) env->SetByteArrayRegion(result, 0, expected.size(),
        reinterpret_cast<const jbyte*>(expected.data()));
    return result;
  } catch (const std::exception& error) { failure(env, error.what()); return nullptr; }
}

extern "C" JNIEXPORT void JNICALL
Java_androidx_media3_decoder_ffmpeg_FfmpegVideoSurfaceRendererTest_nativeClose(
    JNIEnv* env, jclass, jlong handle) {
  try {
    std::unique_ptr<Session> owner(session(handle));
    owner->renderer.reset(); owner->secondary.reset(); owner->verify();
  } catch (const std::exception& error) { failure(env, error.what()); }
}
