package com.novum.tv.ui.screen.player

import com.novum.tv.model.PlayMethod
import com.novum.tv.model.PlaybackPlan
import org.junit.Assert.assertEquals
import org.junit.Test

class PlayerRecoveryTest {
    @Test
    fun nativeWorkerFailuresDoNotSpendStreamOrTranscodeRecoveryBudgets() {
        for (method in PlayMethod.entries) {
            for (transcodeRequested in listOf(false, true)) {
                val plan = plan(method).copy(
                    fallbackUrl = "http://media/fallback",
                    fallbackMethod = PlayMethod.Transcode,
                )
                assertEquals(PlaybackRecoveryAction.ShowBackendUnavailable, resolvePlaybackRecovery(
                    plan, fallbackUsed = false, transcodeRequested = transcodeRequested,
                    nativeBackendUnavailable = true,
                ))
            }
        }
        // Availability handling must not change what a later real decoding failure can try.
        assertEquals(PlaybackRecoveryAction.RequestTranscode,
            resolvePlaybackRecovery(plan(PlayMethod.DirectPlay), false, false))
    }

    @Test
    fun directPlaybackWithoutFallbackRequestsTranscodeOnce() {
        listOf(PlayMethod.DirectPlay, PlayMethod.DirectStream).forEach { method ->
            val plan = plan(method)
            assertEquals(
                PlaybackRecoveryAction.RequestTranscode,
                resolvePlaybackRecovery(plan, fallbackUsed = false, transcodeRequested = false),
            )
            assertEquals(
                PlaybackRecoveryAction.ShowFailure,
                resolvePlaybackRecovery(plan, fallbackUsed = false, transcodeRequested = true),
            )
        }
    }

    @Test
    fun failedTranscodePlanRequestsLocalDirectEvenAfterUrlResetsAttemptFlags() {
        // A server encoder failure changes the session policy once, never requests another encoder.
        val plan = plan(PlayMethod.Transcode).copy(url = "http://media/new-transcode-session")
        assertEquals(
            PlaybackRecoveryAction.RequestLocalDirect,
            resolvePlaybackRecovery(plan, fallbackUsed = false, transcodeRequested = false),
        )
    }

    @Test
    fun providedTranscodeFallbackIsTriedBeforeFailureWithoutRequestingItAgain() {
        val plan = plan(PlayMethod.DirectPlay).copy(
            fallbackUrl = "http://media/fallback",
            fallbackMethod = PlayMethod.Transcode,
        )
        assertEquals(
            PlaybackRecoveryAction.UseFallback,
            resolvePlaybackRecovery(plan, fallbackUsed = false, transcodeRequested = false),
        )
        assertEquals(
            PlaybackRecoveryAction.RequestLocalDirect,
            resolvePlaybackRecovery(plan, fallbackUsed = true, transcodeRequested = false),
        )
    }

    @Test
    fun fallbackWithoutMethodUsesTheSameTranscodeDefaultAsPlayer() {
        val plan = plan(PlayMethod.DirectPlay).copy(fallbackUrl = "http://media/fallback")
        assertEquals(
            PlaybackRecoveryAction.RequestLocalDirect,
            resolvePlaybackRecovery(plan, fallbackUsed = true, transcodeRequested = false),
        )
    }

    @Test
    fun remuxFallbackCanStillAdvanceToTranscode() {
        val plan = plan(PlayMethod.DirectPlay).copy(
            fallbackUrl = "http://media/remux",
            fallbackMethod = PlayMethod.DirectStream,
        )
        assertEquals(
            PlaybackRecoveryAction.RequestTranscode,
            resolvePlaybackRecovery(plan, fallbackUsed = true, transcodeRequested = false),
        )
    }

    @Test
    fun localOnlyNeverRequestsOrUsesServerTranscode() {
        val direct = plan(PlayMethod.DirectPlay).copy(
            effectivePlaybackMode = com.novum.tv.data.settings.PlaybackMode.LocalDirect,
            fallbackUrl = "http://media/transcode", fallbackMethod = PlayMethod.Transcode,
        )
        assertEquals(PlaybackRecoveryAction.ShowFailure,
            resolvePlaybackRecovery(direct, false, false))
    }

    @Test
    fun failedLocalFallbackCannotReenterTranscodingAndUnauthorizedNeverFallsBack() {
        val local = plan(PlayMethod.DirectPlay).copy(
            effectivePlaybackMode = com.novum.tv.data.settings.PlaybackMode.LocalDirect,
            transcodeFallback = true,
        )
        assertEquals(PlaybackRecoveryAction.ShowFailure, resolvePlaybackRecovery(local, false, false))
        assertEquals(PlaybackRecoveryAction.ShowFailure, resolvePlaybackRecovery(
            plan(PlayMethod.Transcode), false, false,
            networkError = com.novum.tv.core.error.NovumError.Unauthorized(),
        ))
    }

    private fun plan(method: PlayMethod) = PlaybackPlan(
        url = "http://media/playback",
        method = method,
        audioTracks = emptyList(),
        subtitleTracks = emptyList(),
        subtitles = emptyList(),
        durationMs = 60_000,
        startPositionMs = 0,
    )
}
