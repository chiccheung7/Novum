/* Copyright 2026 Novum contributors. Licensed under the Apache License, Version 2.0. */
package androidx.media3.decoder.ffmpeg;

import android.view.Surface;
import androidx.annotation.Nullable;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.decoder.VideoDecoderOutputBuffer;

/**
 * Playback-thread owner of a Surface producer, independent of the decoder and its AVFrame owners.
 * The native producer keeps EGL resources across frames and latches CPU fallback for that Surface.
 */
@UnstableApi
final class FfmpegVideoSurface {
  static final int OUTPUT_NONE = -1;
  static final int OUTPUT_RGBA = 0;
  static final int OUTPUT_EGL_YUV = 1;

  interface NativeOutput {
    long create();
    int render(long handle, long frame, Surface surface) throws FfmpegDecoderException;
    void release(long handle);
    void renderCpu(VideoDecoderOutputBuffer frame, Surface surface) throws FfmpegDecoderException;
  }

  private final NativeOutput nativeOutput;
  @Nullable private Surface surface;
  private long handle;
  private boolean attemptedCreation;

  FfmpegVideoSurface() {
    this(new NativeOutput() {
      @Override public long create() { return nativeCreate(); }
      @Override public int render(long output, long frame, Surface surface)
          throws FfmpegDecoderException {
        return nativeRender(output, frame, surface);
      }
      @Override public void release(long output) { nativeRelease(output); }
      @Override public void renderCpu(VideoDecoderOutputBuffer frame, Surface surface)
          throws FfmpegDecoderException {
        FfmpegVideoDecoder.render(frame, surface);
      }
    });
  }

  FfmpegVideoSurface(NativeOutput nativeOutput) {
    this.nativeOutput = nativeOutput;
  }

  /** Retire the old producer before Media3 acknowledges removal/replacement of its output. */
  void setOutput(@Nullable Object output) {
    Surface next = output instanceof Surface ? (Surface) output : null;
    if (surface != next) {
      release();
      surface = next;
    }
  }

  int render(VideoDecoderOutputBuffer frame, Surface target) throws FfmpegDecoderException {
    if (!target.isValid()) {
      release();
      return OUTPUT_NONE;
    }
    setOutput(target);
    if (frame.decoderPrivate == 0) return OUTPUT_NONE;
    try {
      if (!attemptedCreation) {
        // Allocation failure should not cause an allocation retry on every video frame.
        attemptedCreation = true;
        handle = nativeOutput.create();
      }
      if (handle != 0) return nativeOutput.render(handle, frame.decoderPrivate, target);
      nativeOutput.renderCpu(frame, target);
      return OUTPUT_RGBA;
    } catch (FfmpegDecoderException | RuntimeException failure) {
      // This frame is still released by the renderer. Retire the producer before recovery starts.
      release();
      throw failure;
    }
  }

  /** Idempotent; the renderer may be enabled again with a new Surface after being disabled. */
  void release() {
    long retired = handle;
    handle = 0;
    surface = null;
    attemptedCreation = false;
    if (retired != 0) nativeOutput.release(retired);
  }

  private static native long nativeCreate();
  private static native int nativeRender(long output, long frame, Surface surface)
      throws FfmpegDecoderException;
  private static native void nativeRelease(long output);
}
