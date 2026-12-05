package com.novum.tv.core.player

import `is`.xyz.mpv.MPVLib

/** Intentional stop/rebind events can arrive after a replacement load has been submitted. */
internal object MpvEndFilePolicy {
    enum class Outcome { Ignore, Ended, Failed }

    fun outcome(reason: Int, eofReached: () -> Boolean): Outcome = when (reason) {
        MPVLib.MpvEndFileReason.MPV_END_FILE_REASON_EOF -> if (eofReached()) Outcome.Ended else Outcome.Ignore
        MPVLib.MpvEndFileReason.MPV_END_FILE_REASON_ERROR -> Outcome.Failed
        else -> Outcome.Ignore // STOP, QUIT, REDIRECT are never decoder failures.
    }
}
