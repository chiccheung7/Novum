/* Copyright 2026 Novum contributors. Licensed under the Apache License, Version 2.0. */
package androidx.media3.decoder.ffmpeg;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import android.graphics.PixelFormat;
import android.hardware.HardwareBuffer;
import android.media.Image;
import android.media.ImageReader;
import android.os.SystemClock;
import android.view.Surface;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.nio.ByteBuffer;
import org.junit.Assume;
import org.junit.BeforeClass;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Actual production GLES2 shader -> GPU Surface -> CPU ImageReader, not a fake GL driver. */
@RunWith(AndroidJUnit4.class)
public final class FfmpegVideoSurfaceRendererTest {
  // These are fixture enums, deliberately independent of FFmpeg's ABI enum values.
  private static final int YUV420 = 0, YUV422 = 1, YUV444 = 2, NV12 = 3, NV21 = 4;
  private static final int YUVJ420 = 5, YUVJ422 = 6, YUVJ444 = 7;
  private static final int BT601 = 0, BT709 = 1, FCC = 2, SMPTE240 = 3, UNSPECIFIED = 4;
  private static final int RANGE_LIMITED = 0, RANGE_FULL = 1, RANGE_UNSPECIFIED = 2;
  private static final int CHROMA_CENTER = 0, CHROMA_LEFT = 1, CHROMA_TOPLEFT = 2;
  private static final int CHROMA_BOTTOM = 3;

  @BeforeClass public static void loadNativeTests() {
    try {
      System.loadLibrary("ffmpegVideoSurfaceTest");
    } catch (UnsatisfiedLinkError missingTestLibrary) {
      Assume.assumeNoException("Enable novumFfmpegNativeTests to run real EGL tests", missingTestLibrary);
    }
  }

  @Test(timeout = 60_000) public void allSdrMatricesAndRangesMatchIndependentSwscale() {
    try (Session session = new Session(); ImageReader reader = sink(64, 48)) {
      byte[] first = null;
      byte[] differentMatrix = null;
      for (int matrix : new int[] {BT601, BT709, FCC, SMPTE240}) {
        for (int range : new int[] {RANGE_LIMITED, RANGE_FULL}) {
          byte[] expected = session.render(reader, YUV420, 64, 48, 64, matrix, range, false,
              CHROMA_CENTER);
          assertPixels(reader, expected, 64, 48);
          if (matrix == BT601 && range == RANGE_LIMITED) first = expected;
          if (matrix == BT709 && range == RANGE_LIMITED) differentMatrix = expected;
        }
      }
      assertNotEquals("Fixture must distinguish BT601 and BT709", first[4 * (12 * 64 + 16)],
          differentMatrix[4 * (12 * 64 + 16)]);
      // Metadata may return to its original value without a size/format change.
      assertPixels(reader, session.render(reader, YUV420, 64, 48, 64, BT601,
          RANGE_LIMITED, false, CHROMA_CENTER), 64, 48);
    }
  }

  @Test(timeout = 60_000) public void everyPlanarAndInterleavedEightBitLayoutUploadsCorrectly() {
    try (Session session = new Session(); ImageReader reader = sink(65, 49)) {
      for (int format : new int[] {YUV420, YUV422, YUV444, NV12, NV21,
          YUVJ420, YUVJ422, YUVJ444}) {
        for (int range : new int[] {RANGE_UNSPECIFIED, RANGE_FULL, RANGE_LIMITED}) {
          assertPixels(reader, session.render(reader, format, 65, 49, 65,
              BT709, range, false, CHROMA_CENTER), 65, 49);
        }
      }
    }
  }

  @Test(timeout = 60_000) public void paddedAndNegativeStridesDoNotInvertOrLeakPadding() {
    try (Session session = new Session(); ImageReader reader = sink(67, 51)) {
      for (int format : new int[] {YUV420, YUV422, YUV444, NV12, NV21}) {
        assertPixels(reader, session.render(reader, format, 67, 51, 67, BT601,
            RANGE_LIMITED, false, CHROMA_LEFT), 67, 51);
        assertPixels(reader, session.render(reader, format, 67, 51, 67, BT601,
            RANGE_LIMITED, true, CHROMA_LEFT), 67, 51);
      }
    }
  }

  @Test(timeout = 60_000) public void oddChromaExtentsAndSitingKeepColoredBlocksInPlace() {
    try (Session session = new Session(); ImageReader reader = sink(65, 49)) {
      for (int format : new int[] {YUV420, YUV422, NV12, NV21}) {
        for (int siting : new int[] {CHROMA_CENTER, CHROMA_LEFT, CHROMA_TOPLEFT,
            CHROMA_BOTTOM}) {
          assertPixels(reader, session.render(reader, format, 65, 49, 65, BT709,
              RANGE_FULL, false, siting), 65, 49);
        }
      }
    }
  }

