/* Copyright 2020 The Android Open Source Project; Copyright 2026 Novum contributors.
 * Licensed under the Apache License, Version 2.0. */
package androidx.media3.decoder.ffmpeg;

import android.os.Handler;
import android.view.Surface;
import androidx.annotation.Nullable;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.util.TraceUtil;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.decoder.CryptoConfig;
import androidx.media3.decoder.VideoDecoderOutputBuffer;
import androidx.media3.exoplayer.ExoPlaybackException;
import androidx.media3.exoplayer.Renderer;
import androidx.media3.exoplayer.RendererCapabilities;
import androidx.media3.exoplayer.video.DecoderVideoRenderer;
import androidx.media3.exoplayer.video.VideoRendererEventListener;

/**
 * Real software video extension; name/constructor match DefaultRenderersFactory's discovery API.
 * Media3 owns clock synchronization, presentation, late-frame dropping and seek/first-frame events.
 * Surface output uses SDR EGL/YUV with an RGBA fallback. DRM, HDR, Dolby Vision and rotation are
 * deliberately not claimed.
 */
@UnstableApi
public final class ExperimentalFfmpegVideoRenderer extends DecoderVideoRenderer {
  @Nullable private FfmpegVideoDecoder videoDecoder;
  private final FfmpegVideoSurface videoSurface;
  private @C.VideoOutputMode int outputMode = C.VIDEO_OUTPUT_MODE_NONE;

  public ExperimentalFfmpegVideoRenderer(long joiningMs, @Nullable Handler handler,
      @Nullable VideoRendererEventListener listener, int maxDroppedFrames) {
    this(joiningMs, handler, listener, maxDroppedFrames, new FfmpegVideoSurface());
  }
  ExperimentalFfmpegVideoRenderer(long joiningMs, @Nullable Handler handler,
      @Nullable VideoRendererEventListener listener, int maxDroppedFrames,
      FfmpegVideoSurface videoSurface) {
    super(joiningMs, handler, listener, maxDroppedFrames);
    this.videoSurface = videoSurface;
  }
  @Override public String getName() { return "NovumFfmpegVideoRenderer"; }

  @Override public void handleMessage(int messageType, @Nullable Object message)
      throws ExoPlaybackException {
    if (messageType == Renderer.MSG_SET_VIDEO_OUTPUT) videoSurface.setOutput(message);
    super.handleMessage(messageType, message);
  }

  @Override public @RendererCapabilities.Capabilities int supportsFormat(Format format) {
    String mime = format.sampleMimeType;
    if (mime == null || !MimeTypes.isVideo(mime)) return RendererCapabilities.create(C.FORMAT_UNSUPPORTED_TYPE);
    if (format.drmInitData != null || format.cryptoType != C.CRYPTO_TYPE_NONE) {
      return RendererCapabilities.create(C.FORMAT_UNSUPPORTED_DRM);
    }
    if (!isSupportedVideoFormat(format) || !FfmpegLibrary.supportsFormat(mime)) {
      return RendererCapabilities.create(C.FORMAT_UNSUPPORTED_SUBTYPE);
    }
    if (format.width > 4096 || format.height > 4096
        || (format.width > 0 && format.height > 0 && (long) format.width * format.height > 4096L * 2304)) {
      return RendererCapabilities.create(C.FORMAT_EXCEEDS_CAPABILITIES);
    }
    return RendererCapabilities.create(C.FORMAT_HANDLED, ADAPTIVE_NOT_SEAMLESS,
        TUNNELING_NOT_SUPPORTED, HARDWARE_ACCELERATION_NOT_SUPPORTED, DECODER_SUPPORT_PRIMARY);
  }
  static boolean isSdrFormat(Format format) {
    return !MimeTypes.VIDEO_DOLBY_VISION.equals(format.sampleMimeType) && format.rotationDegrees == 0
        && (format.colorInfo == null || (format.colorInfo.colorSpace != C.COLOR_SPACE_BT2020
            && format.colorInfo.colorTransfer != C.COLOR_TRANSFER_ST2084
            && format.colorInfo.colorTransfer != C.COLOR_TRANSFER_HLG && format.colorInfo.hdrStaticInfo == null));
  }
  static boolean isSupportedVideoFormat(Format format) {
    return isSdrFormat(format) && FfmpegAv1FormatSupport.supports(format);
  }
  @Override protected FfmpegVideoDecoder createDecoder(Format format, @Nullable CryptoConfig crypto)
      throws FfmpegDecoderException {
    if (crypto != null || !isSupportedVideoFormat(format)) {
      throw new FfmpegDecoderException("Unsupported clear SDR video format");
    }
    TraceUtil.beginSection("createNovumFfmpegVideoDecoder");
    try {
      videoDecoder = new FfmpegVideoDecoder(format);
      videoDecoder.setOutputMode(outputMode);
      return videoDecoder;
    } finally { TraceUtil.endSection(); }
  }
  @Override protected void renderOutputBufferToSurface(VideoDecoderOutputBuffer output, Surface surface)
      throws FfmpegDecoderException {
    try { videoSurface.render(output, surface); }
    finally { output.release(); }
  }
  @Override protected void renderOutputBuffer(VideoDecoderOutputBuffer output, long timeUs, Format format)
      throws androidx.media3.decoder.DecoderException {
    super.renderOutputBuffer(output, timeUs, format);
    if (videoDecoder != null) videoDecoder.outputHandedOff(output);
  }
  @Override protected void releaseDecoder() {
    try {
      // Base Media3 clears its private pending-buffer field without calling release(). A native
      // AVFrame ref must be retired here; frames already handed to a YUV consumer stay owned there.
      if (videoDecoder != null) videoDecoder.releaseUnrenderedOutputs();
    } finally {
      super.releaseDecoder();
      videoDecoder = null;
    }
  }
  @Override protected void setDecoderOutputMode(@C.VideoOutputMode int mode) {
    if (mode != C.VIDEO_OUTPUT_MODE_SURFACE_YUV) videoSurface.setOutput(null);
    outputMode = mode;
    if (videoDecoder != null) videoDecoder.setOutputMode(mode);
  }
  @Override protected void onDisabled() {
    try { super.onDisabled(); }
    finally { videoSurface.release(); }
  }
  // Default NO_REUSE drains B-frames and recreates the decoder on extradata/format changes.
}
