package io.github.peerless2012.ass.media

import androidx.media3.common.Player
import androidx.media3.common.text.Cue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AssHandlerLifecycleTest {
    @Test
    fun dialogueSubscriberSurvivesMediaTransitionsAndIsClearedOnlyOnRelease() {
        val handler = AssHandler()
        val updates = mutableListOf<List<Cue>>()
        val subscriber: (List<Cue>) -> Unit = { updates += it }
        handler.dialogueUpdateCallback = subscriber

        repeat(2) {
            handler.onMediaItemTransition(null, Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
            assertSame(subscriber, handler.dialogueUpdateCallback)
            assertEquals(emptyList<Cue>(), updates.last())
        }
        assertEquals(3, updates.size)

        handler.release()

        assertNull(handler.dialogueUpdateCallback)
        assertEquals(4, updates.size)
        assertEquals(emptyList<Cue>(), updates.last())
    }
}
