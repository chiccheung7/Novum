/* Copyright 2026 Novum contributors. Licensed under the Apache License, Version 2.0. */
package androidx.media3.decoder.ffmpeg;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.graphics.PixelFormat;
import android.media.Image;
import android.media.ImageReader;
import android.os.SystemClock;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.decoder.DecoderInputBuffer;
import androidx.media3.decoder.VideoDecoderOutputBuffer;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import org.junit.Test;
import org.junit.runner.RunWith;

/** SPS-only color changes must not reuse a previous frame's supported conversion matrix. */
@UnstableApi
@RunWith(AndroidJUnit4.class)
public final class FfmpegColorMatrixIntegrationTest {
  private static final long TIMEOUT_MS = 15_000;
  private static final long BAD_PTS = 1_000_000;

  @Test(timeout = 45_000)
  public void changedAvcMatrixIsRejectedBeforeSurfaceOutput() throws Exception {
    verifyChangedMatrix(C.VIDEO_OUTPUT_MODE_SURFACE_YUV);
  }

  @Test(timeout = 45_000)
  public void changedAvcMatrixIsRejectedBeforeYuvConversion() throws Exception {
    verifyChangedMatrix(C.VIDEO_OUTPUT_MODE_YUV);
  }

  private static void verifyChangedMatrix(int mode) throws Exception {
    byte[] good = asset("h264-bt709.h264", "e2bbe89a4b38dc306723455a63e287775f4e10cebe9f33292be850018b437302");
    byte[] bad = asset("h264-ycgco.h264", "0753a40ca5f94bf9d41df6722c642f54c4f6e7eab257cd3125df810960de9c94");
    // Deliberately omit container ColorInfo and codec strings. Only decoded SPS metadata can
    // identify the matrix. Both streams have identical coded dimensions and pixel format.
    Format format = new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264)
        .setWidth(64).setHeight(48).setFrameRate(24).build();
    assertNull(format.colorInfo);
    FfmpegVideoDecoder decoder = new FfmpegVideoDecoder(format);
    ImageReader sink = ImageReader.newInstance(64, 48, PixelFormat.RGBA_8888, 2);
    try {
      decoder.setOutputMode(mode);
      long deadline = SystemClock.elapsedRealtime() + TIMEOUT_MS;
      int sent = 0;
      boolean rendered = false;
      while (!rendered && SystemClock.elapsedRealtime() < deadline) {
        // Frame-threaded decoding needs several packets before exposing its first frame.
        if (sent < 8 && queue(decoder, good, sent * 41_667L)) sent++;
        VideoDecoderOutputBuffer frame = decoder.dequeueOutputBuffer();
        if (frame != null) {
          try {
            assertTrue(!frame.isEndOfStream());
            assertEquals(64, frame.width);
            assertEquals(48, frame.height);
            assertEquals(mode, frame.mode);
            // Exercise the conversion cache before changing the SPS in this SAME decoder.
            FfmpegVideoDecoder.render(frame, sink.getSurface());
            assertGreenImage(sink);
            rendered = true;
          } finally { frame.release(); }
        }
        SystemClock.sleep(1);
      }
      assertTrue("A supported BT.709 frame must render before the metadata change", rendered);
      deadline = SystemClock.elapsedRealtime() + TIMEOUT_MS;
      boolean badSent = false;
      boolean eosSent = false;
      try {
        while (SystemClock.elapsedRealtime() < deadline) {
          if (!badSent) badSent = queue(decoder, bad, BAD_PTS);
          else if (!eosSent) eosSent = queue(decoder, null, 0);
          VideoDecoderOutputBuffer frame;
          while ((frame = decoder.dequeueOutputBuffer()) != null) {
            try {
              assertTrue("EOS must not bypass unsupported decoded matrix rejection", !frame.isEndOfStream());
              assertTrue("A YCgCo frame must never escape nativeReceive", frame.timeUs < BAD_PTS);
            } finally { frame.release(); }
          }
          SystemClock.sleep(1);
        }
        fail("The changed AVC SPS must trigger the native per-frame matrix boundary");
      } catch (FfmpegDecoderException expected) {
        assertTrue("The unsupported packet must actually reach this decoder", badSent);
        assertEquals("Unsupported decoded video color matrix", expected.getMessage());
      }
    } finally {
      decoder.release();
      sink.close();
    }
  }

  private static boolean queue(FfmpegVideoDecoder decoder, byte[] packet, long pts) throws Exception {
    DecoderInputBuffer input = decoder.dequeueInputBuffer();
    if (input == null) return false;
    if (packet == null) input.addFlag(C.BUFFER_FLAG_END_OF_STREAM);
    else {
      input.ensureSpaceForWrite(packet.length);
      assertNotNull(input.data);
      input.data.put(packet);
      input.timeUs = pts;
      input.addFlag(C.BUFFER_FLAG_KEY_FRAME);
      input.flip();
    }
    decoder.queueInputBuffer(input);
    return true;
  }

  private static void assertGreenImage(ImageReader reader) {
    long deadline = SystemClock.elapsedRealtime() + 3_000;
    while (SystemClock.elapsedRealtime() < deadline) {
      Image image = reader.acquireLatestImage();
      if (image != null) {
        try {
          Image.Plane plane = image.getPlanes()[0];
          ByteBuffer pixels = plane.getBuffer();
          int center = 24 * plane.getRowStride() + 32 * plane.getPixelStride();
          int red = pixels.get(center) & 0xff;
          int green = pixels.get(center + 1) & 0xff;
          int blue = pixels.get(center + 2) & 0xff;
          assertTrue("Supported fixture must post visible green pixels", green > 80 && green > red + 40 && green > blue + 40);
          return;
        } finally { image.close(); }
      }
      SystemClock.sleep(1);
    }
    fail("Supported AVC frame must reach the RGBA Surface");
  }

  private static byte[] asset(String name, String expectedHash) throws Exception {
    try (InputStream input = InstrumentationRegistry.getInstrumentation().getContext()
        .getAssets().open("color-matrix/" + name);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
      byte[] block = new byte[1024];
      int count;
      while ((count = input.read(block)) != -1) {
        assertTrue(bytes.size() + count <= 4096);
        bytes.write(block, 0, count);
      }
      byte[] result = bytes.toByteArray();
      StringBuilder hash = new StringBuilder();
      for (byte value : MessageDigest.getInstance("SHA-256").digest(result)) {
        hash.append(Character.forDigit((value & 0xff) >>> 4, 16));
        hash.append(Character.forDigit(value & 15, 16));
      }
      assertEquals("Fixture must match its authored source", expectedHash, hash.toString());
      return result;
    }
  }
}
