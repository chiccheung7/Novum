/* Copyright 2026 Novum contributors. Licensed under the Apache License, Version 2.0. */
package androidx.media3.decoder.ffmpeg;

import static org.junit.Assert.*;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.media.Image;
import android.media.ImageReader;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.PixelCopy;
import android.view.View;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.decoder.DecoderInputBuffer;
import androidx.media3.decoder.VideoDecoderOutputBuffer;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.Renderer;
import androidx.media3.exoplayer.analytics.AnalyticsListener;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import org.junit.BeforeClass;
import org.junit.Test;
import org.junit.runner.RunWith;
import androidx.media3.decoder.ffmpeg.FfmpegVideoDecoderIntegrationTest.SurfacePlaybackActivity;

/** Self-authored lossless AV1 assets -> actual libdav1d JNI -> YUV, EGL and retained CPU outputs. */
@UnstableApi
@RunWith(AndroidJUnit4.class)
public final class FfmpegAv1IntegrationTest {
  private static final int WIDTH = 64, HEIGHT = 48, FRAMES = 8;
  private static final long TIMEOUT_MS = 20_000;
  private static final List<Long> EXPECTED_PTS = Arrays.asList(
      0L, 41666L, 83333L, 125000L, 166666L, 208333L, 250000L, 291666L);

  @BeforeClass public static void requireRealDav1d() {
    assertTrue("The real FFmpeg JNI library must be available", FfmpegLibrary.isAvailable());
    assertEquals("AV1 must resolve to the linked dav1d implementation", "libdav1d",
        FfmpegLibrary.getCodecName(MimeTypes.VIDEO_AV1));
    // This probes avcodec_find_decoder_by_name, rather than trusting the MIME mapping alone.
    assertTrue("The actual native library must contain libdav1d",
        FfmpegLibrary.supportsFormat(MimeTypes.VIDEO_AV1));
  }

  @Test(timeout = 60_000) public void eightBitFramesDrainReplayAndRenderThroughRealEgl() throws Exception {
    verifySdr(clip("av1-sdr8.ivf", 8), FfmpegVideoSurface.OUTPUT_EGL_YUV);
  }

  @Test(timeout = 60_000) public void tenBitSdrFramesDrainReplayAndUseExplicitCpuFallback() throws Exception {
    verifySdr(clip("av1-sdr10.ivf", 10), FfmpegVideoSurface.OUTPUT_RGBA);
  }

  private static void verifySdr(Clip clip, int expectedOutput) throws Exception {
    FfmpegVideoDecoder decoder = new FfmpegVideoDecoder(clip.format());
    FfmpegVideoSurface surface = new FfmpegVideoSurface();
    ImageReader reader = ImageReader.newInstance(WIDTH, HEIGHT, PixelFormat.RGBA_8888, 2);
    try {
      decoder.setOutputMode(C.VIDEO_OUTPUT_MODE_YUV);
      assertEquals(EXPECTED_PTS, drain(decoder, clip, output -> assertYuv(output, clip.bits)));
      decoder.flush();
      decoder.setOutputMode(C.VIDEO_OUTPUT_MODE_SURFACE_YUV);
      assertEquals(EXPECTED_PTS, drain(decoder, clip, output -> {
        assertEquals("The eight-bit shader and ten-bit CPU fallback must be distinguished",
            expectedOutput, surface.render(output, reader.getSurface()));
        assertRgba(reader, frameIndex(output.timeUs), clip.bits);
      }));
    } finally {
      surface.release();
      decoder.release();
      reader.close();
    }
  }

