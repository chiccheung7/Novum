/* Copyright 2026 Novum contributors. Licensed under the Apache License, Version 2.0. */
package androidx.media3.decoder.ffmpeg;

import static org.junit.Assert.*;

import android.graphics.SurfaceTexture;
import android.view.Surface;
import androidx.media3.decoder.VideoDecoderOutputBuffer;
import androidx.media3.exoplayer.Renderer;
import androidx.media3.exoplayer.video.VideoDecoderOutputBufferRenderer;
import androidx.media3.exoplayer.video.DecoderVideoRenderer;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/** Producer ownership contracts; EGL pixel correctness is covered by real device tests. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public final class FfmpegVideoSurfaceTest {
  private final List<TestSurface> surfaces = new ArrayList<>();

  @After public void closeSurfaces() {
    for (TestSurface surface : surfaces) {
      surface.release();
      surface.texture.release();
    }
  }

  @Test public void framesAndDecoderChangesReuseOneProducerUntilTheOutputChanges() throws Exception {
    FakeOutput nativeOutput = new FakeOutput();
    FfmpegVideoSurface output = new FfmpegVideoSurface(nativeOutput);
    Surface surface = surface();
    try {
      // These independent AVFrame handles may come from different codec generations.
      for (long frame : new long[]{11, 17, 42, 67}) {
        assertEquals(FfmpegVideoSurface.OUTPUT_EGL_YUV, output.render(frame(frame), surface));
      }
      output.setOutput(surface);
      assertEquals(Arrays.asList("create:101", "render:101:11", "render:101:17",
          "render:101:42", "render:101:67"), nativeOutput.events);
    } finally { output.release(); }
    assertTrue(nativeOutput.live.isEmpty());
    assertEquals("release:101", nativeOutput.events.get(5));
  }

  @Test public void replacingOrRemovingOutputRetiresProducerBeforeAnyNewFrame() throws Exception {
    FakeOutput nativeOutput = new FakeOutput();
    FfmpegVideoSurface output = new FfmpegVideoSurface(nativeOutput);
    Surface first = surface(), second = surface();
    output.render(frame(11), first);
    output.setOutput(second);
    assertEquals(Arrays.asList("create:101", "render:101:11", "release:101"), nativeOutput.events);
    assertTrue(nativeOutput.live.isEmpty());
    output.render(frame(12), second);
    output.setOutput(null);
    assertEquals("release:102", nativeOutput.events.get(5));
    output.release();
    output.release();
    assertEquals(6, nativeOutput.events.size());
  }

  @Test public void failedAllocationUsesCpuWithoutRetryingOnEveryFrame() throws Exception {
    FakeOutput nativeOutput = new FakeOutput();
    nativeOutput.failCreation = true;
    FfmpegVideoSurface output = new FfmpegVideoSurface(nativeOutput);
    Surface first = surface(), second = surface();
    assertEquals(FfmpegVideoSurface.OUTPUT_RGBA, output.render(frame(11), first));
    assertEquals(FfmpegVideoSurface.OUTPUT_RGBA, output.render(frame(12), first));
    output.setOutput(first);
    assertEquals(FfmpegVideoSurface.OUTPUT_RGBA, output.render(frame(13), first));
    assertEquals(Arrays.asList("create:0", "cpu:11", "cpu:12", "cpu:13"), nativeOutput.events);
    nativeOutput.failCreation = false;
    assertEquals(FfmpegVideoSurface.OUTPUT_EGL_YUV, output.render(frame(14), second));
    output.release();
    assertTrue(nativeOutput.live.isEmpty());
  }

  @Test public void nativeCpuFallbackKeepsTheSameSurfaceProducer() throws Exception {
    FakeOutput nativeOutput = new FakeOutput();
    nativeOutput.mode = FfmpegVideoSurface.OUTPUT_RGBA;
    FfmpegVideoSurface output = new FfmpegVideoSurface(nativeOutput);
    Surface surface = surface();
    try {
      assertEquals(FfmpegVideoSurface.OUTPUT_RGBA, output.render(frame(11), surface));
      assertEquals(FfmpegVideoSurface.OUTPUT_RGBA, output.render(frame(12), surface));
      assertEquals(Arrays.asList("create:101", "render:101:11", "render:101:12"), nativeOutput.events);
    } finally { output.release(); }
  }

  @Test public void destroyedSurfaceReleasesItsProducerAndCannotConsumeAnotherFrame() throws Exception {
    FakeOutput nativeOutput = new FakeOutput();
    FfmpegVideoSurface output = new FfmpegVideoSurface(nativeOutput);
    TestSurface destroyed = surface();
    output.render(frame(11), destroyed);
    destroyed.valid = false;
    assertEquals(FfmpegVideoSurface.OUTPUT_NONE, output.render(frame(12), destroyed));
    assertEquals(Arrays.asList("create:101", "render:101:11", "release:101"), nativeOutput.events);
    output.render(frame(13), surface());
    output.release();
    assertTrue(nativeOutput.live.isEmpty());
  }

  @Test public void absentNativeFrameDoesNotAllocateOrInvokeCpuFallback() throws Exception {
    FakeOutput nativeOutput = new FakeOutput();
    FfmpegVideoSurface output = new FfmpegVideoSurface(nativeOutput);
    assertEquals(FfmpegVideoSurface.OUTPUT_NONE, output.render(frame(0), surface()));
    output.release();
    assertTrue(nativeOutput.events.isEmpty());
  }

  @Test public void actualRenderFailureRetiresTheProducerBeforePropagatingForRecovery() throws Exception {
    FakeOutput nativeOutput = new FakeOutput();
    FfmpegVideoSurface output = new FfmpegVideoSurface(nativeOutput);
    FfmpegDecoderException failure = new FfmpegDecoderException("Synthetic disconnected window");
    nativeOutput.failure = failure;
    try {
      output.render(frame(11), surface());
      fail("Expected render failure");
    } catch (FfmpegDecoderException actual) { assertSame(failure, actual); }
    assertEquals(Arrays.asList("create:101", "render:101:11", "release:101"), nativeOutput.events);
    output.release();
    assertTrue(nativeOutput.live.isEmpty());
  }

  @Test public void rendererOutputMessagesRetireWindowForNullYuvAndNewSurface() throws Exception {
    FakeOutput nativeOutput = new FakeOutput();
    FfmpegVideoSurface output = new FfmpegVideoSurface(nativeOutput);
    ExperimentalFfmpegVideoRenderer renderer = renderer(output);
    Surface first = surface(), second = surface();
    renderer.handleMessage(Renderer.MSG_SET_VIDEO_OUTPUT, first);
    renderer.renderOutputBufferToSurface(frame(11), first);
    renderer.handleMessage(Renderer.MSG_SET_VIDEO_OUTPUT, first);
    assertEquals(2, nativeOutput.events.size());
    renderer.handleMessage(Renderer.MSG_SET_VIDEO_OUTPUT, second);
    assertEquals("release:101", nativeOutput.events.get(2));
    renderer.renderOutputBufferToSurface(frame(12), second);
    renderer.handleMessage(Renderer.MSG_SET_VIDEO_OUTPUT,
        (VideoDecoderOutputBufferRenderer) frame -> frame.release());
    assertEquals("release:102", nativeOutput.events.get(5));
    renderer.handleMessage(Renderer.MSG_SET_VIDEO_OUTPUT, first);
    renderer.renderOutputBufferToSurface(frame(13), first);
    renderer.handleMessage(Renderer.MSG_SET_VIDEO_OUTPUT, null);
    assertEquals("release:103", nativeOutput.events.get(8));
    assertTrue(nativeOutput.live.isEmpty());
  }

  @Test public void rendererAlwaysReleasesFrameOnNativeRenderFailure() throws Exception {
    FakeOutput nativeOutput = new FakeOutput();
    nativeOutput.failure = new FfmpegDecoderException("Synthetic render failure");
    ExperimentalFfmpegVideoRenderer renderer = renderer(new FfmpegVideoSurface(nativeOutput));
    AtomicInteger releases = new AtomicInteger();
    VideoDecoderOutputBuffer frame = new VideoDecoderOutputBuffer(ignored -> releases.incrementAndGet());
    frame.decoderPrivate = 11;
    try {
      renderer.renderOutputBufferToSurface(frame, surface());
      fail("Expected render failure");
    } catch (FfmpegDecoderException expected) { assertSame(nativeOutput.failure, expected); }
    assertEquals(1, releases.get());
    assertTrue(nativeOutput.live.isEmpty());
  }

  @Test public void rendererAlwaysReleasesFrameOnCpuFallbackFailure() throws Exception {
    FakeOutput nativeOutput = new FakeOutput();
    nativeOutput.failCreation = true;
    nativeOutput.failure = new FfmpegDecoderException("Synthetic CPU fallback failure");
    ExperimentalFfmpegVideoRenderer renderer = renderer(new FfmpegVideoSurface(nativeOutput));
    AtomicInteger releases = new AtomicInteger();
    VideoDecoderOutputBuffer frame = new VideoDecoderOutputBuffer(ignored -> releases.incrementAndGet());
    frame.decoderPrivate = 11;
    try {
      renderer.renderOutputBufferToSurface(frame, surface());
      fail("Expected CPU render failure");
    } catch (FfmpegDecoderException expected) { assertSame(nativeOutput.failure, expected); }
    assertEquals(1, releases.get());
    renderer.onDisabled();
    assertEquals(Arrays.asList("create:0", "cpu:11"), nativeOutput.events);
  }

  @Test public void rendererDisableRetiresProducerAndCanBeUsedAgain() throws Exception {
    FakeOutput nativeOutput = new FakeOutput();
    ExperimentalFfmpegVideoRenderer renderer = renderer(new FfmpegVideoSurface(nativeOutput));
    renderer.renderOutputBufferToSurface(frame(11), surface());
    renderer.onDisabled();
    assertTrue(nativeOutput.live.isEmpty());
    renderer.onDisabled();
    renderer.renderOutputBufferToSurface(frame(12), surface());
    renderer.onDisabled();
    assertEquals(Arrays.asList("create:101", "render:101:11", "release:101",
        "create:102", "render:102:12", "release:102"), nativeOutput.events);
  }

  private static ExperimentalFfmpegVideoRenderer renderer(FfmpegVideoSurface output) throws Exception {
    ExperimentalFfmpegVideoRenderer renderer =
        new ExperimentalFfmpegVideoRenderer(0, null, null, 50, output);
    // Enter the real base-class enabled lifecycle so its counter/disabled notification is valid.
    Method enabled = DecoderVideoRenderer.class.getDeclaredMethod("onEnabled", boolean.class, boolean.class);
    enabled.setAccessible(true);
    enabled.invoke(renderer, false, false);
    return renderer;
  }

  private static VideoDecoderOutputBuffer frame(long handle) {
    VideoDecoderOutputBuffer frame = new VideoDecoderOutputBuffer(ignored -> {});
    frame.decoderPrivate = handle;
    return frame;
  }

  private TestSurface surface() {
    TestSurface surface = new TestSurface(new SurfaceTexture(0));
    surfaces.add(surface);
    return surface;
  }

  private static final class TestSurface extends Surface {
    final SurfaceTexture texture;
    boolean valid = true;
    TestSurface(SurfaceTexture texture) { super(texture); this.texture = texture; }
    @Override public boolean isValid() { return valid; }
  }

  private static final class FakeOutput implements FfmpegVideoSurface.NativeOutput {
    final List<String> events = new ArrayList<>();
    final Set<Long> live = new HashSet<>();
    long nextHandle = 100;
    boolean failCreation;
    int mode = FfmpegVideoSurface.OUTPUT_EGL_YUV;
    FfmpegDecoderException failure;
    @Override public long create() {
      long handle = failCreation ? 0 : ++nextHandle;
      events.add("create:" + handle);
      if (handle != 0) assertTrue(live.add(handle));
      return handle;
    }
    @Override public int render(long handle, long frame, Surface surface)
        throws FfmpegDecoderException {
      assertTrue("Native output must be alive", live.contains(handle));
      assertTrue(surface.isValid());
      events.add("render:" + handle + ":" + frame);
      if (failure != null) throw failure;
      return mode;
    }
    @Override public void release(long handle) {
      assertTrue("A native output must only be released once", live.remove(handle));
      events.add("release:" + handle);
    }
    @Override public void renderCpu(VideoDecoderOutputBuffer frame, Surface surface)
        throws FfmpegDecoderException {
      assertTrue(surface.isValid());
      events.add("cpu:" + frame.decoderPrivate);
      if (failure != null) throw failure;
    }
  }
}
