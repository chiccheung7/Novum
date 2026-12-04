/* Copyright 2026 Novum contributors. Licensed under the Apache License, Version 2.0. */
package androidx.media3.decoder.ffmpeg;

import android.view.Surface;
import androidx.annotation.Nullable;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.decoder.Decoder;
import androidx.media3.decoder.DecoderInputBuffer;
import androidx.media3.decoder.VideoDecoderOutputBuffer;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

/**
 * Bounded asynchronous decoder with real send/receive draining. SimpleDecoder's one-input/one-output
 * contract loses delayed B-frames at EOS; this worker sends NULL and receives until AVERROR_EOF.
 * AVFrame references are owned by output buffers, including across flush and codec release.
 */
@UnstableApi
public final class FfmpegVideoDecoder
    implements Decoder<DecoderInputBuffer, VideoDecoderOutputBuffer, FfmpegDecoderException> {
  static final int AGAIN = 0, FRAME = 1, END = 2;
  interface Codec {
    /** 0 accepted; 1 EAGAIN (receive before retrying the SAME packet). */
    int send(@Nullable ByteBuffer data, int size, long pts, boolean key) throws FfmpegDecoderException;
    int receive(VideoDecoderOutputBuffer output, int mode) throws FfmpegDecoderException;
    void flush();
    void releaseFrame(VideoDecoderOutputBuffer output);
    void release();
  }
  private final Object lock = new Object();
  private final ArrayDeque<DecoderInputBuffer> inputs = new ArrayDeque<>();
  private final ArrayDeque<DecoderInputBuffer> queuedInputs = new ArrayDeque<>();
  private final ArrayDeque<VideoDecoderOutputBuffer> outputs = new ArrayDeque<>();
  private final ArrayDeque<VideoDecoderOutputBuffer> queuedOutputs = new ArrayDeque<>();
  private final Set<VideoDecoderOutputBuffer> unrenderedOutputs = new HashSet<>();
  private final Codec codec;
  private final String name;
  private final Thread thread;
  @Nullable private DecoderInputBuffer dequeuedInput;
  @Nullable private FfmpegDecoderException error;
  @Nullable private Callback callback;
  @Nullable private Executor executor;
  private boolean released;
  private int generation, skipped;
  private long outputStartTimeUs = Long.MIN_VALUE;
  private volatile @C.VideoOutputMode int outputMode = C.VIDEO_OUTPUT_MODE_SURFACE_YUV;

  public FfmpegVideoDecoder(Format format) throws FfmpegDecoderException {
    this(new NativeCodec(format), "ffmpeg-" + FfmpegLibrary.getVersion() + "-" + format.sampleMimeType);
  }
  FfmpegVideoDecoder(Codec codec, String name) {
    this.codec = codec;
    this.name = name;
    for (int i = 0; i < 4; i++) {
      inputs.add(new DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_DIRECT, 64));
    }
    for (int i = 0; i < 3; i++) outputs.add(new VideoDecoderOutputBuffer(this::releaseOutput));
    thread = new Thread(this::run, "NovumFfmpegVideo");
    thread.start();
  }
  @Override public String getName() { return name; }
  void setOutputMode(@C.VideoOutputMode int mode) { outputMode = mode; }
  @Override public void setOutputStartTimeUs(long pts) { synchronized (lock) { outputStartTimeUs = pts; } }
  @Override public void setCallback(Callback callback, Executor executor) {
    synchronized (lock) {
      this.callback = callback;
      this.executor = executor;
      signal(false);
      if (!queuedOutputs.isEmpty()) signal(true);
    }
  }
  @Override @Nullable public DecoderInputBuffer dequeueInputBuffer() throws FfmpegDecoderException {
    synchronized (lock) {
      checkError();
      if (released) return null;
      if (dequeuedInput != null) throw new IllegalStateException("Input already dequeued");
      dequeuedInput = inputs.pollFirst();
      return dequeuedInput;
    }
  }
  @Override public void queueInputBuffer(DecoderInputBuffer input) throws FfmpegDecoderException {
    synchronized (lock) {
      checkError();
      if (released || input != dequeuedInput) throw new IllegalStateException("Input not owned");
      if (input.isEncrypted()) throw new FfmpegDecoderException("Encrypted video is unsupported");
      queuedInputs.addLast(input);
      dequeuedInput = null;
      lock.notifyAll();
    }
  }
  @Override @Nullable public VideoDecoderOutputBuffer dequeueOutputBuffer() throws FfmpegDecoderException {
    synchronized (lock) {
      checkError();
      VideoDecoderOutputBuffer output = queuedOutputs.pollFirst();
      if (output != null) unrenderedOutputs.add(output);
      return output;
    }
  }
  /** DecoderVideoRenderer otherwise forgets its pending output on disable/reinitialization. */
  void releaseUnrenderedOutputs() {
    synchronized (lock) {
      for (VideoDecoderOutputBuffer output : new ArrayList<>(unrenderedOutputs)) output.release();
    }
  }
  /** A YUV consumer owns handed-off output independently, including after codec release. */
  void outputHandedOff(VideoDecoderOutputBuffer output) {
    synchronized (lock) { unrenderedOutputs.remove(output); }
  }
  @Override public void flush() {
    synchronized (lock) {
      generation++;
      skipped = 0;
      outputStartTimeUs = Long.MIN_VALUE;
      if (dequeuedInput != null) { recycleInput(dequeuedInput); dequeuedInput = null; }
      while (!queuedInputs.isEmpty()) recycleInput(queuedInputs.removeFirst());
      while (!queuedOutputs.isEmpty()) queuedOutputs.removeFirst().release();
      lock.notifyAll(); // In-flight input is recycled by its worker after observing this generation.
    }
  }
  @Override public void release() {
    synchronized (lock) { released = true; lock.notifyAll(); }
    boolean interrupted = false;
    while (true) {
      try { thread.join(); break; } catch (InterruptedException e) { interrupted = true; }
    }
    if (interrupted) Thread.currentThread().interrupt();
  }
  private void checkError() throws FfmpegDecoderException { if (error != null) throw error; }
  private void recycleInput(DecoderInputBuffer input) {
    input.clear(); inputs.addLast(input); signal(false);
  }
  private void releaseOutput(VideoDecoderOutputBuffer output) {
    synchronized (lock) {
      if (outputs.contains(output)) return;
      unrenderedOutputs.remove(output);
      codec.releaseFrame(output); // AVFrame unref is independent of AVCodecContext's lifetime.
      output.clear(); output.decoderPrivate = 0; outputs.addLast(output); lock.notifyAll();
    }
  }
  private void signal(boolean output) {
    Callback listener = callback;
    Executor target = executor;
    if (listener == null || target == null || released) return;
    try { target.execute(output ? listener::onOutputBufferAvailable : listener::onInputBufferAvailable); }
    catch (RejectedExecutionException ignored) { /* Playback looper is retiring. */ }
  }
  private void run() {
    DecoderInputBuffer pending = null;
    int epoch = 0;
    boolean receive = false, draining = false, blocked = false;
    try {
      while (true) {
        VideoDecoderOutputBuffer output = null;
        boolean reset = false;
        synchronized (lock) {
          while (!released && epoch == generation
              && (outputs.isEmpty() || (!receive && pending == null && queuedInputs.isEmpty()))) lock.wait();
          if (released) break;
          if (epoch != generation) {
            if (pending != null) { recycleInput(pending); pending = null; }
            epoch = generation;
            receive = draining = blocked = false;
            reset = true;
          } else if (receive) output = outputs.removeFirst();
          else if (pending == null) pending = queuedInputs.removeFirst();
        }
        if (reset) { codec.flush(); continue; }
        if (output != null) {
          int result;
          try { result = codec.receive(output, outputMode); }
          catch (Throwable failure) { output.release(); throw failure; }
          synchronized (lock) {
            if (epoch != generation || released) { output.release(); continue; }
            // A successful receive satisfies send(EAGAIN). Once drained, retry that packet.
            if (result == FRAME) blocked = false;
            if (result == FRAME && output.timeUs < outputStartTimeUs) {
              skipped++; output.release();
            } else if (result == FRAME || result == END) {
              if (result == END) { output.addFlag(C.BUFFER_FLAG_END_OF_STREAM); receive = draining = false; }
              output.skippedOutputBufferCount = skipped;
              skipped = 0;
              queuedOutputs.addLast(output); signal(true);
            } else {
              output.release();
              if (blocked || draining) throw new FfmpegDecoderException("FFmpeg made no send/receive progress");
              receive = false;
            }
          }
        } else if (pending != null) {
          boolean end = pending.isEndOfStream();
          ByteBuffer data = end ? null : pending.data;
          if (!end && data == null) throw new FfmpegDecoderException("Missing video packet");
          int result = codec.send(data, end ? 0 : data.remaining(), pending.timeUs, pending.isKeyFrame());
          synchronized (lock) {
            blocked = result != 0;
            if (!blocked) { recycleInput(pending); pending = null; draining = end; }
            receive = true;
          }
        }
      }
    } catch (InterruptedException failure) {
      Thread.currentThread().interrupt();
      synchronized (lock) { error = new FfmpegDecoderException("Video worker interrupted", failure); signal(true); }
    } catch (Throwable failure) {
      synchronized (lock) {
        error = failure instanceof FfmpegDecoderException ? (FfmpegDecoderException) failure
            : new FfmpegDecoderException("Video decode failed", failure);
        signal(true);
      }
    } finally {
      synchronized (lock) {
        if (pending != null) recycleInput(pending);
        while (!queuedOutputs.isEmpty()) queuedOutputs.removeFirst().release();
      }
      codec.release();
    }
  }
  static byte[] extraData(Format format) throws FfmpegDecoderException {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    for (byte[] part : format.initializationData) {
      if ((long) bytes.size() + part.length > 8 * 1024 * 1024) throw new FfmpegDecoderException("Oversized extradata");
      bytes.write(part, 0, part.length);
    }
    return bytes.toByteArray();
  }
  static void render(VideoDecoderOutputBuffer output, Surface surface) throws FfmpegDecoderException {
    if (output.decoderPrivate != 0 && surface.isValid()) nativeRender(output.decoderPrivate, surface);
  }
  private static final class NativeCodec implements Codec {
    private long context;
    NativeCodec(Format format) throws FfmpegDecoderException {
      if (format.sampleMimeType == null
          || !ExperimentalFfmpegVideoRenderer.isSupportedVideoFormat(format)
          || !FfmpegLibrary.isAvailable()) {
        throw new FfmpegDecoderException("FFmpeg SDR video library unavailable");
      }
      String codec = FfmpegLibrary.getCodecName(format.sampleMimeType);
      if (codec == null) throw new FfmpegDecoderException("Unsupported video codec");
      context = nativeInitialize(codec, extraData(format),
          Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors() - 1)),
          format.width, format.height, format.pixelWidthHeightRatio);
      if (context == 0) throw new FfmpegDecoderException("Unable to open FFmpeg video decoder");
    }
    @Override public int send(@Nullable ByteBuffer data, int size, long pts, boolean key) throws FfmpegDecoderException {
      return nativeSend(context, data, size, pts, key);
    }
    @Override public int receive(VideoDecoderOutputBuffer output, int mode) throws FfmpegDecoderException {
      return nativeReceive(context, output, mode);
    }
    @Override public void flush() { nativeFlush(context); }
    @Override public void releaseFrame(VideoDecoderOutputBuffer output) {
      if (output.decoderPrivate != 0) nativeReleaseFrame(output.decoderPrivate);
    }
    @Override public void release() { if (context != 0) { nativeRelease(context); context = 0; } }
  }
  private static native long nativeInitialize(String codec, byte[] extra, int threads,
      int width, int height, float pixelRatio) throws FfmpegDecoderException;
  private static native int nativeSend(long ctx, @Nullable ByteBuffer data, int size, long pts, boolean key)
      throws FfmpegDecoderException;
  private static native int nativeReceive(long ctx, VideoDecoderOutputBuffer output, int mode) throws FfmpegDecoderException;
  private static native void nativeFlush(long ctx);
  private static native void nativeRelease(long ctx);
  private static native void nativeReleaseFrame(long frame);
  private static native void nativeRender(long frame, Surface surface) throws FfmpegDecoderException;
}