  @Test(timeout = 60_000) public void av1HeldFramesRemainRenderableAcrossFlushAndCodecRelease() throws Exception {
    for (int bits : new int[]{8, 10}) {
      Clip clip = clip(bits == 8 ? "av1-sdr8.ivf" : "av1-sdr10.ivf", bits);
      FfmpegVideoDecoder decoder = new FfmpegVideoDecoder(clip.format());
      FfmpegVideoSurface surface = new FfmpegVideoSurface();
      ImageReader reader = ImageReader.newInstance(WIDTH, HEIGHT, PixelFormat.RGBA_8888, 2);
      VideoDecoderOutputBuffer held = null, afterSeek = null;
      int path = bits == 8 ? FfmpegVideoSurface.OUTPUT_EGL_YUV : FfmpegVideoSurface.OUTPUT_RGBA;
      try {
        decoder.setOutputMode(C.VIDEO_OUTPUT_MODE_SURFACE_YUV);
        held = firstFrame(decoder, clip);
        assertEquals(path, surface.render(held, reader.getSurface()));
        assertRgba(reader, frameIndex(held.timeUs), bits);
        decoder.flush();
        afterSeek = firstFrame(decoder, clip);
        decoder.release();
        assertEquals("A held AVFrame must not borrow its freed codec", path,
            surface.render(held, reader.getSurface()));
        assertRgba(reader, frameIndex(held.timeUs), bits);
        held.release();
        assertEquals(0L, held.decoderPrivate);
        held = null;
        assertEquals("The second held frame retains independent conversion ownership", path,
            surface.render(afterSeek, reader.getSurface()));
        assertRgba(reader, frameIndex(afterSeek.timeUs), bits);
        afterSeek.release();
        assertEquals(0L, afterSeek.decoderPrivate);
        afterSeek = null;
      } finally {
        surface.release();
        if (held != null) held.release();
        if (afterSeek != null) afterSeek.release();
        decoder.release();
        reader.close();
      }
    }
  }

  @Test(timeout = 60_000) public void pqHeadersAreRejectedWhenContainerColorInfoIsAbsent() throws Exception {
    assertNativeHdrRejected("av1-pq10.ivf");
  }

  @Test(timeout = 60_000) public void hlgHeadersAreRejectedWhenContainerColorInfoIsAbsent() throws Exception {
    assertNativeHdrRejected("av1-hlg10.ivf");
  }

  @Test(timeout = 60_000) public void decodedDepthChromaAndMatrixCannotBypassNativeAv1Gate() throws Exception {
    for (String name : new String[]{"av1-professional12.ivf", "av1-high444.ivf", "av1-ycgco10.ivf"}) {
      // Deliberately omit the codec/profile string and all ColorInfo. Only libdav1d's actual
      // decoded profile/pixel format can identify these unsupported streams.
      Format disguised = clip(name, 10).format().buildUpon().setCodecs(null).setColorInfo(null).build();
      assertTrue(ExperimentalFfmpegVideoRenderer.isSdrFormat(disguised));
      FfmpegVideoDecoder decoder = new FfmpegVideoDecoder(disguised);
      try {
        try {
          drain(decoder, clip(name, 10), frame -> fail("Unsupported AV1 pixels escaped the native gate"));
          fail("The actual AV1 sequence header must reject " + name);
        } catch (FfmpegDecoderException expected) {
          assertNotNull(expected.getMessage());
          assertTrue("Expected the decoded AV1 profile/depth/matrix guard for " + name + ": " + expected.getMessage(),
              expected.getMessage().contains("AV1"));
        }
      } finally { decoder.release(); }
    }
  }

  private static void assertNativeHdrRejected(String asset) throws Exception {
    Clip clip = clip(asset, 10);
    Format missingColorMetadata = clip.format();
    assertNull("No container color metadata may short-circuit the native boundary", missingColorMetadata.colorInfo);
    assertTrue(ExperimentalFfmpegVideoRenderer.isSdrFormat(missingColorMetadata));
    FfmpegVideoDecoder decoder = new FfmpegVideoDecoder(missingColorMetadata);
    try {
      try {
        drain(decoder, clip, output -> fail("HDR pixels must never reach an SDR output buffer"));
        fail("The AV1 sequence header must enforce native HDR rejection");
      } catch (FfmpegDecoderException expected) {
        assertNotNull(expected.getMessage());
        assertTrue("Expected the real decoded-frame HDR guard, got: " + expected.getMessage(),
            expected.getMessage().contains("HDR"));
      }
    } finally { decoder.release(); }
  }

