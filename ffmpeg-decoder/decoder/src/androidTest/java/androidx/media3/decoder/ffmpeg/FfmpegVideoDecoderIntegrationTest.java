/* Copyright 2026 Novum contributors. Licensed under the Apache License, Version 2.0. */
package androidx.media3.decoder.ffmpeg;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.content.Context;
import android.media.Image;
import android.media.ImageReader;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.net.Uri;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Bundle;
import android.os.Looper;
import android.os.SystemClock;
import android.view.PixelCopy;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.decoder.DecoderInputBuffer;
import androidx.media3.decoder.VideoDecoderOutputBuffer;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.Renderer;
import androidx.media3.exoplayer.analytics.AnalyticsListener;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.File;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Real Android encoder -> packet buffers -> FFmpeg JNI -> CPU-readable RGBA Surface. */
@UnstableApi
@RunWith(AndroidJUnit4.class)
public final class FfmpegVideoDecoderIntegrationTest {
  private static final int WIDTH = 64;
  private static final int HEIGHT = 64;
  private static final int FRAME_COUNT = 8;
  private static final int FRAME_RATE = 24;
  private static final long TIMEOUT_MS = 20_000;

  @Test(timeout = 60_000)
  public void realH264DecodesEveryFrameDrainsEosAndReplaysAfterFlush() throws Exception {
    EncodedVideo video = encodeClip();
    assertTrue("ffmpegJNI must load for the device ABI", FfmpegLibrary.isAvailable());
    assertTrue("The native build must include H.264", FfmpegLibrary.supportsFormat(MimeTypes.VIDEO_H264));
    FfmpegVideoDecoder decoder = new FfmpegVideoDecoder(video.format);
    try {
      decoder.setOutputMode(C.VIDEO_OUTPUT_MODE_SURFACE_YUV);
      List<Long> first = decodeToEos(decoder, video);
      assertEquals(FRAME_COUNT, first.size());
      assertEquals(video.presentationTimes(), first);

      // This is a genuine native avcodec_flush_buffers after draining AVERROR_EOF.
      decoder.flush();
      List<Long> replay = decodeToEos(decoder, video);
      assertEquals("Seeking/replaying must not lose delayed frames or retain old output", first, replay);
    } finally {
      decoder.release();
    }
  }

  @Test(timeout = 60_000)
  public void realH264ConvertsEveryRgbaAndYuvFrameAndReplaysAfterFlush() throws Exception {
    EncodedVideo video = encodeClip();
    FfmpegVideoDecoder decoder = new FfmpegVideoDecoder(video.format);
    ImageReader reader = ImageReader.newInstance(WIDTH, HEIGHT, PixelFormat.RGBA_8888, 2);
    try {
      decoder.setOutputMode(C.VIDEO_OUTPUT_MODE_SURFACE_YUV);
      List<Long> rgba = decodeToEos(decoder, video, output -> {
        FfmpegVideoDecoder.render(output, reader.getSurface());
        assertGreenRgba(reader);
      });
      assertEquals(video.presentationTimes(), rgba);
      decoder.flush();
      decoder.setOutputMode(C.VIDEO_OUTPUT_MODE_YUV);
      List<Long> yuv = decodeToEos(decoder, video, output -> {
        assertEquals(C.VIDEO_OUTPUT_MODE_YUV, output.mode);
        assertNotNull(output.yuvPlanes);
        assertNotNull(output.yuvStrides);
        int y = output.yuvPlanes[0].get((HEIGHT / 2) * output.yuvStrides[0] + WIDTH / 2) & 0xff;
        int u = output.yuvPlanes[1].get((HEIGHT / 4) * output.yuvStrides[1] + WIDTH / 4) & 0xff;
        int v = output.yuvPlanes[2].get((HEIGHT / 4) * output.yuvStrides[2] + WIDTH / 4) & 0xff;
        assertEquals("Decoded luma must match the encoded fixture", 146, y, 8);
        assertEquals("Decoded U must match the encoded fixture", 54, u, 8);
        assertEquals("Decoded V must match the encoded fixture", 34, v, 8);
      });
      assertEquals(rgba, yuv);
      assertEquals(FRAME_COUNT, yuv.size());
    } finally {
      decoder.release();
      reader.close();
    }
  }

