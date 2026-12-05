package com.novum.tv.core.player

import org.junit.Assert.assertEquals
import org.junit.Test

class DirectSurfaceRetirementTest {
    @Test fun aLateOldAcknowledgementCannotReleaseATextureReusedByTheNextVideoSurface() {
        var releases = 0
        val ownership = DirectSurfaceRetirement { releases++ }
        ownership.submitted(1)
        ownership.submitted(2)
        ownership.retired(1)
        ownership.detached()
        assertEquals(0, releases)
        ownership.retired(2)
        assertEquals(1, releases)
        ownership.retired(1)
        ownership.retired(2)
        ownership.detached()
        assertEquals(1, releases)
    }

    @Test fun aRetiredNativeSurfaceStaysOwnedUntilTextureViewHandsOverItsTexture() {
        var releases = 0
        val ownership = DirectSurfaceRetirement { releases++ }
        ownership.submitted(4)
        ownership.retired(4)
        assertEquals(0, releases)
        ownership.detached()
        assertEquals(1, releases)
    }

    @Test fun aTextureDestroyedBeforeAnySubmissionCanBeReleasedImmediately() {
        var releases = 0
        val ownership = DirectSurfaceRetirement { releases++ }
        ownership.detached()
        ownership.retired(8)
        assertEquals(1, releases)
    }
}
