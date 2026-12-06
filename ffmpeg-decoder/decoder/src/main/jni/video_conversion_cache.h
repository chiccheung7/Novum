// Copyright 2026 Novum contributors. Licensed under the Apache License, Version 2.0.
#ifndef NOVUM_VIDEO_CONVERSION_CACHE_H_
#define NOVUM_VIDEO_CONVERSION_CACHE_H_

#include <atomic>
#include <cerrno>
#include <mutex>
#include <new>
extern "C" {
#include <libavutil/error.h>
#include <libavutil/frame.h>
#include <libavutil/opt.h>
#include <libavutil/pixdesc.h>
#include <libswscale/swscale.h>
}

namespace novum {

// One decoder owner plus one owner per outstanding frame. Frames can outlive the codec.
class VideoConversionCache final {
 public:
  static VideoConversionCache* create() { return new(std::nothrow) VideoConversionCache; }
  void retain() { references_.fetch_add(1, std::memory_order_relaxed); }
  void release() {
    if (references_.fetch_sub(1, std::memory_order_acq_rel) == 1) delete this;
  }

  static int matrixFor(const AVFrame* frame) {
    switch (frame->colorspace) {
      case AVCOL_SPC_BT709: return SWS_CS_ITU709;
      case AVCOL_SPC_FCC: return SWS_CS_FCC;
      case AVCOL_SPC_SMPTE240M: return SWS_CS_SMPTE240M;
      case AVCOL_SPC_BT470BG:
      case AVCOL_SPC_SMPTE170M: return SWS_CS_ITU601;
      case AVCOL_SPC_RGB: {
        const auto* pixel = av_pix_fmt_desc_get(static_cast<AVPixelFormat>(frame->format));
        // RGB pixels need no source YUV matrix; this selects the target matrix for RGB->YUV.
        // An RGB matrix attached to YUV pixels is inconsistent, not missing metadata.
        if (!pixel || !(pixel->flags & AV_PIX_FMT_FLAG_RGB)) return AVERROR(ENOSYS);
        break;
      }
      case AVCOL_SPC_UNSPECIFIED: break;
      // sws_getCoefficients silently substitutes its default for unknown values. Only absent
      // metadata may use our size fallback; explicit YCgCo/derived/reserved matrices may not.
      default: return AVERROR(ENOSYS);
    }
    return frame->width >= 1280 || frame->height > 576 ? SWS_CS_ITU709 : SWS_CS_ITU601;
  }

  int scale(const AVFrame* frame, int width, int height, AVPixelFormat targetFormat,
            uint8_t* const target[4], const int strides[4]) {
    const auto format = static_cast<AVPixelFormat>(frame->format);
    const AVPixFmtDescriptor* pixel = av_pix_fmt_desc_get(format);
    if (!pixel || (targetFormat != AV_PIX_FMT_RGBA && targetFormat != AV_PIX_FMT_YUV420P)) {
      return AVERROR(EINVAL);
    }
    const int matrix = matrixFor(frame);
    // Recheck each frame, including same-sized metadata changes and retained older frames.
    // Reject before allocating/reconfiguring a context or modifying caller-owned output.
    if (matrix < 0) return matrix;
    Entry& entry = targetFormat == AV_PIX_FMT_RGBA ? rgba_ : yuv_;
    // Receive/YUV conversion and rendering of older frames run on different threads.
    std::lock_guard<std::mutex> guard(entry.mutex);
    const bool rgb = (pixel->flags & AV_PIX_FMT_FLAG_RGB) != 0;
    // Deprecated YUVJ formats intrinsically mean JPEG/full range, even when frame metadata
    // is absent or contradictory. sws_setColorspaceDetails overrides swscale's YUVJ default.
    const bool jpeg = format == AV_PIX_FMT_YUVJ420P || format == AV_PIX_FMT_YUVJ422P
        || format == AV_PIX_FMT_YUVJ444P;
    const bool fullRange = rgb || jpeg || frame->color_range == AVCOL_RANGE_JPEG;
    if (targetFormat == AV_PIX_FMT_YUV420P) {
      // FFmpeg 6 chooses an unscaled copy converter during initialization. Updating range
      // afterward does not retire that converter, so full->limited YUV would silently copy.
      // Configure both ranges before init and include the source range in the cache key.
      if (!entry.context || entry.sourceWidth != frame->width || entry.sourceHeight != frame->height
          || entry.sourceFormat != format || entry.width != width || entry.height != height
          || entry.fullRange != fullRange) {
        sws_freeContext(entry.context);
        entry.context = nullptr;
        SwsContext* replacement = sws_alloc_context();
        if (!replacement) return AVERROR(ENOMEM);
        const struct Option { const char* name; int64_t value; } options[] = {
          {"srcw", frame->width}, {"srch", frame->height}, {"src_format", format},
          {"dstw", width}, {"dsth", height}, {"dst_format", targetFormat},
          {"sws_flags", SWS_BILINEAR | SWS_ACCURATE_RND},
          {"src_range", fullRange}, {"dst_range", 0}
        };
        for (const auto& option : options) {
          const int result = av_opt_set_int(replacement, option.name, option.value, 0);
          if (result < 0) { sws_freeContext(replacement); return result; }
        }
        const int initialized = sws_init_context(replacement, nullptr, nullptr);
        if (initialized < 0) { sws_freeContext(replacement); return initialized; }
        entry.context = replacement;
        entry.sourceWidth = frame->width; entry.sourceHeight = frame->height;
        entry.sourceFormat = format; entry.width = width; entry.height = height;
        entry.fullRange = fullRange;
      }
    } else {
      // getCachedContext may free the old context on failure. Always store its result.
      entry.context = sws_getCachedContext(entry.context, frame->width, frame->height, format,
          width, height, targetFormat, SWS_BILINEAR | SWS_ACCURATE_RND, nullptr, nullptr, nullptr);
    }
    if (!entry.context) return AVERROR(ENOMEM);
    const int* table = sws_getCoefficients(matrix);
    // Metadata can change without a size/format change. Unchanged details are cheap in FFmpeg.
    const int configured = sws_setColorspaceDetails(entry.context, table,
        fullRange, table, targetFormat == AV_PIX_FMT_RGBA,
        0, 1 << 16, 1 << 16);
    if (configured < 0) return configured;
    return sws_scale(entry.context, frame->data, frame->linesize, 0, frame->height, target, strides);
  }

 private:
  friend struct VideoConversionCacheTestAccess;
  struct Entry {
    std::mutex mutex;
    SwsContext* context = nullptr;
    int sourceWidth = 0, sourceHeight = 0, width = 0, height = 0;
    AVPixelFormat sourceFormat = AV_PIX_FMT_NONE;
    bool fullRange = false;
    ~Entry() { sws_freeContext(context); }
  };
  VideoConversionCache() = default;
  ~VideoConversionCache() = default;
  VideoConversionCache(const VideoConversionCache&) = delete;
  VideoConversionCache& operator=(const VideoConversionCache&) = delete;
  std::atomic<unsigned> references_{1};
  Entry yuv_;
  Entry rgba_;
};

}  // namespace novum
#endif  // NOVUM_VIDEO_CONVERSION_CACHE_H_