  @Test(timeout = 60_000)
  public void heldFramesKeepUsedCacheAliveAcrossFlushAndCodecRelease() throws Exception {
    EncodedVideo video = encodeClip();
    assertTrue("This test requires the real native library", FfmpegLibrary.isAvailable());
    FfmpegVideoDecoder decoder = new FfmpegVideoDecoder(video.format);
    VideoDecoderOutputBuffer held = null;
    VideoDecoderOutputBuffer afterSeek = null;
    ImageReader reader = ImageReader.newInstance(WIDTH, HEIGHT, PixelFormat.RGBA_8888, 2);
    try {
      decoder.setOutputMode(C.VIDEO_OUTPUT_MODE_SURFACE_YUV);
      held = decodeFirstFrame(decoder, video);
      assertEquals(WIDTH, held.width);
      assertEquals(HEIGHT, held.height);
      assertTrue("JNI must attach a separately owned AVFrame", held.decoderPrivate != 0);
      // Populate the conversion cache before flush/release, then keep its frame owner.
      FfmpegVideoDecoder.render(held, reader.getSurface());
      assertGreenRgba(reader);

      decoder.flush();
      // Receiving a fresh frame proves the worker completed the asynchronous native flush.
      afterSeek = decodeFirstFrame(decoder, video);
      FfmpegVideoDecoder.render(afterSeek, reader.getSurface());
      assertGreenRgba(reader);
      // The renderer may still hold an output frame while the worker/context is retired.
      decoder.release();
      FfmpegVideoDecoder.render(held, reader.getSurface());
      assertGreenRgba(reader);
      held.release();
      assertEquals("Output release must retire its AVFrame handle", 0L, held.decoderPrivate);
      held = null;
      // The other frame must still own the cache after both codec and first frame retire.
      FfmpegVideoDecoder.render(afterSeek, reader.getSurface());
      assertGreenRgba(reader);
      afterSeek.release();
      assertEquals(0L, afterSeek.decoderPrivate);
      afterSeek = null;
    } finally {
      if (held != null) held.release();
      if (afterSeek != null) afterSeek.release();
      decoder.release();
      reader.close();
    }
  }

  @Test(timeout = 60_000)
  public void realFramesUseGpuAcrossFlushAndReleaseThenKeepCpuFallbackOnSameSurface() throws Exception {
    EncodedVideo video = encodeClip();
    FfmpegVideoDecoder decoder = new FfmpegVideoDecoder(video.format);
    FfmpegVideoSurface output = new FfmpegVideoSurface();
    ImageReader first = ImageReader.newInstance(WIDTH, HEIGHT, PixelFormat.RGBA_8888, 2);
    ImageReader replacement = ImageReader.newInstance(WIDTH, HEIGHT, PixelFormat.RGBA_8888, 2);
    VideoDecoderOutputBuffer held = null;
    VideoDecoderOutputBuffer afterSeek = null;
    try {
      decoder.setOutputMode(C.VIDEO_OUTPUT_MODE_SURFACE_YUV);
      held = decodeFirstFrame(decoder, video);
      assertEquals("This must exercise the real EGL producer, not CPU fallback",
          FfmpegVideoSurface.OUTPUT_EGL_YUV, output.render(held, first.getSurface()));
      assertGreenRgba(first);
      decoder.flush();
      afterSeek = decodeFirstFrame(decoder, video);
      assertEquals(FfmpegVideoSurface.OUTPUT_EGL_YUV, output.render(afterSeek, first.getSurface()));
      assertGreenRgba(first);
      decoder.release();
      assertEquals("GPU uploads own no codec pointers", FfmpegVideoSurface.OUTPUT_EGL_YUV,
          output.render(held, first.getSurface()));
      assertGreenRgba(first);

      // Disconnect EGL, then deliberately connect the retained CPU producer to the same window.
      // A following EGL connect must fail safely and keep producing real CPU images thereafter.
      output.setOutput(null);
      FfmpegVideoDecoder.render(held, first.getSurface());
      assertGreenRgba(first);
      for (int frame = 0; frame < 3; frame++) {
        assertEquals("An already CPU-connected window must latch the RGBA fallback",
            FfmpegVideoSurface.OUTPUT_RGBA, output.render(afterSeek, first.getSurface()));
        assertGreenRgba(first);
      }
      assertEquals("A replacement Surface can use EGL again", FfmpegVideoSurface.OUTPUT_EGL_YUV,
          output.render(afterSeek, replacement.getSurface()));
      assertGreenRgba(replacement);
    } finally {
      output.release();
      if (held != null) held.release();
      if (afterSeek != null) afterSeek.release();
      decoder.release();
      first.close();
      replacement.close();
    }
  }

