// Copyright 2026 Novum contributors. Licensed under the Apache License, Version 2.0.
#ifndef NOVUM_VIDEO_SURFACE_RENDERER_H_
#define NOVUM_VIDEO_SURFACE_RENDERER_H_

#include <EGL/egl.h>
#include <GLES2/gl2.h>
#include <android/native_window.h>
#include <cstddef>
#include <cstdint>
#include <memory>
extern "C" {
#include <libavutil/frame.h>
}

namespace novum {

// Playback-thread owned. No independent frame clock or decoder/AVFrame ownership.
// Every call restores the calling thread's previous EGL binding (including on failure).
class VideoSurfaceRenderer final {
 public:
  VideoSurfaceRenderer() = default;
  ~VideoSurfaceRenderer() { reset(); }
  bool render(ANativeWindow* window, const AVFrame* frame, int displayWidth, int displayHeight);
  void reset();

 private:
  bool draw(ANativeWindow* window, const AVFrame* frame, int displayWidth, int displayHeight);
  bool initialize();
  bool createProgram();
  bool upload(int plane, const uint8_t* data, int stride, int width, int height, bool interleaved);
  VideoSurfaceRenderer(const VideoSurfaceRenderer&) = delete;
  VideoSurfaceRenderer& operator=(const VideoSurfaceRenderer&) = delete;

  EGLDisplay display_ = EGL_NO_DISPLAY;
  EGLConfig config_ = nullptr;
  EGLContext context_ = EGL_NO_CONTEXT;
  EGLSurface surface_ = EGL_NO_SURFACE;
  ANativeWindow* window_ = nullptr;
  int displayWidth_ = 0;
  int displayHeight_ = 0;
  GLuint program_ = 0;
  GLuint textures_[3]{};
  int textureWidth_[3]{};
  int textureHeight_[3]{};
  GLenum textureFormat_[3]{};
  GLint matrix_ = -1;
  GLint offset_ = -1;
  GLint chromaScale_ = -1;
  GLint chromaOffset_ = -1;
  GLint interleaved_ = -1;
  GLint planeV_ = -1;
  std::unique_ptr<uint8_t[]> packed_;
  size_t packedCapacity_ = 0;
};

}  // namespace novum
#endif  // NOVUM_VIDEO_SURFACE_RENDERER_H_
