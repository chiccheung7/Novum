package com.novum.tv.data.repository

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ItemPlaybackPrefsOwnerTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun explicitlyCapturedOwnerCannotWriteAnOffsetIntoTheReplacementAccount() = runTest {
        val file = temporary.newFile()
        var namespace: String? = "first"
        val store = ItemPlaybackPrefsStore(file, Dispatchers.Unconfined, namespaceProvider = { namespace })
        store.update("episode", audioTrack = ItemPlaybackPrefsStore.TrackRef("English"))
        val original = store.markerOwner()
        namespace = "second"
        store.update("episode", danmuOffsetMs = 700L, owner = original)
        assertNull(store.get("episode"))
        namespace = "first"
        val restored = ItemPlaybackPrefsStore(file, Dispatchers.Unconfined, namespaceProvider = { namespace }).get("episode")
        assertEquals(700L, restored?.danmuOffsetMs)
        assertEquals("English", restored?.audioTrack?.label)
    }

    @Test fun missingCapturedOwnerDoesNotFallBackToTheCurrentAccount() = runTest {
        var namespace: String? = null
        val store = ItemPlaybackPrefsStore(temporary.newFile(), Dispatchers.Unconfined, namespaceProvider = { namespace })
        val absent = store.markerOwner()
        namespace = "signed-in"
        store.update("episode", danmuOffsetMs = 700L, owner = absent)
        assertNull(store.get("episode"))
    }

    @Test fun anOwnedReadKeepsUsingTheOriginalAccountAfterSwitching() = runTest {
        var namespace: String? = "first"
        val store = ItemPlaybackPrefsStore(temporary.newFile(), Dispatchers.Unconfined, namespaceProvider = { namespace })
        store.update("episode", mediaSourceId = "original")
        val original = store.markerOwner()
        namespace = "second"
        store.update("episode", mediaSourceId = "replacement")
        assertEquals("original", store.get("episode", owner = original)?.mediaSourceId)
        assertEquals("replacement", store.get("episode")?.mediaSourceId)
    }

    @Test fun aReadWithoutAnOwnerCannotUseASubsequentLogin() = runTest {
        var namespace: String? = null
        val store = ItemPlaybackPrefsStore(temporary.newFile(), Dispatchers.Unconfined, namespaceProvider = { namespace })
        val absent = store.markerOwner()
        namespace = "signed-in"
        store.update("episode", mediaSourceId = "replacement")
        assertNull(store.get("episode", owner = absent))
        assertEquals("replacement", store.get("episode")?.mediaSourceId)
    }
}