  @Test(timeout = 60_000)
  public void reflectedFfmpegRendererPlaysMuxedMp4ThroughExoPlayerClockToEnded() throws Exception {
    EncodedVideo video = encodeClip();
    Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
    File clip = File.createTempFile("novum-ffmpeg-renderer-", ".mp4", context.getCacheDir());
    HandlerThread imageThread = new HandlerThread("FfmpegIntegrationImages");
    ImageReader reader = null;
    AtomicReference<ExoPlayer> player = new AtomicReference<>();
    AtomicReference<PlaybackException> playbackError = new AtomicReference<>();
    AtomicReference<Throwable> imageError = new AtomicReference<>();
    AtomicReference<String> decoderName = new AtomicReference<>();
    AtomicReference<String> rendererName = new AtomicReference<>();
    AtomicBoolean renderedFirstFrame = new AtomicBoolean();
    AtomicBoolean ended = new AtomicBoolean();
    CountDownLatch terminal = new CountDownLatch(1);
    CountDownLatch visibleImage = new CountDownLatch(1);
    try {
      muxMp4(video, clip);
      reader = ImageReader.newInstance(WIDTH, HEIGHT, PixelFormat.RGBA_8888, 3);
      final ImageReader sink = reader;
      imageThread.start();
      // The software renderer locks/posts its Surface synchronously. Always drain its
      // consumer on another thread so ExoPlayer's playback looper cannot back up.
      sink.setOnImageAvailableListener(source -> {
        Image image = null;
        try {
          image = source.acquireLatestImage();
          if (image != null) {
            Image.Plane plane = image.getPlanes()[0];
            ByteBuffer pixels = plane.getBuffer();
            int center = (image.getHeight() / 2) * plane.getRowStride()
                + (image.getWidth() / 2) * plane.getPixelStride();
            int red = pixels.get(center) & 0xff;
            int green = pixels.get(center + 1) & 0xff;
            int blue = pixels.get(center + 2) & 0xff;
            if (Math.max(red, Math.max(green, blue)) > 32) visibleImage.countDown();
          }
        } catch (Throwable failure) {
          imageError.compareAndSet(null, failure);
          terminal.countDown();
        } finally {
          if (image != null) image.close();
        }
      }, new Handler(imageThread.getLooper()));

      InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
        DefaultRenderersFactory factory = new DefaultRenderersFactory(context)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER);
        // No renderer injection: discovery must use DefaultRenderersFactory reflection.
        ExoPlayer actual = new ExoPlayer.Builder(context, factory).build();
        player.set(actual);
        actual.setTrackSelectionParameters(actual.getTrackSelectionParameters().buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true).build());
        actual.addAnalyticsListener(new AnalyticsListener() {
          @Override public void onVideoDecoderInitialized(EventTime eventTime, String name,
              long initializedTimestampMs, long initializationDurationMs) {
            decoderName.set(name);
            for (int index = 0; index < actual.getRendererCount(); index++) {
              Renderer candidate = actual.getRenderer(index);
              if (candidate.getTrackType() == C.TRACK_TYPE_VIDEO
                  && candidate.getState() != Renderer.STATE_DISABLED) {
                rendererName.set(candidate.getName());
              }
            }
          }
        });
        actual.addListener(new Player.Listener() {
          @Override public void onRenderedFirstFrame() { renderedFirstFrame.set(true); }
          @Override public void onPlaybackStateChanged(int state) {
            if (state == Player.STATE_ENDED) { ended.set(true); terminal.countDown(); }
          }
          @Override public void onPlayerError(PlaybackException error) {
            playbackError.set(error);
            terminal.countDown();
          }
        });
        actual.setVideoSurface(sink.getSurface());
        actual.setMediaItem(MediaItem.fromUri(Uri.fromFile(clip)));
        actual.prepare();
        actual.play();
      });

      assertTrue("ExoPlayer did not reach a terminal state; decoder=" + decoderName.get(),
          terminal.await(TIMEOUT_MS, TimeUnit.MILLISECONDS));
      assertNull("ImageReader consumer failed", imageError.get());
      assertNull("The actual ExoPlayer path must not report a playback error", playbackError.get());
      assertEquals("NovumFfmpegVideoRenderer", rendererName.get());
      assertNotNull("Expected an actual video decoder initialization event", decoderName.get());
      assertTrue("DefaultRenderersFactory must select the FFmpeg extension", decoderName.get().startsWith("ffmpeg-"));
      assertTrue("ExoPlayer must report its first rendered video frame", renderedFirstFrame.get());
      assertTrue("The complete MP4 must reach STATE_ENDED", ended.get());
      assertTrue("The renderer must post a non-black image", visibleImage.await(5, TimeUnit.SECONDS));
    } finally {
      try {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
          ExoPlayer actual = player.getAndSet(null);
          if (actual != null) actual.release();
        });
      } finally {
        try {
          if (reader != null) reader.setOnImageAvailableListener(null, null);
          imageThread.quitSafely();
          imageThread.join(5_000);
        } finally {
          if (reader != null) reader.close();
          // This is an isolated cache file owned only by this test invocation.
          if (clip.exists()) assertTrue("Temporary MP4 must be removed", clip.delete());
        }
      }
      assertFalse("ImageReader handler thread must terminate", imageThread.isAlive());
    }
  }

  @Test(timeout = 90_000)
  public void reflectedFfmpegRendererSurvivesRealSurfaceViewDestructionAndSeek() throws Exception {
    EncodedVideo video = encodeClip();
    Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
    File clip = File.createTempFile("novum-ffmpeg-surface-view-", ".mp4", context.getCacheDir());
    ActivityScenario<SurfacePlaybackActivity> scenario = null;
    AtomicReference<PlaybackException> playbackError = new AtomicReference<>();
    AtomicReference<String> decoderName = new AtomicReference<>();
    AtomicReference<String> rendererName = new AtomicReference<>();
    AtomicInteger renderedFirstFrames = new AtomicInteger();
    try {
      muxMp4(video, clip);
      scenario = ActivityScenario.launch(SurfacePlaybackActivity.class);
      scenario.onActivity(activity -> {
        DefaultRenderersFactory factory = new DefaultRenderersFactory(activity)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER);
        ExoPlayer actual = new ExoPlayer.Builder(activity, factory).build();
        activity.player = actual;
        actual.setTrackSelectionParameters(actual.getTrackSelectionParameters().buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true).build());
        actual.addAnalyticsListener(new AnalyticsListener() {
          @Override public void onVideoDecoderInitialized(EventTime eventTime, String name,
              long initializedTimestampMs, long initializationDurationMs) {
            decoderName.set(name);
            for (int index = 0; index < actual.getRendererCount(); index++) {
              Renderer candidate = actual.getRenderer(index);
              if (candidate.getTrackType() == C.TRACK_TYPE_VIDEO
                  && candidate.getState() != Renderer.STATE_DISABLED) {
                rendererName.set(candidate.getName());
              }
            }
          }
        });
        actual.addListener(new Player.Listener() {
          @Override public void onRenderedFirstFrame() { renderedFirstFrames.incrementAndGet(); }
          @Override public void onPlayerError(PlaybackException error) { playbackError.set(error); }
        });
        // Keep the locally encoded 8-frame fixture running while lifecycle assertions execute.
        actual.setRepeatMode(Player.REPEAT_MODE_ONE);
        // The real SurfaceHolder callbacks drive Media3 output removal/replacement; no fake holder.
        actual.setVideoSurfaceView(activity.video);
        actual.setMediaItem(MediaItem.fromUri(Uri.fromFile(clip)));
        actual.prepare();
        actual.play();
      });

      awaitSurfaceCondition(scenario, activity -> activity.creations.get() > 0
          && activity.video.getHolder().getSurface().isValid(), "Initial SurfaceView creation");
      awaitGreenSurface(scenario, playbackError);
      assertEquals("NovumFfmpegVideoRenderer", rendererName.get());
      assertNotNull("Expected actual FFmpeg decoder initialization", decoderName.get());
      assertTrue("Reflection must discover and choose the FFmpeg renderer",
          decoderName.get().startsWith("ffmpeg-"));
      assertTrue("The player must report an initial rendered frame", renderedFirstFrames.get() > 0);
      awaitSurfaceCondition(scenario, activity -> activity.player != null
          && activity.player.isPlaying() && activity.player.getCurrentPosition() > 0,
          "The real ExoPlayer clock must advance before Surface destruction");

      AtomicInteger creationsBefore = new AtomicInteger();
      AtomicInteger destructionsBefore = new AtomicInteger();
      int firstFramesBefore = renderedFirstFrames.get();
      scenario.onActivity(activity -> {
        creationsBefore.set(activity.creations.get());
        destructionsBefore.set(activity.destructions.get());
        activity.player.pause();
        activity.video.setVisibility(View.INVISIBLE);
      });
      awaitSurfaceCondition(scenario, activity -> activity.destructions.get() > destructionsBefore.get()
          && !activity.video.getHolder().getSurface().isValid(),
          "INVISIBLE must actually destroy the SurfaceView producer");
      scenario.onActivity(activity -> activity.video.setVisibility(View.VISIBLE));
      awaitSurfaceCondition(scenario, activity -> activity.creations.get() > creationsBefore.get()
          && activity.video.getHolder().getSurface().isValid(),
          "VISIBLE must create a new SurfaceView producer");
      scenario.onActivity(activity -> {
        assertNull("Surface recreation must not raise a playback error", activity.player.getPlayerError());
        activity.player.seekTo(0);
        activity.player.play();
      });
      awaitGreenSurface(scenario, playbackError);
      awaitSurfaceCondition(scenario, activity -> renderedFirstFrames.get() > firstFramesBefore
          && activity.player != null && activity.player.isPlaying()
          && activity.player.getCurrentPosition() > 0,
          "The recreated Surface must render a new first frame and advance after seek");
      assertNull("Actual FFmpeg playback must survive Surface recreation", playbackError.get());
      scenario.onActivity(activity -> {
        assertNull(activity.player.getPlayerError());
        activity.releasePlayer();
        assertNull("Explicit release must clear the Activity's player owner", activity.player);
      });
    } finally {
      try {
        if (scenario != null) {
          scenario.onActivity(SurfacePlaybackActivity::releasePlayer);
          scenario.close();
        }
      } finally {
        if (clip.exists()) assertTrue("Remove the generated SurfaceView MP4", clip.delete());
      }
    }
  }

  private static void awaitSurfaceCondition(ActivityScenario<SurfacePlaybackActivity> scenario,
      Predicate<SurfacePlaybackActivity> condition, String message) {
    long deadline = SystemClock.elapsedRealtime() + 10_000;
    AtomicBoolean satisfied = new AtomicBoolean();
    while (SystemClock.elapsedRealtime() < deadline) {
      scenario.onActivity(activity -> {
        if (activity.player != null && activity.player.getPlayerError() != null) {
          throw new AssertionError(message + ": player failed", activity.player.getPlayerError());
        }
        satisfied.set(condition.test(activity));
      });
      if (satisfied.get()) return;
      SystemClock.sleep(20);
    }
    throw new AssertionError(message);
  }

  private static void awaitGreenSurface(ActivityScenario<SurfacePlaybackActivity> scenario,
      AtomicReference<PlaybackException> playbackError) throws Exception {
    long deadline = SystemClock.elapsedRealtime() + 12_000;
    int lastResult = -1;
    int lastPixel = Color.BLACK;
    Handler mainHandler = new Handler(Looper.getMainLooper());
    while (SystemClock.elapsedRealtime() < deadline) {
      assertNull("Actual SurfaceView playback failed", playbackError.get());
      Bitmap bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888);
      CountDownLatch copied = new CountDownLatch(1);
      AtomicInteger result = new AtomicInteger(-1);
      try {
        scenario.onActivity(activity -> {
          if (activity.video.getHolder().getSurface().isValid()
              && activity.video.getWidth() > 0 && activity.video.getHeight() > 0) {
            PixelCopy.request(activity.video, bitmap, code -> {
              result.set(code);
              copied.countDown();
            }, mainHandler);
          } else copied.countDown();
        });
        assertTrue("SurfaceView PixelCopy callback must finish", copied.await(3, TimeUnit.SECONDS));
        lastResult = result.get();
        if (lastResult == PixelCopy.SUCCESS) {
          lastPixel = bitmap.getPixel(32, 32);
          if (Color.red(lastPixel) < 40 && Color.green(lastPixel) > 210 && Color.blue(lastPixel) < 40) return;
        }
      } finally { bitmap.recycle(); }
      SystemClock.sleep(30);
    }
    throw new AssertionError("FFmpeg must show green video on a real SurfaceView; PixelCopy="
        + lastResult + " RGB=" + Color.red(lastPixel) + "," + Color.green(lastPixel) + "," + Color.blue(lastPixel));
  }

  /** Test-only host; SurfaceView owns all Surface lifecycle events seen by ExoPlayer. */
  public static final class SurfacePlaybackActivity extends Activity {
    SurfaceView video;
    ExoPlayer player;
    final AtomicInteger creations = new AtomicInteger();
    final AtomicInteger destructions = new AtomicInteger();

    @Override public void onCreate(Bundle state) {
      super.onCreate(state);
      getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
      video = new SurfaceView(this);
      video.getHolder().addCallback(new SurfaceHolder.Callback() {
        @Override public void surfaceCreated(SurfaceHolder holder) { creations.incrementAndGet(); }
        @Override public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {}
        @Override public void surfaceDestroyed(SurfaceHolder holder) { destructions.incrementAndGet(); }
      });
      FrameLayout root = new FrameLayout(this);
      root.addView(video, new FrameLayout.LayoutParams(
          FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
      setContentView(root);
    }

    void releasePlayer() {
      ExoPlayer retired = player;
      player = null;
      if (retired != null) retired.release();
    }

    @Override public void onDestroy() {
      releasePlayer();
      super.onDestroy();
    }
  }

  private static void muxMp4(EncodedVideo video, File destination) throws Exception {
    MediaMuxer muxer = new MediaMuxer(destination.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
    boolean started = false;
    try {
      MediaFormat format = MediaFormat.createVideoFormat(MimeTypes.VIDEO_H264, WIDTH, HEIGHT);
      format.setInteger(MediaFormat.KEY_FRAME_RATE, FRAME_RATE);
      for (int index = 0; index < video.format.initializationData.size(); index++) {
        format.setByteBuffer("csd-" + index, ByteBuffer.wrap(video.format.initializationData.get(index)));
      }
      int track = muxer.addTrack(format);
      muxer.start();
      started = true;
      for (Packet packet : video.packets) {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        info.set(0, packet.data.length, packet.pts, packet.key ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0);
        muxer.writeSampleData(track, ByteBuffer.wrap(packet.data), info);
      }
    } finally {
      try {
        if (started) muxer.stop();
      } finally {
        muxer.release();
      }
    }
  }

  private static List<Long> decodeToEos(FfmpegVideoDecoder decoder, EncodedVideo video) throws Exception {
    return decodeToEos(decoder, video, output -> {});
  }

  private interface OutputCheck { void verify(VideoDecoderOutputBuffer output) throws Exception; }

  private static List<Long> decodeToEos(FfmpegVideoDecoder decoder, EncodedVideo video,
      OutputCheck check) throws Exception {
    List<Long> pts = new ArrayList<>();
    int nextPacket = 0;
    long deadline = SystemClock.elapsedRealtime() + TIMEOUT_MS;
    while (SystemClock.elapsedRealtime() < deadline) {
      if (nextPacket <= video.packets.size() && queueNext(decoder, video, nextPacket)) nextPacket++;
      VideoDecoderOutputBuffer output;
      while ((output = decoder.dequeueOutputBuffer()) != null) {
        try {
          if (output.isEndOfStream()) {
            assertEquals("EOS can only follow the queued EOS packet", video.packets.size() + 1, nextPacket);
            return pts;
          }
          pts.add(output.timeUs);
          assertTrue(output.decoderPrivate != 0);
          check.verify(output);
        } finally {
          output.release();
        }
      }
      SystemClock.sleep(1);
    }
    throw new AssertionError("Native decoder did not drain EOS; sent=" + nextPacket + " decoded=" + pts.size());
  }

  private static VideoDecoderOutputBuffer decodeFirstFrame(FfmpegVideoDecoder decoder, EncodedVideo video) throws Exception {
    int nextPacket = 0;
    long deadline = SystemClock.elapsedRealtime() + TIMEOUT_MS;
    while (SystemClock.elapsedRealtime() < deadline) {
      if (nextPacket <= video.packets.size() && queueNext(decoder, video, nextPacket)) nextPacket++;
      VideoDecoderOutputBuffer output = decoder.dequeueOutputBuffer();
      if (output != null) {
        if (output.isEndOfStream()) {
          output.release();
          throw new AssertionError("EOS arrived without a decoded frame");
        }
        return output;
      }
      SystemClock.sleep(1);
    }
    throw new AssertionError("Native decoder did not produce its first frame");
  }

  private static boolean queueNext(FfmpegVideoDecoder decoder, EncodedVideo video, int index) throws Exception {
    DecoderInputBuffer input = decoder.dequeueInputBuffer();
    if (input == null) return false;
    if (index == video.packets.size()) {
      input.addFlag(C.BUFFER_FLAG_END_OF_STREAM);
    } else {
      Packet packet = video.packets.get(index);
      input.ensureSpaceForWrite(packet.data.length);
      assertNotNull(input.data);
      input.data.put(packet.data);
      input.timeUs = packet.pts;
      if (packet.key) input.addFlag(C.BUFFER_FLAG_KEY_FRAME);
      input.flip();
    }
    decoder.queueInputBuffer(input);
    return true;
  }

  /** Generate test media locally on the device; no network or downloaded fixture is involved. */
  private static EncodedVideo encodeClip() throws Exception {
    MediaCodec encoder = MediaCodec.createEncoderByType(MimeTypes.VIDEO_H264);
    boolean started = false;
    List<byte[]> initializationData = new ArrayList<>();
    List<Packet> packets = new ArrayList<>();
    try {
      MediaFormat format = MediaFormat.createVideoFormat(MimeTypes.VIDEO_H264, WIDTH, HEIGHT);
      format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
      format.setInteger(MediaFormat.KEY_BIT_RATE, 128_000);
      format.setInteger(MediaFormat.KEY_FRAME_RATE, FRAME_RATE);
      format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
      encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
      encoder.start();
      started = true;
      int framesQueued = 0;
      boolean eosQueued = false;
      boolean eosReceived = false;
      MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
      long deadline = SystemClock.elapsedRealtime() + TIMEOUT_MS;
      while (!eosReceived && SystemClock.elapsedRealtime() < deadline) {
        if (!eosQueued) {
          int input = encoder.dequeueInputBuffer(1_000);
          if (input >= 0) {
            long pts = framesQueued * 1_000_000L / FRAME_RATE;
            if (framesQueued == FRAME_COUNT) {
              encoder.queueInputBuffer(input, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
              eosQueued = true;
            } else {
              Image image = encoder.getInputImage(input);
              assertNotNull("The Android AVC encoder must expose its flexible YUV input planes", image);
              try {
                fillPlane(image.getPlanes()[0], WIDTH, HEIGHT, (byte) 146);
                fillPlane(image.getPlanes()[1], WIDTH / 2, HEIGHT / 2, (byte) 54);
                fillPlane(image.getPlanes()[2], WIDTH / 2, HEIGHT / 2, (byte) 34);
              } finally {
                image.close();
              }
              encoder.queueInputBuffer(input, 0, WIDTH * HEIGHT * 3 / 2, pts, 0);
              framesQueued++;
            }
          }
        }
        int output = encoder.dequeueOutputBuffer(info, 1_000);
        if (output == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
          MediaFormat encodedFormat = encoder.getOutputFormat();
          initializationData.clear();
          for (int part = 0; encodedFormat.containsKey("csd-" + part); part++) {
            ByteBuffer data = encodedFormat.getByteBuffer("csd-" + part);
            assertNotNull(data);
            initializationData.add(copy(data.duplicate()));
          }
        } else if (output >= 0) {
          try {
            if (info.size > 0 && (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
              ByteBuffer data = encoder.getOutputBuffer(output);
              assertNotNull(data);
              data.position(info.offset);
              data.limit(info.offset + info.size);
              packets.add(new Packet(copy(data), info.presentationTimeUs,
                  (info.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0));
            }
            eosReceived = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
          } finally {
            encoder.releaseOutputBuffer(output, false);
          }
        }
      }
      assertTrue("Local AVC encoder did not finish its clip", eosReceived);
      assertEquals(FRAME_COUNT, packets.size());
      assertFalse("AVC codec configuration must be present", initializationData.isEmpty());
      return new EncodedVideo(new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264)
          .setWidth(WIDTH).setHeight(HEIGHT).setFrameRate(FRAME_RATE)
          .setInitializationData(initializationData).build(), packets);
    } finally {
      try {
        if (started) encoder.stop();
      } finally {
        encoder.release();
      }
    }
  }

  private static void fillPlane(Image.Plane plane, int width, int height, byte value) {
    ByteBuffer buffer = plane.getBuffer();
    for (int y = 0; y < height; y++) {
      for (int x = 0; x < width; x++) buffer.put(y * plane.getRowStride() + x * plane.getPixelStride(), value);
    }
  }

  private static byte[] copy(ByteBuffer buffer) {
    byte[] data = new byte[buffer.remaining()];
    buffer.get(data);
    return data;
  }

  private static Image awaitImage(ImageReader reader) {
    long deadline = SystemClock.elapsedRealtime() + 5_000;
    while (SystemClock.elapsedRealtime() < deadline) {
      Image image = reader.acquireLatestImage();
      if (image != null) return image;
      SystemClock.sleep(10);
    }
    throw new AssertionError("Native surface renderer did not post an RGBA image");
  }

  private static void assertGreenRgba(ImageReader reader) {
    Image image = awaitImage(reader);
    try {
      assertEquals(PixelFormat.RGBA_8888, image.getFormat());
      Image.Plane plane = image.getPlanes()[0];
      ByteBuffer pixels = plane.getBuffer();
      int center = (image.getHeight() / 2) * plane.getRowStride()
          + (image.getWidth() / 2) * plane.getPixelStride();
      int red = pixels.get(center) & 0xff;
      int green = pixels.get(center + 1) & 0xff;
      int blue = pixels.get(center + 2) & 0xff;
      assertTrue("Fixture must render green, got RGB=" + red + "," + green + "," + blue,
          red < 40 && green > 210 && blue < 40);
    } finally {
      image.close();
    }
  }

  private static final class Packet {
    final byte[] data;
    final long pts;
    final boolean key;
    Packet(byte[] data, long pts, boolean key) { this.data = data; this.pts = pts; this.key = key; }
  }

  private static final class EncodedVideo {
    final Format format;
    final List<Packet> packets;
    EncodedVideo(Format format, List<Packet> packets) { this.format = format; this.packets = packets; }
    List<Long> presentationTimes() {
      List<Long> times = new ArrayList<>();
      for (Packet packet : packets) times.add(packet.pts);
      Collections.sort(times);
      return times;
    }
  }
}