  @Test(timeout = 90_000) public void reflectedAv1PlayerSeeksAndSurvivesRealSurfaceViewRecreation() throws Exception {
    byte[] webm = asset("av1-sdr8.webm");
    assertEquals(856, webm.length);
    File file = File.createTempFile("novum-av1-surface-", ".webm",
        InstrumentationRegistry.getInstrumentation().getTargetContext().getCacheDir());
    ActivityScenario<SurfacePlaybackActivity> scenario = null;
    AtomicReference<PlaybackException> failure = new AtomicReference<>();
    AtomicReference<String> decoderName = new AtomicReference<>();
    AtomicReference<String> rendererName = new AtomicReference<>();
    AtomicInteger firstFrames = new AtomicInteger();
    try {
      try (FileOutputStream output = new FileOutputStream(file)) { output.write(webm); }
      scenario = ActivityScenario.launch(SurfacePlaybackActivity.class);
      scenario.onActivity(activity -> {
        DefaultRenderersFactory factory = new DefaultRenderersFactory(activity)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER);
        ExoPlayer actual = new ExoPlayer.Builder(activity, factory).build();
        activity.player = actual;
        actual.setTrackSelectionParameters(actual.getTrackSelectionParameters().buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true).build());
        actual.addAnalyticsListener(new AnalyticsListener() {
          @Override public void onVideoDecoderInitialized(EventTime time, String name,
              long timestampMs, long durationMs) {
            decoderName.set(name);
            for (int index = 0; index < actual.getRendererCount(); index++) {
              Renderer renderer = actual.getRenderer(index);
              if (renderer.getTrackType() == C.TRACK_TYPE_VIDEO
                  && renderer.getState() != Renderer.STATE_DISABLED) rendererName.set(renderer.getName());
            }
          }
        });
        actual.addListener(new Player.Listener() {
          @Override public void onRenderedFirstFrame() { firstFrames.incrementAndGet(); }
          @Override public void onPlayerError(PlaybackException error) { failure.set(error); }
        });
        actual.setRepeatMode(Player.REPEAT_MODE_ONE);
        actual.setVideoSurfaceView(activity.video);
        actual.setMediaItem(MediaItem.fromUri(Uri.fromFile(file)));
        actual.prepare();
        actual.play();
      });
      awaitCondition(scenario, activity -> activity.creations.get() > 0
          && activity.video.getHolder().getSurface().isValid(), "AV1 initial Surface creation");
      awaitQuadrants(scenario, failure);
      assertEquals("NovumFfmpegVideoRenderer", rendererName.get());
      assertNotNull(decoderName.get());
      assertTrue("DefaultRenderersFactory must choose the software AV1 extension",
          decoderName.get().startsWith("ffmpeg-") && decoderName.get().contains(MimeTypes.VIDEO_AV1));
      awaitCondition(scenario, activity -> activity.player.isPlaying()
          && activity.player.getCurrentPosition() > 0, "AV1 playback clock must advance");
      AtomicInteger created = new AtomicInteger(), destroyed = new AtomicInteger();
      int initialFirstFrames = firstFrames.get();
      scenario.onActivity(activity -> {
        created.set(activity.creations.get());
        destroyed.set(activity.destructions.get());
        activity.player.pause();
        activity.video.setVisibility(View.INVISIBLE);
      });
      awaitCondition(scenario, activity -> activity.destructions.get() > destroyed.get()
          && !activity.video.getHolder().getSurface().isValid(), "AV1 Surface must really be destroyed");
      scenario.onActivity(activity -> activity.video.setVisibility(View.VISIBLE));
      awaitCondition(scenario, activity -> activity.creations.get() > created.get()
          && activity.video.getHolder().getSurface().isValid(), "AV1 Surface must really be recreated");
      scenario.onActivity(activity -> { activity.player.seekTo(125); activity.player.play(); });
      awaitQuadrants(scenario, failure);
      awaitCondition(scenario, activity -> firstFrames.get() > initialFirstFrames
          && activity.player.isPlaying() && activity.player.getCurrentPosition() >= 125,
          "AV1 seek must present a fresh frame and advance its clock on the new Surface");
      assertNull("Real AV1 SurfaceView playback must stay error free", failure.get());
      scenario.onActivity(SurfacePlaybackActivity::releasePlayer);
    } finally {
      try {
        if (scenario != null) {
          try { scenario.onActivity(SurfacePlaybackActivity::releasePlayer); }
          finally { scenario.close(); }
        }
      } finally { if (file.exists()) assertTrue("Remove only this test's cache file", file.delete()); }
    }
  }

  private interface FrameCheck { void check(VideoDecoderOutputBuffer frame) throws Exception; }

  private static List<Long> drain(FfmpegVideoDecoder decoder, Clip clip, FrameCheck check) throws Exception {
    List<Long> times = new ArrayList<>();
    int next = 0;
    long deadline = SystemClock.elapsedRealtime() + TIMEOUT_MS;
    while (SystemClock.elapsedRealtime() < deadline) {
      if (next <= clip.packets.size() && queue(decoder, clip, next)) next++;
      VideoDecoderOutputBuffer frame;
      while ((frame = decoder.dequeueOutputBuffer()) != null) {
        try {
          if (frame.isEndOfStream()) {
            assertEquals("EOS follows every fixture packet and the queued EOS", clip.packets.size() + 1, next);
            assertEquals(FRAMES, times.size());
            return times;
          }
          assertEquals(WIDTH, frame.width);
          assertEquals(HEIGHT, frame.height);
          assertTrue("Every decoded output owns an AVFrame", frame.decoderPrivate != 0);
          assertEquals("Each output retains its microsecond presentation timestamp",
              EXPECTED_PTS.get(times.size()).longValue(), frame.timeUs);
          times.add(frame.timeUs);
          check.check(frame);
        } finally { frame.release(); }
      }
      SystemClock.sleep(1);
    }
    throw new AssertionError("AV1 decoder failed to drain: sent=" + next + " received=" + times);
  }

  private static VideoDecoderOutputBuffer firstFrame(FfmpegVideoDecoder decoder, Clip clip) throws Exception {
    int next = 0;
    long deadline = SystemClock.elapsedRealtime() + TIMEOUT_MS;
    while (SystemClock.elapsedRealtime() < deadline) {
      if (next <= clip.packets.size() && queue(decoder, clip, next)) next++;
      VideoDecoderOutputBuffer frame = decoder.dequeueOutputBuffer();
      if (frame != null) {
        if (frame.isEndOfStream() || frame.timeUs != 0) {
          frame.release();
          throw new AssertionError("AV1 must first produce the zero-PTS pixel frame");
        }
        return frame;
      }
      SystemClock.sleep(1);
    }
    throw new AssertionError("AV1 first-frame timeout");
  }

  private static boolean queue(FfmpegVideoDecoder decoder, Clip clip, int index) throws Exception {
    DecoderInputBuffer input = decoder.dequeueInputBuffer();
    if (input == null) return false;
    if (index == clip.packets.size()) input.addFlag(C.BUFFER_FLAG_END_OF_STREAM);
    else {
      byte[] packet = clip.packets.get(index);
      input.ensureSpaceForWrite(packet.length);
      assertNotNull(input.data);
      input.data.put(packet);
      input.timeUs = EXPECTED_PTS.get(index);
      if (index == 0) input.addFlag(C.BUFFER_FLAG_KEY_FRAME);
      input.flip();
    }
    decoder.queueInputBuffer(input);
    return true;
  }

  private static int frameIndex(long pts) {
    int index = EXPECTED_PTS.indexOf(pts);
    assertTrue("Unknown AV1 output timestamp " + pts, index >= 0);
    return index;
  }

  private static int value(int plane, int quadrant, int frame) {
    int[][] values = {
      {40 + 8 * frame, 90 + 5 * frame, 150 - 3 * frame, 210 - 7 * frame},
      {80 + 2 * frame, 180 - 3 * frame, 110 + frame, 145 - frame},
      {180 - 2 * frame, 110 + 2 * frame, 160 - 2 * frame, 70 + 3 * frame}
    };
    return values[plane][quadrant];
  }

  private static void assertYuv(VideoDecoderOutputBuffer output, int bits) {
    assertNotNull(output.yuvPlanes);
    assertNotNull(output.yuvStrides);
    int frame = frameIndex(output.timeUs);
    for (int plane = 0; plane < 3; plane++) {
      int width = plane == 0 ? WIDTH : WIDTH / 2;
      int height = plane == 0 ? HEIGHT : HEIGHT / 2;
      for (int quadrant = 0; quadrant < 4; quadrant++) {
        int x = width * ((quadrant & 1) == 0 ? 1 : 3) / 4;
        int y = height * (quadrant < 2 ? 1 : 3) / 4;
        int actual = output.yuvPlanes[plane].get(y * output.yuvStrides[plane] + x) & 0xff;
        // Ten-bit SDR is deliberately reduced to eight-bit output; allow its fractional LSB/dither.
        assertEquals("AV1 YUV plane=" + plane + " frame=" + frame + " quadrant=" + quadrant,
            value(plane, quadrant, frame), actual, bits == 8 ? 0 : 2);
      }
    }
  }

  private static int[] rgb(int frame, int quadrant) {
    double y = (value(0, quadrant, frame) - 16) * 255.0 / 219;
    double u = value(1, quadrant, frame) - 128;
    double v = value(2, quadrant, frame) - 128;
    return new int[]{clamp(y + 1.792741 * v), clamp(y - .213249 * u - .532909 * v),
        clamp(y + 2.112402 * u)};
  }
  private static int clamp(double value) { return (int) Math.max(0, Math.min(255, Math.round(value))); }

  private static void assertRgba(ImageReader reader, int frame, int bits) {
    Image image = null;
    long deadline = SystemClock.elapsedRealtime() + 5_000;
    while (image == null && SystemClock.elapsedRealtime() < deadline) {
      image = reader.acquireLatestImage();
      if (image == null) SystemClock.sleep(5);
    }
    assertNotNull("AV1 must post a real RGBA image", image);
    try {
      assertEquals(WIDTH, image.getWidth());
      assertEquals(HEIGHT, image.getHeight());
      Image.Plane plane = image.getPlanes()[0];
      for (int quadrant = 0; quadrant < 4; quadrant++) {
        int x = WIDTH * ((quadrant & 1) == 0 ? 1 : 3) / 4;
        int y = HEIGHT * (quadrant < 2 ? 1 : 3) / 4;
        int offset = y * plane.getRowStride() + x * plane.getPixelStride();
        int[] expected = rgb(frame, quadrant);
        for (int channel = 0; channel < 3; channel++) {
          assertEquals("AV1 RGBA frame=" + frame + " quadrant=" + quadrant + " channel=" + channel,
              expected[channel], plane.getBuffer().get(offset + channel) & 0xff, bits == 8 ? 5 : 7);
        }
        assertEquals(255, plane.getBuffer().get(offset + 3) & 0xff);
      }
    } finally { image.close(); }
  }

  private static void awaitCondition(ActivityScenario<SurfacePlaybackActivity> scenario,
      Predicate<SurfacePlaybackActivity> condition, String message) {
    long deadline = SystemClock.elapsedRealtime() + 10_000;
    AtomicBoolean passed = new AtomicBoolean();
    while (SystemClock.elapsedRealtime() < deadline) {
      scenario.onActivity(activity -> {
        if (activity.player != null && activity.player.getPlayerError() != null) {
          throw new AssertionError(message, activity.player.getPlayerError());
        }
        passed.set(condition.test(activity));
      });
      if (passed.get()) return;
      SystemClock.sleep(20);
    }
    throw new AssertionError(message);
  }

  private static void awaitQuadrants(ActivityScenario<SurfacePlaybackActivity> scenario,
      AtomicReference<PlaybackException> failure) throws Exception {
    long deadline = SystemClock.elapsedRealtime() + 12_000;
    Handler handler = new Handler(Looper.getMainLooper());
    while (SystemClock.elapsedRealtime() < deadline) {
      assertNull("Actual AV1 Surface playback failed", failure.get());
      Bitmap bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888);
      CountDownLatch copied = new CountDownLatch(1);
      AtomicInteger status = new AtomicInteger(-1);
      try {
        scenario.onActivity(activity -> {
          if (activity.video.getHolder().getSurface().isValid()
              && activity.video.getWidth() > 0 && activity.video.getHeight() > 0) {
            PixelCopy.request(activity.video, bitmap, result -> { status.set(result); copied.countDown(); }, handler);
          } else copied.countDown();
        });
        assertTrue("AV1 PixelCopy callback must finish", copied.await(3, TimeUnit.SECONDS));
        if (status.get() == PixelCopy.SUCCESS) {
          for (int frame = 0; frame < FRAMES; frame++) {
            boolean matches = true;
            for (int quadrant = 0; quadrant < 4; quadrant++) {
              int pixel = bitmap.getPixel(WIDTH * ((quadrant & 1) == 0 ? 1 : 3) / 4,
                  HEIGHT * (quadrant < 2 ? 1 : 3) / 4);
              int[] expected = rgb(frame, quadrant);
              matches &= Math.abs(Color.red(pixel) - expected[0]) <= 12
                  && Math.abs(Color.green(pixel) - expected[1]) <= 12
                  && Math.abs(Color.blue(pixel) - expected[2]) <= 12;
            }
            if (matches) return;
          }
        }
      } finally { bitmap.recycle(); }
      SystemClock.sleep(30);
    }
    throw new AssertionError("AV1 SurfaceView must display all four authored color quadrants");
  }

  private static byte[] asset(String name) throws Exception {
    try (InputStream input = InstrumentationRegistry.getInstrumentation().getContext().getAssets().open("av1/" + name);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
      byte[] block = new byte[4096];
      int count;
      while ((count = input.read(block)) != -1) {
        assertTrue("Fixture size must stay bounded", bytes.size() + count <= 64 * 1024);
        bytes.write(block, 0, count);
      }
      return bytes.toByteArray();
    }
  }

  private static Clip clip(String name, int bits) throws Exception {
    byte[] bytes = asset(name);
    String expected;
    switch (name) {
      case "av1-sdr8.ivf": expected = "7d10d5524fa4d89ea544bdca2ff7b4dfdce4051e8768aaa808cf9a6741f86360"; break;
      case "av1-sdr10.ivf": expected = "3e370b94c9949dd460c6450f92fe419bf68dd58aa75d825d2b8e15e918c0effe"; break;
      case "av1-pq10.ivf": expected = "91fc7b28eb8ddd0d6bd906199a0e984cf8c68d97bc1a5faaab8883eb4c1ec473"; break;
      case "av1-hlg10.ivf": expected = "e2fbfbc035d85ce5e1c3035a1620c004369d9a6d29634b2625b9d913e3d9b06f"; break;
      case "av1-professional12.ivf": expected = "a8a14da7cda726241c1b9ac0d46219eff09971f0fe38e8113d8b8a8194920e5d"; break;
      case "av1-high444.ivf": expected = "f3642211bc36381ce4dea637d75f5705d87b911248a68f3c2ea166953a141dc9"; break;
      case "av1-ycgco10.ivf": expected = "a912fe90ac2ecb828ee1eaa81b67e479c0f5c2e102f83e33591654653971b7ae"; break;
      default: throw new AssertionError("Unexpected AV1 fixture name " + name);
    }
    StringBuilder hash = new StringBuilder();
    for (byte value : MessageDigest.getInstance("SHA-256").digest(bytes)) {
      hash.append(Character.forDigit((value & 0xff) >>> 4, 16));
      hash.append(Character.forDigit(value & 15, 16));
    }
    assertEquals("AV1 fixture must match its authored/pinned source", expected, hash.toString());
    ByteBuffer data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
    assertEquals(0x46494b44, data.getInt()); // DKIF
    assertEquals(0, data.getShort());
    assertEquals(32, data.getShort());
    assertEquals(0x31305641, data.getInt()); // AV01
    assertEquals(WIDTH, data.getShort());
    assertEquals(HEIGHT, data.getShort());
    assertEquals(24, data.getInt());
    assertEquals(1, data.getInt());
    assertEquals(FRAMES, data.getInt());
    data.getInt(); // Reserved.
    List<byte[]> packets = new ArrayList<>();
    while (data.hasRemaining()) {
      assertTrue("IVF frame header must be complete", data.remaining() >= 12);
      int size = data.getInt();
      long timestamp = data.getLong();
      assertTrue(size > 0 && size <= data.remaining());
      assertEquals(packets.size(), timestamp);
      assertEquals(EXPECTED_PTS.get(packets.size()).longValue(), timestamp * 1_000_000 / 24);
      byte[] packet = new byte[size];
      data.get(packet);
      packets.add(packet);
    }
    assertEquals(FRAMES, packets.size());
    return new Clip(bits, packets);
  }

  private static final class Clip {
    final int bits;
    final List<byte[]> packets;
    Clip(int bits, List<byte[]> packets) { this.bits = bits; this.packets = packets; }
    Format format() {
      return new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_AV1)
          .setCodecs(bits == 8 ? "av01.0.00M.08" : "av01.0.00M.10")
          .setWidth(WIDTH).setHeight(HEIGHT).setFrameRate(24).build();
    }
  }
}
