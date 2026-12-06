// Copyright 2026 Novum contributors. Licensed under the Apache License, Version 2.0.
#include "video_surface_renderer.h"

#include <algorithm>
#include <cstdlib>
#include <cstring>
#include <limits>
#include <new>
#include "video_conversion_cache.h"
extern "C" {
#include <libavutil/pixdesc.h>
}

namespace novum {
namespace {
constexpr int64_t kMaxPixels = 4096LL * 2304;

struct EglBinding {
  EGLDisplay display = eglGetCurrentDisplay();
  EGLContext context = eglGetCurrentContext();
  EGLSurface draw = eglGetCurrentSurface(EGL_DRAW);
  EGLSurface read = eglGetCurrentSurface(EGL_READ);
  EGLenum api = eglQueryAPI();
  bool restore(EGLDisplay usedDisplay) const {
    bool ok = true;
    if (usedDisplay != EGL_NO_DISPLAY) {
      ok = eglMakeCurrent(usedDisplay, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT) == EGL_TRUE;
    }
    if (eglBindAPI(api) != EGL_TRUE) ok = false;
    if (display != EGL_NO_DISPLAY && !eglMakeCurrent(display, draw, read, context)) ok = false;
    return ok;
  }
};

struct Layout {
  int horizontal;
  int vertical;
  bool interleaved;
  bool swapUv;
  bool fullRange;
};

bool layoutFor(const AVFrame* frame, Layout* layout) {
  // A second boundary here protects direct native callers as well as decoder-received frames.
  if (!frame || frame->width < 1 || frame->height < 1 || frame->width > 4096
      || frame->height > 4096 || int64_t{frame->width} * frame->height > kMaxPixels
      || frame->color_trc == AVCOL_TRC_SMPTE2084 || frame->color_trc == AVCOL_TRC_ARIB_STD_B67
      || frame->color_primaries == AVCOL_PRI_BT2020 || frame->colorspace == AVCOL_SPC_BT2020_CL
      || frame->colorspace == AVCOL_SPC_BT2020_NCL
      || av_frame_get_side_data(frame, AV_FRAME_DATA_DOVI_METADATA)
      || VideoConversionCache::matrixFor(frame) < 0) return false;
  const auto format = static_cast<AVPixelFormat>(frame->format);
  const bool jpeg = format == AV_PIX_FMT_YUVJ420P || format == AV_PIX_FMT_YUVJ422P
      || format == AV_PIX_FMT_YUVJ444P;
  switch (format) {
    case AV_PIX_FMT_YUV420P: case AV_PIX_FMT_YUVJ420P:
      *layout = {2, 2, false, false, jpeg}; break;
    case AV_PIX_FMT_YUV422P: case AV_PIX_FMT_YUVJ422P:
      *layout = {2, 1, false, false, jpeg}; break;
    case AV_PIX_FMT_YUV444P: case AV_PIX_FMT_YUVJ444P:
      *layout = {1, 1, false, false, jpeg}; break;
    case AV_PIX_FMT_NV12: *layout = {2, 2, true, false, false}; break;
    case AV_PIX_FMT_NV21: *layout = {2, 2, true, true, false}; break;
    default: return false;  // High bit depth/RGB retain the existing swscale RGBA path.
  }
  layout->fullRange |= frame->color_range == AVCOL_RANGE_JPEG;
  return true;
}

GLuint compile(GLenum type, const char* source) {
  GLuint shader = glCreateShader(type);
  if (!shader) return 0;
  glShaderSource(shader, 1, &source, nullptr);
  glCompileShader(shader);
  GLint compiled = GL_FALSE;
  glGetShaderiv(shader, GL_COMPILE_STATUS, &compiled);
  if (compiled != GL_TRUE) { glDeleteShader(shader); return 0; }
  return shader;
}
}  // namespace

bool VideoSurfaceRenderer::render(ANativeWindow* window, const AVFrame* frame,
                                  int displayWidth, int displayHeight) {
  Layout layout{};
  if (!window || !layoutFor(frame, &layout) || displayWidth < 1 || displayWidth > 4096
      || displayHeight != frame->height || int64_t{displayWidth} * displayHeight > kMaxPixels) return false;
  const EglBinding previous;
  const bool drawn = draw(window, frame, displayWidth, displayHeight);
  const bool restored = previous.restore(display_);
  if (!drawn || !restored) { reset(); return false; }
  return true;
}

bool VideoSurfaceRenderer::initialize() {
  if (display_ != EGL_NO_DISPLAY) return true;
  display_ = eglGetDisplay(EGL_DEFAULT_DISPLAY);
  if (display_ == EGL_NO_DISPLAY || !eglInitialize(display_, nullptr, nullptr)) {
    display_ = EGL_NO_DISPLAY; return false;
  }
  const EGLint configAttributes[] = {
    EGL_SURFACE_TYPE, EGL_WINDOW_BIT, EGL_RENDERABLE_TYPE, EGL_OPENGL_ES2_BIT,
    EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8, EGL_ALPHA_SIZE, 8, EGL_NONE
  };
  EGLint count = 0;
  if (!eglChooseConfig(display_, configAttributes, &config_, 1, &count) || count < 1
      || !eglBindAPI(EGL_OPENGL_ES_API)) return false;
  const EGLint contextAttributes[] = {EGL_CONTEXT_CLIENT_VERSION, 2, EGL_NONE};
  context_ = eglCreateContext(display_, config_, EGL_NO_CONTEXT, contextAttributes);
  return context_ != EGL_NO_CONTEXT;
}

bool VideoSurfaceRenderer::createProgram() {
  GLint range[2]{}, precision = 0;
  glGetShaderPrecisionFormat(GL_FRAGMENT_SHADER, GL_HIGH_FLOAT, range, &precision);
  // Explicitly match varying precision on ES2 devices without fragment highp support.
  const char* vertexHigh =
      "attribute vec2 position; attribute vec2 texCoord; varying highp vec2 uv;"
      "void main(){gl_Position=vec4(position,0.,1.);uv=texCoord;}";
  const char* vertexSource =
      "attribute vec2 position; attribute vec2 texCoord; varying mediump vec2 uv;"
      "void main(){gl_Position=vec4(position,0.,1.);uv=texCoord;}";
  const char* fragmentSource =
      "#ifdef GL_FRAGMENT_PRECISION_HIGH\nprecision highp float;\n#else\nprecision mediump float;\n#endif\n"
      "#ifdef GL_FRAGMENT_PRECISION_HIGH\nvarying highp vec2 uv;\n#else\nvarying mediump vec2 uv;\n#endif\n"
      "uniform sampler2D planeY; uniform sampler2D planeU; uniform sampler2D planeV;"
      "uniform mat3 colorMatrix; uniform vec3 colorOffset;"
      "uniform vec2 chromaScale; uniform vec2 chromaOffset; uniform int interleaved;"
      "void main(){vec2 c=uv*chromaScale+chromaOffset;"
      "float y=texture2D(planeY,uv).r;vec4 p=texture2D(planeU,c);"
      "float u=p.r;float v=texture2D(planeV,c).r;"
      "if(interleaved==1){v=p.a;}else if(interleaved==2){u=p.a;v=p.r;}"
      "gl_FragColor=vec4(clamp(colorMatrix*(vec3(y,u,v)-colorOffset),0.,1.),1.);}";
  GLuint vertex = compile(GL_VERTEX_SHADER, precision > 0 ? vertexHigh : vertexSource);
  GLuint fragment = compile(GL_FRAGMENT_SHADER, fragmentSource);
  if (!vertex || !fragment) {
    if (vertex) glDeleteShader(vertex);
    if (fragment) glDeleteShader(fragment);
    return false;
  }
  program_ = glCreateProgram();
  glAttachShader(program_, vertex); glAttachShader(program_, fragment);
  glBindAttribLocation(program_, 0, "position");
  glBindAttribLocation(program_, 1, "texCoord");
  glLinkProgram(program_);
  glDeleteShader(vertex); glDeleteShader(fragment);
  GLint linked = GL_FALSE;
  glGetProgramiv(program_, GL_LINK_STATUS, &linked);
  if (linked != GL_TRUE) return false;
  glUseProgram(program_);
  glUniform1i(glGetUniformLocation(program_, "planeY"), 0);
  glUniform1i(glGetUniformLocation(program_, "planeU"), 1);
  glUniform1i(glGetUniformLocation(program_, "planeV"), 2);
  matrix_ = glGetUniformLocation(program_, "colorMatrix");
  offset_ = glGetUniformLocation(program_, "colorOffset");
  chromaScale_ = glGetUniformLocation(program_, "chromaScale");
  chromaOffset_ = glGetUniformLocation(program_, "chromaOffset");
  interleaved_ = glGetUniformLocation(program_, "interleaved");
  planeV_ = glGetUniformLocation(program_, "planeV");
  glGenTextures(3, textures_);
  for (int plane = 0; plane < 3; ++plane) {
    glActiveTexture(GL_TEXTURE0 + plane);
    glBindTexture(GL_TEXTURE_2D, textures_[plane]);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
  }
  return glGetError() == GL_NO_ERROR;
}

bool VideoSurfaceRenderer::upload(int plane, const uint8_t* data, int stride,
                                  int width, int height, bool interleaved) {
  const int bytes = width * (interleaved ? 2 : 1);
  if (!data || stride == std::numeric_limits<int>::min() || std::abs(stride) < bytes) return false;
  // GLES2 is intentional for old TV GPUs. Never read padded bytes beyond a cropped last row.
  // Pack only when needed, reusing one bounded scratch allocation for all three planes.
  if (stride != bytes) {
    const size_t size = static_cast<size_t>(bytes) * height;
    if (size > packedCapacity_) {
      std::unique_ptr<uint8_t[]> replacement(new(std::nothrow) uint8_t[size]);
      if (!replacement) return false;
      packed_ = std::move(replacement); packedCapacity_ = size;
    }
    for (int row = 0; row < height; ++row) {
      memcpy(packed_.get() + static_cast<size_t>(row) * bytes,
          data + static_cast<ptrdiff_t>(row) * stride, bytes);
    }
    data = packed_.get();
  }
  const GLenum format = interleaved ? GL_LUMINANCE_ALPHA : GL_LUMINANCE;
  glActiveTexture(GL_TEXTURE0 + plane);
  glBindTexture(GL_TEXTURE_2D, textures_[plane]);
  if (textureWidth_[plane] != width || textureHeight_[plane] != height
      || textureFormat_[plane] != format) {
    glTexImage2D(GL_TEXTURE_2D, 0, format, width, height, 0, format, GL_UNSIGNED_BYTE, nullptr);
    textureWidth_[plane] = width; textureHeight_[plane] = height; textureFormat_[plane] = format;
  }
  glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, width, height, format, GL_UNSIGNED_BYTE, data);
  return glGetError() == GL_NO_ERROR;
}

