/* Copyright 2026 Novum contributors. Licensed under the Apache License, Version 2.0. */
package androidx.media3.decoder.ffmpeg;

import static org.junit.Assert.assertNull;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.junit.Assume;
import org.junit.BeforeClass;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Opt-in native unit tests: -PnovumFfmpegNativeTests=ON. No production JNI test hooks. */
@RunWith(AndroidJUnit4.class)
public final class FfmpegVideoConversionCacheTest {
  @BeforeClass public static void loadNativeTests() {
    try {
      System.loadLibrary("ffmpegVideoCacheTest");
    } catch (UnsatisfiedLinkError missingTestLibrary) {
      Assume.assumeNoException("Enable novumFfmpegNativeTests to run native cache tests", missingTestLibrary);
    }
  }

  @Test public void stableFramesReuseIndependentRgbaAndYuvContexts() {
    assertNull(nativeRunChecks(0));
  }
  @Test public void matrixAndRangeChangesMatchFreshContexts() {
    assertNull(nativeRunChecks(1));
  }
  @Test public void sourceSizeDestinationSizeAndPixelFormatChangesMatchFreshContexts() {
    assertNull(nativeRunChecks(2));
  }
  @Test public void frameOwnersKeepPreviouslyUsedCacheAliveAfterDecoderOwnerReleases() {
    assertNull(nativeRunChecks(3));
  }
  @Test(timeout = 30_000) public void concurrentRgbaAndYuvConversionsMatchFreshContexts() {
    assertNull(nativeRunChecks(4));
  }
  @Test public void invalidFormatsFailWithoutPoisoningCache() {
    assertNull(nativeRunChecks(5));
  }
  @Test public void yuvjFormatsRemainFullRangeAcrossMetadataChangesForBothOutputs() {
    assertNull(nativeRunChecks(6));
  }
  @Test public void explicitUnsupportedMatricesRejectWithoutWritingOrPoisoningCachedOutputs() {
    assertNull(nativeRunChecks(7));
  }
  @Test public void explicitRgbMatrixKeepsRealRgbPixelsAndCpuConversionsSupported() {
    assertNull(nativeRunChecks(8));
  }

  private static native String nativeRunChecks(int test);
}
