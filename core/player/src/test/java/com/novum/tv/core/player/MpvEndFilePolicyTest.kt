package com.novum.tv.core.player

import `is`.xyz.mpv.MPVLib
import org.junit.Assert.*
import org.junit.Test

class MpvEndFilePolicyTest {
    @Test fun lateStopQuitAndRedirectNeverFailAReplacementStreamOrEnterJni() {
        for (reason in listOf(
            MPVLib.MpvEndFileReason.MPV_END_FILE_REASON_STOP,
            MPVLib.MpvEndFileReason.MPV_END_FILE_REASON_QUIT,
            MPVLib.MpvEndFileReason.MPV_END_FILE_REASON_REDIRECT,
        )) {
            assertEquals(MpvEndFilePolicy.Outcome.Ignore, MpvEndFilePolicy.outcome(reason) {
                error("An intentional stop must not probe the replacement file")
            })
        }
    }

    @Test fun onlyConfirmedEofEndsPlaybackWhileDecoderErrorsRemainFailures() {
        assertEquals(MpvEndFilePolicy.Outcome.Ended,
            MpvEndFilePolicy.outcome(MPVLib.MpvEndFileReason.MPV_END_FILE_REASON_EOF) { true })
        assertEquals(MpvEndFilePolicy.Outcome.Ignore,
            MpvEndFilePolicy.outcome(MPVLib.MpvEndFileReason.MPV_END_FILE_REASON_EOF) { false })
        assertEquals(MpvEndFilePolicy.Outcome.Failed,
            MpvEndFilePolicy.outcome(MPVLib.MpvEndFileReason.MPV_END_FILE_REASON_ERROR) { error("Unused") })
    }
}