bool VideoSurfaceRenderer::draw(ANativeWindow* window, const AVFrame* frame,
                                int displayWidth, int displayHeight) {
  Layout layout{};
  if (!layoutFor(frame, &layout) || !initialize()) return false;
  if (window_ != window || displayWidth_ != displayWidth || displayHeight_ != displayHeight) {
    if (surface_ != EGL_NO_SURFACE) {
      eglDestroySurface(display_, surface_); surface_ = EGL_NO_SURFACE;
    }
    if (window_) { ANativeWindow_release(window_); window_ = nullptr; }
    if (ANativeWindow_setBuffersGeometry(window, displayWidth, displayHeight,
        WINDOW_FORMAT_RGBA_8888) != 0) return false;
    surface_ = eglCreateWindowSurface(display_, config_, window, nullptr);
    if (surface_ == EGL_NO_SURFACE) return false;
    ANativeWindow_acquire(window); window_ = window;
    displayWidth_ = displayWidth; displayHeight_ = displayHeight;
  }
  if (!eglMakeCurrent(display_, surface_, surface_, context_)) return false;
  if (!program_ && !createProgram()) return false;
  glUseProgram(program_);
  glPixelStorei(GL_UNPACK_ALIGNMENT, 1);
  const int chromaWidth = (frame->width + layout.horizontal - 1) / layout.horizontal;
  const int chromaHeight = (frame->height + layout.vertical - 1) / layout.vertical;
  if (!upload(0, frame->data[0], frame->linesize[0], frame->width, frame->height, false)
      || !upload(1, frame->data[1], frame->linesize[1], chromaWidth, chromaHeight, layout.interleaved)
      || (!layout.interleaved && !upload(2, frame->data[2], frame->linesize[2], chromaWidth, chromaHeight, false))) return false;
  // The swscale coefficient table keeps the GPU and retained CPU path on the same SDR matrix.
  const int* coefficients = sws_getCoefficients(VideoConversionCache::matrixFor(frame));
  const float chroma = (layout.fullRange ? 224.f / 255.f : 1.f) / 65536.f;
  const float y = layout.fullRange ? 1.f : 255.f / 219.f;
  const GLfloat matrix[] = {
    y, y, y, 0.f, -coefficients[2] * chroma, coefficients[1] * chroma,
    coefficients[0] * chroma, -coefficients[3] * chroma, 0.f
  };
  glUniformMatrix3fv(matrix_, 1, GL_FALSE, matrix);
  glUniform3f(offset_, layout.fullRange ? 0.f : 16.f / 255.f, 128.f / 255.f, 128.f / 255.f);
  glUniform1i(interleaved_, layout.interleaved ? (layout.swapUv ? 2 : 1) : 0);
  glUniform1i(planeV_, layout.interleaved ? 1 : 2);
  // Chroma sample positions are expressed in luma pixel coordinates. Account for odd sizes,
  // and for left/top/bottom siting rather than stretching the final half chroma sample.
  float firstX = layout.horizontal * .5f;
  float firstY = layout.vertical * .5f;
  switch (frame->chroma_location) {
    case AVCHROMA_LOC_LEFT: firstX = .5f; break;
    case AVCHROMA_LOC_TOPLEFT: firstX = .5f; firstY = .5f; break;
    case AVCHROMA_LOC_TOP: firstY = .5f; break;
    case AVCHROMA_LOC_BOTTOMLEFT: firstX = .5f; firstY = layout.vertical - .5f; break;
    case AVCHROMA_LOC_BOTTOM: firstY = layout.vertical - .5f; break;
    default: break;
  }
  glUniform2f(chromaScale_, static_cast<float>(frame->width) / (chromaWidth * layout.horizontal),
      static_cast<float>(frame->height) / (chromaHeight * layout.vertical));
  glUniform2f(chromaOffset_, (.5f - firstX / layout.horizontal) / chromaWidth,
      (.5f - firstY / layout.vertical) / chromaHeight);
  EGLint viewportWidth = 0, viewportHeight = 0;
  if (!eglQuerySurface(display_, surface_, EGL_WIDTH, &viewportWidth)
      || !eglQuerySurface(display_, surface_, EGL_HEIGHT, &viewportHeight)
      || viewportWidth < 1 || viewportHeight < 1) return false;
  glViewport(0, 0, viewportWidth, viewportHeight);
  const GLfloat vertices[] = {-1.f, -1.f, 0.f, 1.f, 1.f, -1.f, 1.f, 1.f,
                              -1.f, 1.f, 0.f, 0.f, 1.f, 1.f, 1.f, 0.f};
  glBindBuffer(GL_ARRAY_BUFFER, 0);
  glVertexAttribPointer(0, 2, GL_FLOAT, GL_FALSE, 4 * sizeof(GLfloat), vertices);
  glVertexAttribPointer(1, 2, GL_FLOAT, GL_FALSE, 4 * sizeof(GLfloat), vertices + 2);
  glEnableVertexAttribArray(0); glEnableVertexAttribArray(1);
  glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
  if (glGetError() != GL_NO_ERROR) return false;
  return eglSwapBuffers(display_, surface_) == EGL_TRUE;
}

void VideoSurfaceRenderer::reset() {
  // render() restores the previous binding before reaching this cleanup. Destroying the private
  // context also deletes its textures/program; no glDelete call can disturb another current context.
  if (display_ != EGL_NO_DISPLAY) {
    if (context_ != EGL_NO_CONTEXT && eglGetCurrentContext() == context_) {
      eglMakeCurrent(display_, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
    }
    if (surface_ != EGL_NO_SURFACE) eglDestroySurface(display_, surface_);
    if (context_ != EGL_NO_CONTEXT) eglDestroyContext(display_, context_);
    eglTerminate(display_);
  }
  if (window_) ANativeWindow_release(window_);
  display_ = EGL_NO_DISPLAY; config_ = nullptr; context_ = EGL_NO_CONTEXT;
  surface_ = EGL_NO_SURFACE; window_ = nullptr;
  displayWidth_ = displayHeight_ = 0; program_ = 0;
  for (int plane = 0; plane < 3; ++plane) {
    textures_[plane] = 0; textureWidth_[plane] = textureHeight_[plane] = 0; textureFormat_[plane] = 0;
  }
  packed_.reset(); packedCapacity_ = 0;
}

}  // namespace novum