  @Test(timeout = 60_000) public void chromaSitingOffsetsMatchIndependentBilinearSamplingAtEveryPixel() {
    try (Session session = new Session(); ImageReader reader = sink(17, 13)) {
      for (int format : new int[] {YUV420, YUV422, NV12, NV21}) {
        for (int siting : new int[] {CHROMA_CENTER, CHROMA_LEFT, CHROMA_TOPLEFT,
            CHROMA_BOTTOM}) {
          // Bit 4 selects a smooth chroma ramp and an analytic sampling oracle. This is
          // independent of swscale's filter choice and checks positions near every edge.
          assertPixels(reader, session.render(reader, format, 17, 13, 17, BT709,
              RANGE_FULL, false, 16 + siting), 17, 13, true);
        }
      }
    }
  }

  @Test(timeout = 60_000) public void unspecifiedMatrixUsesCodedDimensionsRatherThanSarDisplayWidth() {
    try (Session session = new Session(); ImageReader sd = sink(97, 49);
        ImageReader hd = sink(1281, 17)) {
      assertPixels(sd, session.render(sd, YUV420, 65, 49, 97, UNSPECIFIED,
          RANGE_LIMITED, false, CHROMA_CENTER), 97, 49);
      assertPixels(hd, session.render(hd, YUV420, 1281, 17, 1281, UNSPECIFIED,
          RANGE_LIMITED, false, CHROMA_CENTER), 1281, 17);
      // 900 coded SD pixels stretched above 1280 must still use the SD fallback matrix.
      try (ImageReader anamorphic = sink(1350, 17)) {
        assertPixels(anamorphic, session.render(anamorphic, YUV420, 900, 17, 1350,
            UNSPECIFIED, RANGE_LIMITED, false, CHROMA_CENTER), 1350, 17);
      }
    }
  }

  @Test(timeout = 60_000) public void resolutionAndSurfaceSwitchesResetAndRecreateWhileOtherContextStaysCurrent() {
    try (Session session = new Session(); ImageReader first = sink(64, 48);
        ImageReader second = sink(97, 53)) {
      for (int pass = 0; pass < 3; pass++) {
        assertPixels(first, session.render(first, YUV420, 64, 48, 64, BT601,
            RANGE_LIMITED, false, CHROMA_CENTER), 64, 48);
        assertPixels(second, session.render(second, NV21, 65, 53, 97, BT709,
            RANGE_FULL, true, CHROMA_LEFT), 97, 53);
        session.reset();
        assertPixels(first, session.render(first, YUV444, 64, 48, 64, FCC,
            RANGE_LIMITED, false, CHROMA_CENTER), 64, 48);
      }
      session.reset();
      session.reset();
      try (ImageReader recreated = sink(65, 49)) {
        assertPixels(recreated, session.render(recreated, NV12, 65, 49, 65, BT709,
            RANGE_LIMITED, false, CHROMA_CENTER), 65, 49);
      }
    }
  }

  @Test(timeout = 60_000) public void rejectedFormatsHdrAndInvalidOutputsDoNotPoisonNextFrameOrEglBinding() {
    try (Session session = new Session(); ImageReader reader = sink(64, 48)) {
      assertPixels(reader, session.render(reader, YUV420, 64, 48, 64, BT601,
          RANGE_LIMITED, false, CHROMA_CENTER), 64, 48);
      // RGB/high depth layouts, geometry/HDR/stride/output, and explicit unsupported matrices.
      // Every rejection occurs after a successful draw on this same renderer and native window.
      for (int invalid = 0; invalid < 15; invalid++) {
        nativeReject(session.handle, reader.getSurface(), invalid);
        assertPixels(reader, session.render(reader, YUV420, 64, 48, 64, BT709,
            RANGE_FULL, false, CHROMA_CENTER), 64, 48);
      }
    }
  }

