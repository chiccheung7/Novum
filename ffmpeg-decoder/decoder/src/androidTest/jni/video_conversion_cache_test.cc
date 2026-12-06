// Copyright 2026 Novum contributors. Licensed under the Apache License, Version 2.0.
#include <jni.h>
#include <algorithm>
#include <atomic>
#include <cstdint>
#include <stdexcept>
#include <string>
#include <thread>
#include <vector>
#include "video_conversion_cache.h"
extern "C" {
#include <libavutil/imgutils.h>
}

namespace novum {
// Observation only; no additional methods or counters in the production cache.
struct VideoConversionCacheTestAccess {
  static SwsContext* rgba(VideoConversionCache* cache) { return cache->rgba_.context; }
  static SwsContext* yuv(VideoConversionCache* cache) { return cache->yuv_.context; }
  static bool yuvFullRange(VideoConversionCache* cache) { return cache->yuv_.fullRange; }
  static unsigned owners(VideoConversionCache* cache) { return cache->references_.load(); }
};
}  // namespace novum

namespace {
using novum::VideoConversionCache;
using Access = novum::VideoConversionCacheTestAccess;
void check(bool valid, const char* message) {
  if (!valid) throw std::runtime_error(message);
}
struct CacheOwner {
  VideoConversionCache* cache;
  CacheOwner() : cache(VideoConversionCache::create()) { check(cache, "Allocate cache"); }
  explicit CacheOwner(VideoConversionCache* adopted) : cache(adopted) {}
  ~CacheOwner() { if (cache) cache->release(); }
  void reset() { cache->release(); cache = nullptr; }
  CacheOwner(const CacheOwner&) = delete;
};
struct Frame {
  AVFrame* frame;
  Frame(AVPixelFormat format, int width, int height) : frame(av_frame_alloc()) {
    check(frame, "Allocate test frame");
    frame->format = format;
    frame->width = width;
    frame->height = height;
    frame->colorspace = AVCOL_SPC_SMPTE170M;
    frame->color_range = AVCOL_RANGE_MPEG;
    if (av_frame_get_buffer(frame, 32) < 0) {
      av_frame_free(&frame);
      throw std::runtime_error("Allocate test pixels");
    }
  }
  ~Frame() { av_frame_free(&frame); }
  Frame(const Frame&) = delete;
  void fill() {
    const auto format = static_cast<AVPixelFormat>(frame->format);
    for (int y = 0; y < frame->height; ++y) {
      for (int x = 0; x < frame->width; ++x) {
        if (format == AV_PIX_FMT_RGB24) {
          uint8_t* p = frame->data[0] + y * frame->linesize[0] + 3 * x;
          p[0] = 30 + x % 100; p[1] = 180 - y % 80; p[2] = 90;
        } else if (format == AV_PIX_FMT_YUV444P10LE) {
          for (int plane = 0; plane < 3; ++plane) {
            auto* row = reinterpret_cast<uint16_t*>(frame->data[plane] + y * frame->linesize[plane]);
            row[x] = plane == 0 ? 128 + (x + y) % 600 : plane == 1 ? 256 : 768;
          }
        } else {
          frame->data[0][y * frame->linesize[0] + x] = 32 + (x + y) % 180;
        }
      }
    }
    if (format == AV_PIX_FMT_YUV420P || format == AV_PIX_FMT_YUV422P
        || format == AV_PIX_FMT_YUV444P || format == AV_PIX_FMT_NV12
        || format == AV_PIX_FMT_YUVJ420P || format == AV_PIX_FMT_YUVJ422P
        || format == AV_PIX_FMT_YUVJ444P) {
      const AVPixFmtDescriptor* descriptor = av_pix_fmt_desc_get(format);
      const int horizontal = 1 << descriptor->log2_chroma_w;
      const int vertical = 1 << descriptor->log2_chroma_h;
      for (int y = 0; y < (frame->height + vertical - 1) / vertical; ++y) {
        for (int x = 0; x < (frame->width + horizontal - 1) / horizontal; ++x) {
          if (format == AV_PIX_FMT_NV12) {
            frame->data[1][y * frame->linesize[1] + 2 * x] = 64;
            frame->data[1][y * frame->linesize[1] + 2 * x + 1] = 192;
          } else {
            frame->data[1][y * frame->linesize[1] + x] = 64;
            frame->data[2][y * frame->linesize[2] + x] = 192;
          }
        }
      }
    }
  }
  std::vector<uint8_t> packed() const {
    const auto format = static_cast<AVPixelFormat>(frame->format);
    const int size = av_image_get_buffer_size(format, frame->width, frame->height, 1);
    check(size > 0, "Packed output size");
    std::vector<uint8_t> pixels(size);
    check(av_image_copy_to_buffer(pixels.data(), size, frame->data, frame->linesize,
        format, frame->width, frame->height, 1) == size, "Pack visible pixels");
    return pixels;
  }
};

// The previous per-frame implementation, independently configured as the pixel oracle.
int referenceMatrix(const AVFrame* frame) {
  switch (frame->colorspace) {
    case AVCOL_SPC_BT709: return SWS_CS_ITU709;
    case AVCOL_SPC_FCC: return SWS_CS_FCC;
    case AVCOL_SPC_SMPTE240M: return SWS_CS_SMPTE240M;
    case AVCOL_SPC_BT470BG:
    case AVCOL_SPC_SMPTE170M: return SWS_CS_ITU601;
    default: return frame->width >= 1280 || frame->height > 576 ? SWS_CS_ITU709 : SWS_CS_ITU601;
  }
}
std::vector<uint8_t> matchesFresh(VideoConversionCache* cache, const AVFrame* source,
                                int width, int height, AVPixelFormat target) {
  Frame actual(target, width, height), expected(target, width, height);
  const int* matrix = sws_getCoefficients(referenceMatrix(source));
  const auto sourceFormat = static_cast<AVPixelFormat>(source->format);
  const AVPixFmtDescriptor* pixel = av_pix_fmt_desc_get(sourceFormat);
  // FFmpeg's pixel-format definition makes YUVJ full scale independently of color_range.
  const bool jpeg = sourceFormat == AV_PIX_FMT_YUVJ420P || sourceFormat == AV_PIX_FMT_YUVJ422P
      || sourceFormat == AV_PIX_FMT_YUVJ444P;
  const bool fullRange = (pixel->flags & AV_PIX_FMT_FLAG_RGB) || jpeg
      || source->color_range == AVCOL_RANGE_JPEG;
  SwsContext* fresh = sws_alloc_context();
  check(fresh, "Allocate fresh reference scaler");
  const struct Option { const char* name; int64_t value; } options[] = {
    {"srcw", source->width}, {"srch", source->height}, {"src_format", sourceFormat},
    {"dstw", width}, {"dsth", height}, {"dst_format", target},
    {"sws_flags", SWS_BILINEAR | SWS_ACCURATE_RND},
    {"src_range", fullRange}, {"dst_range", target == AV_PIX_FMT_RGBA}
  };
  int initialized = 0;
  for (const auto& option : options) {
    initialized = av_opt_set_int(fresh, option.name, option.value, 0);
    if (initialized < 0) break;
  }
  if (initialized >= 0) initialized = sws_init_context(fresh, nullptr, nullptr);
  if (initialized < 0) { sws_freeContext(fresh); throw std::runtime_error("Initialize reference scaler ranges"); }
  const int configured = sws_setColorspaceDetails(fresh, matrix,
      fullRange,
      matrix, target == AV_PIX_FMT_RGBA, 0, 1 << 16, 1 << 16);
  const int rows = configured < 0 ? configured : sws_scale(fresh, source->data, source->linesize,
      0, source->height, expected.frame->data, expected.frame->linesize);
  sws_freeContext(fresh);
  check(rows == height, "Reference conversion failed");
  check(cache->scale(source, width, height, target, actual.frame->data,
      actual.frame->linesize) == height, "Cached conversion failed");
  const auto result = actual.packed();
  check(result == expected.packed(), "Cached pixels differ from a fresh scaler");
  return result;
}
void runChecks(int test) {
  CacheOwner owner;
  auto* cache = owner.cache;
  Frame source(AV_PIX_FMT_YUV420P, 64, 48);
  source.fill();
  switch (test) {
    case 0: {
      matchesFresh(cache, source.frame, 64, 48, AV_PIX_FMT_RGBA);
      SwsContext* rgba = Access::rgba(cache);
      for (int i = 0; i < 20; ++i) {
        matchesFresh(cache, source.frame, 64, 48, AV_PIX_FMT_RGBA);
        check(Access::rgba(cache) == rgba, "Steady frames must retain the RGBA context");
      }
      matchesFresh(cache, source.frame, 64, 48, AV_PIX_FMT_YUV420P);
      check(Access::yuv(cache) && Access::yuv(cache) != rgba, "Targets must have independent contexts");
      check(Access::rgba(cache) == rgba, "YUV must not replace the RGBA context");
      break;
    }
    case 1: {
      const auto limited601 = matchesFresh(cache, source.frame, 64, 48, AV_PIX_FMT_RGBA);
      source.frame->colorspace = AVCOL_SPC_BT709;
      const auto limited709 = matchesFresh(cache, source.frame, 64, 48, AV_PIX_FMT_RGBA);
      check(limited601 != limited709, "Matrix fixture must distinguish BT601 from BT709");
      source.frame->color_range = AVCOL_RANGE_JPEG;
      const auto full709 = matchesFresh(cache, source.frame, 64, 48, AV_PIX_FMT_RGBA);
      check(full709 != limited709, "Range fixture must distinguish full from limited range");
      matchesFresh(cache, source.frame, 64, 48, AV_PIX_FMT_YUV420P);
      source.frame->colorspace = AVCOL_SPC_SMPTE170M;
      source.frame->color_range = AVCOL_RANGE_MPEG;
      check(matchesFresh(cache, source.frame, 64, 48, AV_PIX_FMT_RGBA) == limited601,
          "Changing colors back must not retain stale metadata");
      matchesFresh(cache, source.frame, 64, 48, AV_PIX_FMT_YUV420P);
      for (auto matrix : {AVCOL_SPC_FCC, AVCOL_SPC_SMPTE240M, AVCOL_SPC_BT470BG,
                           AVCOL_SPC_UNSPECIFIED}) {
        source.frame->colorspace = matrix;
        matchesFresh(cache, source.frame, 64, 48, AV_PIX_FMT_RGBA);
      }
      Frame hdFallback(AV_PIX_FMT_YUV420P, 1280, 8);
      hdFallback.fill(); hdFallback.frame->colorspace = AVCOL_SPC_UNSPECIFIED;
      matchesFresh(cache, hdFallback.frame, 1280, 8, AV_PIX_FMT_RGBA);
      break;
    }
    case 2: {
      for (int pass = 0; pass < 3; ++pass) {
        for (auto format : {AV_PIX_FMT_YUV420P, AV_PIX_FMT_NV12, AV_PIX_FMT_RGB24,
                            AV_PIX_FMT_YUV444P10LE}) {
          Frame changing(format, pass == 1 ? 97 : 64, pass == 1 ? 53 : 48);
          changing.fill();
          for (auto target : {AV_PIX_FMT_RGBA, AV_PIX_FMT_YUV420P}) {
            matchesFresh(cache, changing.frame, changing.frame->width, changing.frame->height, target);
            // Display width can change independently after SAR adjustment.
            matchesFresh(cache, changing.frame, 81, changing.frame->height, target);
          }
        }
      }
      break;
    }
    case 3: {
      matchesFresh(cache, source.frame, 64, 48, AV_PIX_FMT_RGBA);
      cache->retain(); CacheOwner firstFrame(cache);
      cache->retain(); CacheOwner secondFrame(cache);
      check(Access::owners(cache) == 3, "Decoder and two frames must share ownership");
      owner.reset();
      matchesFresh(firstFrame.cache, source.frame, 64, 48, AV_PIX_FMT_RGBA);
      firstFrame.reset();
      check(Access::owners(cache) == 1, "Last held frame must retain the cache");
      matchesFresh(secondFrame.cache, source.frame, 81, 48, AV_PIX_FMT_YUV420P);
      break;
    }
    case 4: {
      std::atomic<bool> correct{true};
      std::vector<std::thread> threads;
      for (int index = 0; index < 4; ++index) {
        threads.emplace_back([cache, index, &correct]() {
          try {
            Frame frame(AV_PIX_FMT_YUV420P, 64, 48); frame.fill();
            frame.frame->colorspace = index % 2 ? AVCOL_SPC_BT709 : AVCOL_SPC_SMPTE170M;
            frame.frame->color_range = index % 2 ? AVCOL_RANGE_JPEG : AVCOL_RANGE_MPEG;
            for (int i = 0; i < 40; ++i) {
              cache->retain();
              CacheOwner frameOwner(cache);
              matchesFresh(cache, frame.frame, index % 2 ? 81 : 64, 48,
                  index < 2 ? AV_PIX_FMT_RGBA : AV_PIX_FMT_YUV420P);
            }
          } catch (...) { correct = false; }
        });
      }
      for (auto& thread : threads) thread.join();
      check(correct, "Concurrent conversion/metadata changes must match fresh contexts");
      check(Access::owners(cache) == 1, "Concurrent frame owners must all release");
      break;
    }
    case 5: {
      Frame output(AV_PIX_FMT_RGBA, 64, 48);
      matchesFresh(cache, source.frame, 64, 48, AV_PIX_FMT_RGBA);
      check(cache->scale(source.frame, 0, 48, AV_PIX_FMT_RGBA, output.frame->data,
          output.frame->linesize) < 0, "A scaler reconfiguration failure must propagate");
      check(!Access::rgba(cache), "Failed reconfiguration must clear the freed context pointer");
      matchesFresh(cache, source.frame, 64, 48, AV_PIX_FMT_RGBA);
      check(cache->scale(source.frame, 64, 48, AV_PIX_FMT_RGB24, output.frame->data,
          output.frame->linesize) < 0, "Reject an unsupported destination format");
      source.frame->format = AV_PIX_FMT_NONE;
      check(cache->scale(source.frame, 64, 48, AV_PIX_FMT_RGBA, output.frame->data,
          output.frame->linesize) < 0, "Reject an invalid source descriptor");
      source.frame->format = AV_PIX_FMT_YUV420P;
      matchesFresh(cache, source.frame, 64, 48, AV_PIX_FMT_RGBA);
      break;
    }
    case 6: {
      const AVPixelFormat jpegFormats[] = {
          AV_PIX_FMT_YUVJ420P, AV_PIX_FMT_YUVJ422P, AV_PIX_FMT_YUVJ444P};
      const AVPixelFormat ordinaryFormats[] = {
          AV_PIX_FMT_YUV420P, AV_PIX_FMT_YUV422P, AV_PIX_FMT_YUV444P};
      for (int index = 0; index < 3; ++index) {
        Frame jpeg(jpegFormats[index], 65, 49);
        Frame ordinary(ordinaryFormats[index], 65, 49);
        jpeg.fill(); ordinary.fill();
        for (auto target : {AV_PIX_FMT_RGBA, AV_PIX_FMT_YUV420P}) {
          const std::string label = std::string(" format=") + av_get_pix_fmt_name(jpegFormats[index])
              + " target=" + av_get_pix_fmt_name(target);
          // A non-YUVJ frame explicitly tagged full range provides an independent semantic
          // baseline, so copying the same YUVJ condition into both scalers cannot mask the bug.
          ordinary.frame->color_range = AVCOL_RANGE_JPEG;
          const auto full = matchesFresh(cache, ordinary.frame, 65, 49, target);
          if (target == AV_PIX_FMT_YUV420P) {
            // The first input Y is 32. Full->limited must map it to about 16+32*219/255,
            // not leave 32 unchanged through FFmpeg's unscaled planar-copy fast path.
            check(full[0] >= 42 && full[0] <= 45,
                ("Full-range YUV luma must be converted into limited output" + label).c_str());
            check(Access::yuvFullRange(cache), "Full-range YUV cache key must record its initialized range");
          }
          ordinary.frame->color_range = AVCOL_RANGE_MPEG;
          check(matchesFresh(cache, ordinary.frame, 65, 49, target) != full,
              ("YUVJ fixture must distinguish full-range from limited-range conversion" + label).c_str());
          if (target == AV_PIX_FMT_YUV420P) {
            check(!Access::yuvFullRange(cache), "Limited-range input must replace the YUV cache range key");
          }
          for (auto range : {AVCOL_RANGE_UNSPECIFIED, AVCOL_RANGE_MPEG, AVCOL_RANGE_JPEG,
                             AVCOL_RANGE_UNSPECIFIED}) {
            jpeg.frame->color_range = range;
            check(matchesFresh(cache, jpeg.frame, 65, 49, target) == full,
                ("YUVJ must remain full range for absent, limited, and full metadata" + label).c_str());
            if (target == AV_PIX_FMT_YUV420P) {
              check(Access::yuvFullRange(cache), "All YUVJ metadata variants must initialize full-range YUV");
            }
          }
        }
      }
      break;
    }
    case 7: {
      for (auto target : {AV_PIX_FMT_RGBA, AV_PIX_FMT_YUV420P}) {
        const auto original = matchesFresh(cache, source.frame, 64, 48, target);
        SwsContext* context = target == AV_PIX_FMT_RGBA ? Access::rgba(cache) : Access::yuv(cache);
        Frame output(target, 64, 48);
        for (auto matrix : {AVCOL_SPC_YCGCO, AVCOL_SPC_RESERVED, AVCOL_SPC_RGB,
                             AVCOL_SPC_BT2020_NCL, AVCOL_SPC_BT2020_CL,
                             AVCOL_SPC_SMPTE2085, AVCOL_SPC_CHROMA_DERIVED_NCL,
                             AVCOL_SPC_CHROMA_DERIVED_CL, AVCOL_SPC_ICTCP,
                             static_cast<AVColorSpace>(255)}) {
          // Same pixels, size and cached converter: only metadata becomes unsupported.
          source.frame->colorspace = matrix;
          // Use visible pixels as the oracle, rather than inspecting a duplicated whitelist.
          for (int plane = 0; plane < 4 && output.frame->data[plane]; ++plane) {
            const int height = plane && target == AV_PIX_FMT_YUV420P ? 24 : 48;
            std::fill(output.frame->data[plane], output.frame->data[plane]
                + output.frame->linesize[plane] * height, uint8_t{0xa5});
          }
          const auto untouched = output.packed();
          check(cache->scale(source.frame, 64, 48, target, output.frame->data,
              output.frame->linesize) == AVERROR(ENOSYS),
              "Explicit unsupported matrices must report unsupported, not infer from size");
          check(output.packed() == untouched, "Rejected matrix must not modify output pixels");
          check((target == AV_PIX_FMT_RGBA ? Access::rgba(cache) : Access::yuv(cache)) == context,
              "Rejected metadata must not discard a usable cached converter");
        }
        source.frame->colorspace = AVCOL_SPC_SMPTE170M;
        check(matchesFresh(cache, source.frame, 64, 48, target) == original,
            "A valid frame must still convert after rejected metadata");
        source.frame->colorspace = AVCOL_SPC_UNSPECIFIED;
        check(matchesFresh(cache, source.frame, 64, 48, target) == original,
            "Absent SD metadata must preserve the BT601 fallback");
        source.frame->colorspace = AVCOL_SPC_SMPTE170M;
      }
      break;
    }
    case 8: {
      Frame rgb(AV_PIX_FMT_RGB24, 64, 48);
      rgb.fill();
      rgb.frame->colorspace = AVCOL_SPC_RGB;
      Frame output(AV_PIX_FMT_RGBA, 64, 48);
      check(cache->scale(rgb.frame, 64, 48, AV_PIX_FMT_RGBA, output.frame->data,
          output.frame->linesize) == 48, "Real RGB pixels must retain the CPU RGBA path");
      for (int y = 0; y < 48; ++y) for (int x = 0; x < 64; ++x) {
        const uint8_t* input = rgb.frame->data[0] + y * rgb.frame->linesize[0] + 3 * x;
        const uint8_t* actual = output.frame->data[0] + y * output.frame->linesize[0] + 4 * x;
        check(input[0] == actual[0] && input[1] == actual[1] && input[2] == actual[2]
            && actual[3] == 255, "RGB matrix metadata must not reinterpret RGB as YUV");
      }
      // RGB->YUV uses the size-selected output matrix; metadata absence must agree.
      const auto rgbYuv = matchesFresh(cache, rgb.frame, 64, 48, AV_PIX_FMT_YUV420P);
      rgb.frame->colorspace = AVCOL_SPC_UNSPECIFIED;
      check(matchesFresh(cache, rgb.frame, 64, 48, AV_PIX_FMT_YUV420P) == rgbYuv,
          "RGB target YUV matrix must remain stable for explicit RGB and absent metadata");
      break;
    }
    default: throw std::runtime_error("Unknown native test");
  }
}
}  // namespace

extern "C" JNIEXPORT jstring JNICALL
Java_androidx_media3_decoder_ffmpeg_FfmpegVideoConversionCacheTest_nativeRunChecks(
    JNIEnv* env, jclass, jint test) {
  try { runChecks(test); return nullptr; }
  catch (const std::exception& error) { return env->NewStringUTF(error.what()); }
  catch (...) { return env->NewStringUTF("Unexpected native test failure"); }
}
