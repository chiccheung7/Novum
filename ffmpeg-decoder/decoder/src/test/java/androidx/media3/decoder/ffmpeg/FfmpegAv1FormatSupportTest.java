/* Copyright 2026 Novum contributors. Licensed under the Apache License, Version 2.0. */
package androidx.media3.decoder.ffmpeg;

import static org.junit.Assert.*;

import androidx.media3.common.C;
import androidx.media3.common.ColorInfo;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.exoplayer.RendererCapabilities;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/** Format declarations only; native decoder availability and actual frames use device tests. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public final class FfmpegAv1FormatSupportTest {
  @Test public void mimeMappingNamesTheDecoderThatIsActuallyBuilt() {
    assertEquals("libdav1d", FfmpegLibrary.getCodecName(MimeTypes.VIDEO_AV1));
    assertEquals("h264", FfmpegLibrary.getCodecName(MimeTypes.VIDEO_H264));
    assertEquals("hevc", FfmpegLibrary.getCodecName(MimeTypes.VIDEO_H265));
    assertNull(FfmpegLibrary.getCodecName("video/not-a-codec"));
  }

  @Test public void mainProfileShortAndFullFormsAcceptEightAndTenBitSdr() {
    for (String codec : new String[] {"av01.0.00M.08", "av01.0.04M.10", "av01.0.08H.10",
        "av01.0.23M.08", "AV01.0.04m.08", "Av01.0.08h.10",
        "av01.0.04M.08.0.110.01.01.01.0", "av01.0.04M.10.0.111.06.06.06.1",
        "av01.0.04M.10.0.112.02.02.02.0"}) {
      assertTrue(codec, supports(codec));
      assertTrue(codec, ExperimentalFfmpegVideoRenderer.isSupportedVideoFormat(format(codec)));
    }
  }

  @Test public void codecListFindsAv1RegardlessOfPositionCaseOrWhitespace() {
    for (String codecs : new String[] {"mp4a.40.2, av01.0.04M.08", " AV01.0.04M.10 , opus ",
        "av01.0.04M.08,mp4a.40.2", "av01.0.04M.08,AV01.0.04m.08"}) {
      assertTrue(codecs, supports(codecs));
    }
    assertFalse(supports("avc1.640028,mp4a.40.2"));
    assertFalse(supports("av01.0.04M.08,av01.0.04M.10"));
    assertFalse(supports("av01.0.04M.08,av01.1.04M.08"));
    assertFalse(supports("av01.0.04M.08,av01"));
  }

  @Test public void absentCodecMetadataDefersToActualNativeFrameChecks() {
    assertTrue(supports(null));
    assertTrue(supports(""));
    assertTrue(supports("   "));
    assertTrue(FfmpegAv1FormatSupport.supports(format(null).buildUpon()
        .setColorInfo(depths(10, 10)).build()));
    assertFalse(FfmpegAv1FormatSupport.supports(format(null).buildUpon()
        .setColorInfo(depths(12, 12)).build()));
  }

  @Test public void explicitUnsupportedProfilesDepthsAndLayoutsCannotClaimSupport() {
    for (String codec : new String[] {"av01.1.04M.08", "av01.1.04M.10", "av01.2.04M.10",
        "av01.2.04M.12", "av01.0.04M.12", "av01.0.04M.16",
        "av01.0.04M.08.1.110.01.01.01.0", "av01.0.04M.08.0.000.01.01.01.0",
        "av01.0.04M.08.0.100.01.01.01.0", "av01.0.04M.10.0.113.01.01.01.0"}) {
      assertFalse(codec, supports(codec));
      assertFalse(codec, ExperimentalFfmpegVideoRenderer.isSupportedVideoFormat(format(codec)));
    }
  }

  @Test public void knownColorBitdepthMustBeSupportedAndMatchTheCodecString() {
    for (int depth : new int[] {8, 10}) {
      String codec = depth == 8 ? "av01.0.04M.08" : "av01.0.04M.10";
      assertTrue(FfmpegAv1FormatSupport.supports(format(codec).buildUpon()
          .setColorInfo(depths(depth, depth)).build()));
      assertTrue(FfmpegAv1FormatSupport.supports(format(codec).buildUpon()
          .setColorInfo(depths(depth, -1)).build()));
      assertTrue(FfmpegAv1FormatSupport.supports(format(codec).buildUpon()
          .setColorInfo(depths(-1, depth)).build()));
    }
    for (ColorInfo color : new ColorInfo[] {depths(0, 0), depths(12, 12), depths(8, 10),
        depths(10, 8), depths(8, 12), depths(-1, 12), depths(16, -1)}) {
      assertFalse(FfmpegAv1FormatSupport.supports(format(null).buildUpon().setColorInfo(color).build()));
    }
    assertFalse(FfmpegAv1FormatSupport.supports(format("av01.0.04M.08").buildUpon()
        .setColorInfo(depths(10, 10)).build()));
    assertFalse(FfmpegAv1FormatSupport.supports(format("av01.0.04M.10").buildUpon()
        .setColorInfo(depths(8, 8)).build()));
  }

  @Test public void completeCodecColorMetadataCannotHideHdrFromTheSdrGate() {
    for (String codec : new String[] {"av01.0.04M.10.0.112.09.16.09.0",
        "av01.0.04M.10.0.110.09.01.01.0", "av01.0.04M.10.0.110.01.16.01.0",
        "av01.0.04M.10.0.110.01.18.01.0", "av01.0.04M.10.0.110.01.01.09.0",
        "av01.0.04M.10.0.110.01.01.10.0"}) {
      assertFalse(codec, supports(codec));
    }
    for (ColorInfo color : new ColorInfo[] {
        new ColorInfo.Builder().setColorTransfer(C.COLOR_TRANSFER_ST2084).build(),
        new ColorInfo.Builder().setColorTransfer(C.COLOR_TRANSFER_HLG).build(),
        new ColorInfo.Builder().setColorSpace(C.COLOR_SPACE_BT2020).build(),
        new ColorInfo.Builder().setHdrStaticInfo(new byte[]{1}).build()}) {
      assertFalse(ExperimentalFfmpegVideoRenderer.isSupportedVideoFormat(
          format("av01.0.04M.10").buildUpon().setColorInfo(color).build()));
    }
  }

  @Test public void explicitMatricesMatchOnlyTheImplementedSdrConversionPaths() {
    for (int matrix : new int[] {1, 2, 4, 5, 6, 7}) {
      assertTrue("Supported matrix " + matrix,
          supports("av01.0.04M.10.0.110.01.01.0" + matrix + ".0"));
    }
    for (String matrix : new String[] {"00", "03", "08", "09", "10", "11", "12", "13", "14", "15"}) {
      assertFalse("Unsupported matrix " + matrix,
          supports("av01.0.04M.10.0.110.01.01." + matrix + ".0"));
    }
  }

  @Test public void malformedKnownCodecMetadataFailsClosedWithoutParsingExceptions() {
    for (String codec : new String[] {"av01", "av01.0", "av01.0.04M", "av01.0.4M.08",
        "av01.0.04M.8", "av01.00.04M.08", "av01.0.24M.08", "av01.0.04H.08",
        "av01.0.04X.08", "av01.0.04M.+8", "av01.0.04M.08.0", "av01.0.04M.08.",
        "av01.0.04M.08.0.110.1.01.01.0", "av01.0.04M.08.0.110.01.01.01.2",
        "av01.0.04M.08.0.110.03.01.01.0", "av01.0.04M.08.0.110.01.03.01.0",
        "av01.0.04M.08.0.110.01.01.03.0", "av01.0.04M.08?token=value",
        "av01.0.04M.08\ninvalid", "av01x.0.04M.08", "av01..04M.08"}) {
      assertFalse(codec, supports(codec));
    }
    assertFalse(supports(new String(new char[1025]).replace('\0', 'x')));
    assertFalse(supports(new String(new char[1025]).replace('\0', ' ')));
    assertFalse(supports("av01.0.04M.08," + new String(new char[1025]).replace('\0', ' ')));
  }

  @Test public void rendererRejectsUnsupportedAv1BeforeNativeLibraryInitialization() {
    ExperimentalFfmpegVideoRenderer renderer = new ExperimentalFfmpegVideoRenderer(0, null, null, 1);
    Format unsupported = format("av01.2.04M.12");
    assertEquals(C.FORMAT_UNSUPPORTED_SUBTYPE,
        RendererCapabilities.getFormatSupport(renderer.supportsFormat(unsupported)));
    try {
      renderer.createDecoder(unsupported, null);
      fail("Unsupported AV1 must fail before opening a decoder");
    } catch (FfmpegDecoderException expected) {
      assertEquals("Unsupported clear SDR video format", expected.getMessage());
    }
  }

  @Test public void nonAv1SupportAndExistingRotationDvBoundaryRemainUnchanged() {
    Format hevc = new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H265)
        .setCodecs("hvc1.2.4.L120.B0").setColorInfo(depths(12, 12)).build();
    assertTrue(FfmpegAv1FormatSupport.supports(hevc));
    assertTrue(ExperimentalFfmpegVideoRenderer.isSupportedVideoFormat(hevc));
    assertFalse(ExperimentalFfmpegVideoRenderer.isSupportedVideoFormat(
        hevc.buildUpon().setRotationDegrees(90).build()));
    assertFalse(ExperimentalFfmpegVideoRenderer.isSupportedVideoFormat(
        hevc.buildUpon().setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION).build()));
  }

  private static boolean supports(String codecs) {
    return FfmpegAv1FormatSupport.supports(format(codecs));
  }
  private static Format format(String codecs) {
    return new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_AV1).setCodecs(codecs).build();
  }
  private static ColorInfo depths(int luma, int chroma) {
    return new ColorInfo.Builder().setLumaBitdepth(luma).setChromaBitdepth(chroma).build();
  }
}
