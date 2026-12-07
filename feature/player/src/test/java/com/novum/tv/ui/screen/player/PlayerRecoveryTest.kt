package com.novum.tv.ui.screen.player

import androidx.media3.common.PlaybackException
import org.junit.Assert.assertEquals
import org.junit.Test

class PlayerRecoveryTest {
    @Test
    fun decoderFailuresStopAfterLocalSoftwareFallbackHasBeenTried() {
        assertEquals(PlaybackRecoveryAction.ShowFailure, resolvePlaybackRecovery())
    }

    @Test
    fun retryableNetworkFailuresRefreshOnlyOnce() {
        val error = com.novum.tv.core.error.NovumError.Network()
        assertEquals(PlaybackRecoveryAction.RetryPlayback, resolvePlaybackRecovery(error))
        assertEquals(PlaybackRecoveryAction.ShowFailure,
            resolvePlaybackRecovery(error, networkRetryUsed = true))
    }

}
