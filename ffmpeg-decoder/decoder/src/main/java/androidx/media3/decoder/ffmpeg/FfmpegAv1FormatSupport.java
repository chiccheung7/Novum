/* Copyright 2026 Novum contributors. Licensed under the Apache License, Version 2.0. */
package androidx.media3.decoder.ffmpeg;

import androidx.annotation.Nullable;
import androidx.media3.common.ColorInfo;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.util.UnstableApi;

/** Metadata boundary for the first AV1 path: Main profile, 4:2:0, 8/10-bit SDR. */
@UnstableApi
final class FfmpegAv1FormatSupport {
  private static final int UNKNOWN_BITDEPTH = -1;
  private static final int MAX_CODEC_LIST_LENGTH = 1024;

  private FfmpegAv1FormatSupport() {}

  static boolean supports(Format format) {
    if (!MimeTypes.VIDEO_AV1.equals(format.sampleMimeType)) return true;
    ColorInfo color = format.colorInfo;
    int luma = color == null ? UNKNOWN_BITDEPTH : color.lumaBitdepth;
    int chroma = color == null ? UNKNOWN_BITDEPTH : color.chromaBitdepth;
    if (!supportedBitdepth(luma) || !supportedBitdepth(chroma)
        || (luma != UNKNOWN_BITDEPTH && chroma != UNKNOWN_BITDEPTH && luma != chroma)) {
      return false;
    }
    // A missing codec string is common for elementary/Matroska streams. The actual decoded
    // profile, layout and depth are checked again in JNI; absence is not evidence of 8-bit.
    @Nullable String codecs = format.codecs;
    if (codecs == null) return true;
    if (codecs.length() > MAX_CODEC_LIST_LENGTH) return false;
    if (codecs.trim().isEmpty()) return true;
    boolean foundAv1 = false;
    int declaredDepth = UNKNOWN_BITDEPTH;
    for (String entry : codecs.split(",", -1)) {
      String codec = entry.trim();
      if (!codec.regionMatches(true, 0, "av01", 0, 4)) continue;
      int depth = parseMainBitdepth(codec);
      if (depth == UNKNOWN_BITDEPTH || (declaredDepth != UNKNOWN_BITDEPTH && declaredDepth != depth)
          || (luma != UNKNOWN_BITDEPTH && luma != depth)
          || (chroma != UNKNOWN_BITDEPTH && chroma != depth)) return false;
      foundAv1 = true;
      declaredDepth = depth;
    }
    // Explicit codec metadata describing only another video codec is contradictory, not absent.
    return foundAv1;
  }

  private static boolean supportedBitdepth(int depth) {
    return depth == UNKNOWN_BITDEPTH || depth == 8 || depth == 10;
  }

  private static int parseMainBitdepth(String codec) {
    // AV1 ISOBMFF codecs parameter: av01.P.LLT.DD[.M.CCC.cp.tc.mc.F]. The optional group
    // is mutually inclusive, so accept the short form or the complete form, never partial data.
    String[] parts = codec.split("\\.", -1);
    if ((parts.length != 4 && parts.length != 10) || !parts[0].equalsIgnoreCase("av01")
        || !parts[1].equals("0") || parts[2].length() != 3) return UNKNOWN_BITDEPTH;
    int level = decimal(parts[2], 0, 2);
    char tier = parts[2].charAt(2);
    if (level < 0 || level > 23 || (tier != 'M' && tier != 'm' && tier != 'H' && tier != 'h')
        || ((tier == 'H' || tier == 'h') && level < 8)) return UNKNOWN_BITDEPTH;
    int depth = decimal(parts[3], 0, 2);
    if (parts[3].length() != 2 || (depth != 8 && depth != 10)) return UNKNOWN_BITDEPTH;
    if (parts.length == 10) {
      // Monochrome and non-420 AV1 are deliberately outside this initial advertised path.
      if (!parts[4].equals("0") || parts[5].length() != 3
          || parts[5].charAt(0) != '1' || parts[5].charAt(1) != '1'
          || parts[5].charAt(2) < '0' || parts[5].charAt(2) > '2'
          || (!parts[9].equals("0") && !parts[9].equals("1"))) return UNKNOWN_BITDEPTH;
      int primaries = twoDigits(parts[6]);
      int transfer = twoDigits(parts[7]);
      int matrix = twoDigits(parts[8]);
      if (!validPrimaries(primaries) || !validTransfer(transfer) || !validMatrix(matrix)
          || primaries == 9 || transfer == 16 || transfer == 18 || matrix == 9 || matrix == 10) {
        return UNKNOWN_BITDEPTH;
      }
    }
    return depth;
  }

  private static int twoDigits(String value) {
    return value.length() == 2 ? decimal(value, 0, 2) : -1;
  }

  private static int decimal(String value, int start, int count) {
    if (value.length() < start + count) return -1;
    int number = 0;
    for (int i = start; i < start + count; i++) {
      char character = value.charAt(i);
      if (character < '0' || character > '9') return -1;
      number = number * 10 + character - '0';
    }
    return number;
  }

  private static boolean validPrimaries(int value) {
    return value == 1 || value == 2 || (value >= 4 && value <= 12) || value == 22;
  }

  private static boolean validTransfer(int value) {
    return value == 1 || value == 2 || (value >= 4 && value <= 18);
  }

  private static boolean validMatrix(int value) {
    // Match the actual SDR conversion matrices in VideoConversionCache/GLES. Unknown (2)
    // keeps the existing dimension-based inference; explicitly different matrices do not.
    return value == 1 || value == 2 || (value >= 4 && value <= 7);
  }
}
