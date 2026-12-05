package com.novum.tv.core.player

import androidx.media3.common.MimeTypes

/** Shared native track mapping, independent of any particular playback backend. */
internal fun subtitleMime(codec: String?): String = when (codec?.lowercase()) {
    "ssa", "ass", "s_text/ass", "s_text/ssa" -> MimeTypes.TEXT_SSA
    "pgs", "pgssub", "hdmv_pgs_subtitle" -> MimeTypes.APPLICATION_PGS
    "dvd_subtitle", "vobsub" -> MimeTypes.APPLICATION_VOBSUB
    "webvtt", "vtt" -> MimeTypes.TEXT_VTT
    else -> MimeTypes.APPLICATION_SUBRIP
}