  @Test(timeout = 60_000) public void resettingOneRendererDoesNotInvalidateAnotherRendererOnSameDisplay() {
    try (Session session = new Session(); ImageReader first = sink(64, 48);
        ImageReader second = sink(65, 49)) {
      for (int pass = 0; pass < 3; pass++) {
        assertPixels(first, session.render(first, YUV420, 64, 48, 64, BT601,
            RANGE_LIMITED, false, CHROMA_CENTER), 64, 48);
        // Fixture bit 5 selects a second independently owned production EGL renderer.
        assertPixels(second, session.render(second, 32 + NV21, 65, 49, 65, BT709,
            RANGE_FULL, false, CHROMA_LEFT), 65, 49);
        session.reset();
        assertPixels(second, session.render(second, 32 + YUV444, 65, 49, 65, FCC,
            RANGE_LIMITED, false, CHROMA_CENTER), 65, 49);
        nativeResetSecondary(session.handle);
        assertPixels(first, session.render(first, NV12, 64, 48, 64, BT709,
            RANGE_LIMITED, false, CHROMA_CENTER), 64, 48);
      }
    }
  }

  @Test(timeout = 60_000) public void eglDisconnectAllowsRealCpuLockScaleAndPostOnSameNativeWindow() {
    try (Session session = new Session(); ImageReader reader = sink(64, 48)) {
      assertPixels(reader, session.render(reader, YUV420, 64, 48, 64, BT601,
          RANGE_LIMITED, false, CHROMA_CENTER), 64, 48);
      // Exactly the GPU failure fallback boundary: release the EGL producer, then let the
      // old RGBA producer acquire the SAME window, use its actual stride, and post repeatedly.
      for (int pass = 0; pass < 4; pass++) {
        assertPixels(reader, nativeRenderCpuAfterReset(session.handle, reader.getSurface(),
            pass % 2 != 0), 64, 48);
      }
    }
  }

  private static ImageReader sink(int width, int height) {
    return ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2,
        HardwareBuffer.USAGE_GPU_COLOR_OUTPUT | HardwareBuffer.USAGE_CPU_READ_OFTEN);
  }

  private static void assertPixels(ImageReader reader, byte[] expected, int width, int height) {
    assertPixels(reader, expected, width, height, false);
  }

  private static void assertPixels(ImageReader reader, byte[] expected, int width, int height,
      boolean everyPixel) {
    Image image = null;
    long deadline = SystemClock.elapsedRealtime() + 5_000;
    while (image == null && SystemClock.elapsedRealtime() < deadline) {
      image = reader.acquireLatestImage();
      if (image == null) SystemClock.sleep(5);
    }
    assertTrue("Production EGL renderer must swap a readable GPU image", image != null);
    try {
      assertEquals(PixelFormat.RGBA_8888, image.getFormat());
      assertEquals(width, image.getWidth());
      assertEquals(height, image.getHeight());
      assertEquals(width * height * 4, expected.length);
      Image.Plane plane = image.getPlanes()[0];
      ByteBuffer pixels = plane.getBuffer();
      // Sample well inside each color block. Different chroma resamplers may disagree at
      // block boundaries, but matrix/range, swapped U/V, padding, and orientation cannot hide.
      for (int y : everyPixel ? sequence(height)
          : new int[] {height / 8, height / 4, 3 * height / 4, 7 * height / 8}) {
        for (int x : everyPixel ? sequence(width)
            : new int[] {width / 8, width / 4, 3 * width / 4, 7 * width / 8}) {
          int actualOffset = y * plane.getRowStride() + x * plane.getPixelStride();
          int referenceOffset = 4 * (y * width + x);
          for (int channel = 0; channel < 4; channel++) {
            int reference = expected[referenceOffset + channel] & 0xff;
            int actual = pixels.get(actualOffset + channel) & 0xff;
            assertEquals("GPU/swscale mismatch at (" + x + "," + y + ") channel=" + channel,
                reference, actual, channel == 3 ? 0 : 5);
          }
        }
      }
    } finally {
      image.close();
    }
  }

  private static int[] sequence(int size) {
    int[] values = new int[size];
    for (int index = 0; index < size; index++) values[index] = index;
    return values;
  }

  private static final class Session implements AutoCloseable {
    final long handle = nativeCreate();
    byte[] render(ImageReader reader, int format, int width, int height, int displayWidth,
        int matrix, int range, boolean negativeStride, int chromaLocation) {
      return nativeRender(handle, reader.getSurface(), format, width, height, displayWidth,
          matrix, range, negativeStride, chromaLocation);
    }
    void reset() { nativeReset(handle); }
    @Override public void close() { nativeClose(handle); }
  }

  private static native long nativeCreate();
  private static native byte[] nativeRender(long session, Surface surface, int format, int width,
      int height, int displayWidth, int matrix, int range, boolean negativeStride, int chromaLocation);
  private static native void nativeReject(long session, Surface surface, int invalid);
  private static native void nativeReset(long session);
  private static native void nativeResetSecondary(long session);
  private static native byte[] nativeRenderCpuAfterReset(long session, Surface surface,
      boolean negativeStride);
  private static native void nativeClose(long session);
}
