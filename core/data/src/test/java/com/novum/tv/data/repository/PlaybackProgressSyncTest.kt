package com.novum.tv.data.repository

import com.novum.tv.data.remote.emby.SessionHolder
import com.novum.tv.data.session.Session
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackProgressSyncTest {
    @Test
    fun cancellingAReportReleasesReaders() = runTest {
        val sessions = SessionHolder().apply { update(session("first")) }
        val owner = sessions.capture()
        val sync = PlaybackProgressSync(sessions)
        val pending = CompletableDeferred<Unit>()
        val report = launch(start = CoroutineStart.UNDISPATCHED) { sync.report(owner) { pending.await() } }
        val read = async(start = CoroutineStart.UNDISPATCHED) { sync.awaitReports(owner) }
        assertFalse(read.isCompleted)

        report.cancel()
        report.join()
        read.await()
        assertTrue(read.isCompleted)
    }

    @Test
    fun anotherAccountDoesNotWaitForTheOldAccountAndDropsItsQueuedReports() = runTest {
        val sessions = SessionHolder().apply { update(session("first")) }
        val oldOwner = sessions.capture()
        val sync = PlaybackProgressSync(sessions)
        val pending = CompletableDeferred<Unit>()
        val report = launch(start = CoroutineStart.UNDISPATCHED) { sync.report(oldOwner) { pending.await() } }
        var staleWriteRan = false
        val staleWrite = launch(start = CoroutineStart.UNDISPATCHED) { sync.report(oldOwner) { staleWriteRan = true } }

        sessions.update(session("second"))
        val read = async(start = CoroutineStart.UNDISPATCHED) { sync.awaitReports(sessions.capture()) }
        assertTrue(read.isCompleted)
        assertFalse(report.isCompleted)

        pending.complete(Unit)
        report.join()
        staleWrite.join()
        assertFalse(staleWriteRan)
    }

    @Test
    fun failedReportsReleaseTheQueue() = runTest {
        val sessions = SessionHolder().apply { update(session("first")) }
        val owner = sessions.capture()
        val sync = PlaybackProgressSync(sessions)
        val pending = CompletableDeferred<Unit>()
        val failed = async(start = CoroutineStart.UNDISPATCHED) {
            runCatching { sync.report(owner) { pending.await(); error("fixture failure") } }
        }
        val read = async(start = CoroutineStart.UNDISPATCHED) { sync.awaitReports(owner) }
        assertFalse(read.isCompleted)

        pending.complete(Unit)
        runCurrent()
        assertTrue(failed.await().isFailure)
        read.await()
    }

    private fun session(userId: String) = Session("https://fixture.example", "fixture-token", userId, userId, "Fixture", "device")
}
