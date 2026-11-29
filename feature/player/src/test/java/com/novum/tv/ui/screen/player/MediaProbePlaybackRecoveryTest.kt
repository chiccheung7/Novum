package com.novum.tv.ui.screen.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaProbePlaybackRecoveryTest {
    @Test
    fun completionRestoresTheExactPositionAndOriginalPlayingOrPausedIntentOnce() {
        listOf(true, false).forEach { intendedPlayback ->
            val fixture = Fixture()
            val token = fixture.begin(positionMs = 58_999L, playWhenReady = intendedPlayback)
            fixture.recovery.complete(token)
            fixture.recovery.complete(token)
            fixture.recovery.onForeground()
            assertEquals(listOf(58_999L to intendedPlayback), fixture.restores)
        }
    }

    @Test
    fun cancellationAtHomeWaitsForForegroundBeforeRestoringAndPreparing() {
        val fixture = Fixture()
        val token = fixture.begin(positionMs = 120_456L, playWhenReady = true)
        fixture.foreground = false
        fixture.recovery.complete(token)
        fixture.recovery.onForeground()
        assertTrue("No background prepare/restore is allowed", fixture.restores.isEmpty())

        fixture.foreground = true
        fixture.recovery.onForeground()
        fixture.recovery.onForeground()
        assertEquals(listOf(120_456L to true), fixture.restores)
    }

    @Test
    fun backgroundCancellationPreservesAUserPausedIntent() {
        val fixture = Fixture()
        val token = fixture.begin(positionMs = 7_000L, playWhenReady = false)
        fixture.foreground = false
        fixture.recovery.complete(token)
        fixture.foreground = true
        fixture.recovery.onForeground()
        assertEquals(listOf(7_000L to false), fixture.restores)
    }

    @Test
    fun accountChangeDiscardsTheInterruptionEvenIfTheOldOwnerLaterReturns() {
        val fixture = Fixture()
        val originalOwner = fixture.owner
        val token = fixture.begin()
        fixture.owner = Any()
        fixture.recovery.complete(token)
        fixture.owner = originalOwner
        fixture.recovery.onForeground()
        assertTrue(fixture.restores.isEmpty())
    }

    @Test
    fun anotherMediaItemOrClearedItemCannotRestoreTheOldInterruption() {
        listOf(Any(), null).forEach { replacement ->
            val fixture = Fixture()
            val originalItem = fixture.item
            val token = fixture.begin()
            fixture.foreground = false
            fixture.item = replacement
            fixture.recovery.complete(token)
            fixture.item = originalItem
            fixture.foreground = true
            fixture.recovery.onForeground()
            assertTrue(fixture.restores.isEmpty())
        }
    }

    @Test
    fun foregroundOwnerAndItemChecksUseReferenceIdentity() {
        val fixture = Fixture()
        fixture.item = String(charArrayOf('i', 't', 'e', 'm'))
        fixture.owner = String(charArrayOf('u', 's', 'e', 'r'))
        val token = fixture.begin()
        fixture.foreground = false
        fixture.recovery.complete(token)
        fixture.owner = String(charArrayOf('u', 's', 'e', 'r'))
        fixture.foreground = true
        fixture.recovery.onForeground()
        assertTrue("Equal fields do not authorize a replaced session", fixture.restores.isEmpty())
    }

    @Test
    fun oldCompletionCannotClearOrRestoreANewerToken() {
        val fixture = Fixture()
        val old = fixture.begin(positionMs = 1_000L)
        fixture.item = Any()
        val current = fixture.begin(positionMs = 91_000L, playWhenReady = false)
        fixture.recovery.complete(old)
        assertTrue(fixture.restores.isEmpty())
        fixture.recovery.complete(current)
        assertEquals(listOf(91_000L to false), fixture.restores)
    }

    @Test
    fun disposalInvalidatesTheTokenAndDeferredForegroundRecovery() {
        val fixture = Fixture()
        val token = fixture.begin()
        fixture.foreground = false
        fixture.recovery.complete(token)
        fixture.recovery.invalidate()
        fixture.foreground = true
        fixture.recovery.complete(token)
        fixture.recovery.onForeground()
        assertTrue(fixture.restores.isEmpty())
    }

    private class Fixture {
        var item: Any? = Any()
        var owner: Any = Any()
        var foreground = true
        val restores = mutableListOf<Pair<Long, Boolean>>()
        val recovery = MediaProbePlaybackRecovery(
            currentItem = { item }, currentOwner = { owner }, isForeground = { foreground },
            restore = { positionMs, playWhenReady -> restores += positionMs to playWhenReady },
        )

        fun begin(positionMs: Long = 42_000L, playWhenReady: Boolean = true) =
            recovery.begin(requireNotNull(item), owner, positionMs, playWhenReady)
    }
}
