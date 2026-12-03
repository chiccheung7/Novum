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
      default: return frame->width >= 1280 || frame->height > 576 ? SWS_CS_ITU709 : SWS_CS_ITU601;
    }
  }

  int scale(const AVFrame* frame, int width, int height, AVPixelFormat targetFormat,
            uint8_t* const target[4], const int strides[4]) {
    const auto format = static_cast<AVPixelFormat>(frame->format);
    const AVPixFmtDescriptor* pixel = av_pix_fmt_desc_get(format);
    if (!pixel || (targetFormat != AV_PIX_FMT_RGBA && targetFormat != AV_PIX_FMT_YUV420P)) {
      return AVERROR(EINVAL);
    }
    Entry& entry = targetFormat == AV_PIX_FMT_RGBA ? rgba_ : yuv_;
    // Receive/YUV conversion and rendering of older frames run on different threads.
    std::lock_guard<std::mutex> guard(entry.mutex);
    // getCachedContext may free the old context on failure. Always store its result.
    entry.context = sws_getCachedContext(entry.context, frame->width, frame->height, format,
        width, height, targetFormat, SWS_BILINEAR | SWS_ACCURATE_RND, nullptr, nullptr, nullptr);
    if (!entry.context) return AVERROR(ENOMEM);
    const int* table = sws_getCoefficients(matrixFor(frame));
    const bool rgb = (pixel->flags & AV_PIX_FMT_FLAG_RGB) != 0;
    // Metadata can change without a size/format change. Unchanged details are cheap in FFmpeg.
    const int configured = sws_setColorspaceDetails(entry.context, table,
        rgb || frame->color_range == AVCOL_RANGE_JPEG, table, targetFormat == AV_PIX_FMT_RGBA,
        0, 1 << 16, 1 << 16);
    if (configured < 0) return configured;
    return sws_scale(entry.context, frame->data, frame->linesize, 0, frame->height, target, strides);
  }

 private:
  friend struct VideoConversionCacheTestAccess;
  struct Entry {
    std::mutex mutex;
    SwsContext* context = nullptr;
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
