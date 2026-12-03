/* Copyright 2026 Novum contributors. Licensed under the Apache License, Version 2.0. */
package androidx.media3.decoder.ffmpeg;

import static org.junit.Assert.*;
import androidx.media3.common.C;
import androidx.media3.common.ColorInfo;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.decoder.DecoderInputBuffer;
import androidx.media3.decoder.VideoDecoderOutputBuffer;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class FfmpegVideoDecoderTest {
  private static class FakeCodec implements FfmpegVideoDecoder.Codec {
    final ArrayDeque<Long> ready = new ArrayDeque<>();
    final List<Long> delayed = new ArrayList<>();
    final AtomicInteger releases = new AtomicInteger(), framesReleased = new AtomicInteger(), flushes = new AtomicInteger();
    boolean end;
    @Override public int send(ByteBuffer data, int size, long pts, boolean key) throws FfmpegDecoderException {
      if (data == null) {
        Collections.sort(delayed);
        ready.addAll(delayed); delayed.clear(); end = true;
      } else delayed.add(pts);
      return 0;
    }
    @Override public int receive(VideoDecoderOutputBuffer out, int mode) throws FfmpegDecoderException {
      Long pts = ready.pollFirst();
      if (pts != null) {
        out.init(pts, mode, null); out.decoderPrivate = pts + 1; out.initForPrivateFrame(64, 64);
        return FfmpegVideoDecoder.FRAME;
      }
      return end ? FfmpegVideoDecoder.END : FfmpegVideoDecoder.AGAIN;
    }
    @Override public void flush() { ready.clear(); delayed.clear(); end = false; flushes.incrementAndGet(); }
    @Override public void releaseFrame(VideoDecoderOutputBuffer out) {
      if (out.decoderPrivate != 0) framesReleased.incrementAndGet();
    }
    @Override public void release() { releases.incrementAndGet(); }
  }
  private static void packet(FfmpegVideoDecoder decoder, long pts) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    DecoderInputBuffer input;
    while ((input = decoder.dequeueInputBuffer()) == null) {
      assertTrue("input timeout", System.nanoTime() < deadline); Thread.sleep(2);
    }
    if (pts == Long.MAX_VALUE) input.addFlag(C.BUFFER_FLAG_END_OF_STREAM);
    else { input.timeUs = pts; input.ensureSpaceForWrite(1); input.data.put((byte) 1); input.flip(); }
    decoder.queueInputBuffer(input);
  }
  private static VideoDecoderOutputBuffer next(FfmpegVideoDecoder decoder) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    VideoDecoderOutputBuffer output;
    while ((output = decoder.dequeueOutputBuffer()) == null) {
      assertTrue("output timeout", System.nanoTime() < deadline); Thread.sleep(2);
    }
    return output;
  }
  private static List<Long> drain(FfmpegVideoDecoder decoder) throws Exception {
    List<Long> result = new ArrayList<>();
    while (true) {
      VideoDecoderOutputBuffer out = next(decoder);
      boolean end = out.isEndOfStream();
      if (!end) result.add(out.timeUs);
      out.release();
      if (end) return result;
    }
  }
  @Test public void eosDrainsAllReorderedFramesBeforeEosWithBoundedPool() throws Exception {
    FakeCodec codec = new FakeCodec();
    FfmpegVideoDecoder decoder = new FfmpegVideoDecoder(codec, "test");
    try {
      for (long pts : new long[]{200, 0, 100, 500, 300, 400}) packet(decoder, pts);
      packet(decoder, Long.MAX_VALUE);
      assertEquals(Arrays.asList(0L, 100L, 200L, 300L, 400L, 500L), drain(decoder));
      assertEquals(6, codec.framesReleased.get());
    } finally { decoder.release(); decoder.release(); }
    assertEquals(1, codec.releases.get());
  }
  @Test public void sendEagainDrainsThenRetriesSamePacketInsteadOfFailing() throws Exception {
    List<Long> attempts = Collections.synchronizedList(new ArrayList<>());
    FakeCodec codec = new FakeCodec() {
      boolean first = true;
      @Override public int send(ByteBuffer data, int size, long pts, boolean key) throws FfmpegDecoderException {
        if (data != null) {
          attempts.add(pts);
          if (first) { first = false; ready.add(50L); return 1; }
        }
        return super.send(data, size, pts, key);
      }
    };
    FfmpegVideoDecoder decoder = new FfmpegVideoDecoder(codec, "test");
    try {
      packet(decoder, 100); packet(decoder, Long.MAX_VALUE);
      assertEquals(Arrays.asList(50L, 100L), drain(decoder));
      assertEquals(Arrays.asList(100L, 100L), attempts);
    } finally { decoder.release(); }
  }
  @Test public void seekCutoffUsesOutputPresentationTimeAndReportsSkippedFrames() throws Exception {
    FakeCodec codec = new FakeCodec();
    FfmpegVideoDecoder decoder = new FfmpegVideoDecoder(codec, "test");
    try {
      decoder.setOutputStartTimeUs(100);
      packet(decoder, 200); packet(decoder, 0); packet(decoder, 100); packet(decoder, Long.MAX_VALUE);
      VideoDecoderOutputBuffer first = next(decoder);
      assertEquals(100, first.timeUs); assertEquals(1, first.skippedOutputBufferCount); first.release();
      assertEquals(Collections.singletonList(200L), drain(decoder));
    } finally { decoder.release(); }
  }
  @Test public void flushDiscardsAnInFlightOldFrameAndResetsDelayedCodecState() throws Exception {
    CountDownLatch inReceive = new CountDownLatch(1), proceed = new CountDownLatch(1);
    FakeCodec codec = new FakeCodec() {
      boolean first = true;
      @Override public int receive(VideoDecoderOutputBuffer out, int mode) throws FfmpegDecoderException {
        if (first) {
          first = false; inReceive.countDown();
          try { assertTrue(proceed.await(5, TimeUnit.SECONDS)); }
          catch (InterruptedException e) { throw new FfmpegDecoderException("interrupted", e); }
          out.init(0, mode, null); out.decoderPrivate = 1; return FfmpegVideoDecoder.FRAME;
        }
        return super.receive(out, mode);
      }
    };
    FfmpegVideoDecoder decoder = new FfmpegVideoDecoder(codec, "test");
    try {
      packet(decoder, 0); assertTrue(inReceive.await(5, TimeUnit.SECONDS));
      decoder.flush(); decoder.setOutputStartTimeUs(300); proceed.countDown();
      packet(decoder, 300); packet(decoder, Long.MAX_VALUE);
      assertEquals(Collections.singletonList(300L), drain(decoder));
      assertEquals(1, codec.flushes.get()); assertEquals(2, codec.framesReleased.get());
    } finally { proceed.countDown(); decoder.release(); }
  }
  @Test public void heldFrameCanBeReleasedAfterDecoderIsReleased() throws Exception {
    FakeCodec codec = new FakeCodec();
    FfmpegVideoDecoder decoder = new FfmpegVideoDecoder(codec, "test");
    packet(decoder, 0); packet(decoder, Long.MAX_VALUE);
    VideoDecoderOutputBuffer held = next(decoder);
    decoder.release();
    held.release();
    assertEquals(1, codec.framesReleased.get());
    assertEquals(1, codec.releases.get());
  }
  @Test public void rendererTeardownReleasesPendingButNotHandedOffConsumerFrames() throws Exception {
    FakeCodec codec = new FakeCodec();
    FfmpegVideoDecoder decoder = new FfmpegVideoDecoder(codec, "test");
    packet(decoder, 0); packet(decoder, 100); packet(decoder, Long.MAX_VALUE);
    VideoDecoderOutputBuffer consumer = next(decoder);
    decoder.outputHandedOff(consumer);
    VideoDecoderOutputBuffer pending = next(decoder);
    decoder.releaseUnrenderedOutputs();
    decoder.release();
    assertEquals(0, pending.decoderPrivate);
    assertTrue(consumer.decoderPrivate != 0);
    assertEquals(1, codec.framesReleased.get());
    consumer.release();
    assertEquals(2, codec.framesReleased.get());
  }
  @Test public void sdrRendererDoesNotAdvertiseHdrDvOrRotation() {
    Format.Builder builder = new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H265);
    assertTrue(ExperimentalFfmpegVideoRenderer.isSdrFormat(builder.build()));
    for (int transfer : new int[]{C.COLOR_TRANSFER_ST2084, C.COLOR_TRANSFER_HLG}) {
      assertFalse(ExperimentalFfmpegVideoRenderer.isSdrFormat(builder.setColorInfo(
          new ColorInfo.Builder().setColorTransfer(transfer).build()).build()));
    }
    assertFalse(ExperimentalFfmpegVideoRenderer.isSdrFormat(builder.setColorInfo(null).setRotationDegrees(90).build()));
    assertFalse(ExperimentalFfmpegVideoRenderer.isSdrFormat(builder.setRotationDegrees(0)
        .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION).build()));
  }
}
