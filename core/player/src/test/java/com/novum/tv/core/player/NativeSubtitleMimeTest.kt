package com.novum.tv.core.player

import androidx.media3.common.MimeTypes
import org.junit.Assert.assertEquals
import org.junit.Test

class NativeSubtitleMimeTest {
    @Test fun assAndSsaAliasesKeepTheirNativeMime() {
        listOf("ssa", "ass", "s_text/ass", "s_text/ssa").forEach {
            assertEquals(MimeTypes.TEXT_SSA, subtitleMime(it))
        }
    }

    @Test fun pgsAliasesRemainBitmapSubtitles() {
        listOf("pgs", "pgssub", "hdmv_pgs_subtitle").forEach {
            assertEquals(MimeTypes.APPLICATION_PGS, subtitleMime(it))
        }
    }

    @Test fun dvdAndVobsubAliasesRemainBitmapSubtitles() {
        listOf("dvd_subtitle", "vobsub").forEach {
            assertEquals(MimeTypes.APPLICATION_VOBSUB, subtitleMime(it))
        }
    }

    @Test fun webvttAliasesKeepTheirNativeMime() {
        listOf("webvtt", "vtt").forEach {
            assertEquals(MimeTypes.TEXT_VTT, subtitleMime(it))
        }
    }

    @Test fun aliasesRemainCaseInsensitive() {
        assertEquals(MimeTypes.TEXT_SSA, subtitleMime("S_TEXT/ASS"))
        assertEquals(MimeTypes.APPLICATION_PGS, subtitleMime("HDMV_PGS_SUBTITLE"))
        assertEquals(MimeTypes.APPLICATION_VOBSUB, subtitleMime("VOBSUB"))
        assertEquals(MimeTypes.TEXT_VTT, subtitleMime("WEBVTT"))
    }

    @Test fun missingSrtAndUnknownCodecsRetainTheExistingSubripFallback() {
        listOf(null, "", "srt", "subrip", "unknown").forEach {
            assertEquals(MimeTypes.APPLICATION_SUBRIP, subtitleMime(it))
        }
    }
}
