package com.novum.tv.data.repository

import com.novum.tv.core.dispatcher.DispatcherProvider
import com.novum.tv.core.error.NovumError
import com.novum.tv.core.result.NovumResult
import com.novum.tv.data.remote.emby.SessionHolder
import com.novum.tv.data.remote.uhd.UhdMediaId
import com.novum.tv.data.remote.uhd.UhdNowClient
import com.novum.tv.data.session.ServiceKind
import com.novum.tv.data.session.Session
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

class UhdFeaturesRepositoryTest {
    @Test
    fun queuedFeatureLoadsLeaveTheCallerFreeAndMapLargeCalendarResponsesOnTheWorker() = runBlocking {
        val queued = HoldingDispatcher()
        val fixture = Fixture(queued)
        try {
            val load = async(start = CoroutineStart.UNDISPATCHED) { fixture.repository.calendar(1) }
            // A main-dispatched caller can return to its event loop while data work waits.
            assertFalse(load.isCompleted)
            assertTrue(fixture.requests.isEmpty())
            val keyHandled = async { "down" }
            assertEquals("down", withTimeout(5_000) { keyHandled.await() })

            Executors.newSingleThreadExecutor { Thread(it, "fixture-calendar-worker") }
                .asCoroutineDispatcher().use { worker ->
                    queued.releaseTo(worker)
                    val calendar = (withTimeout(5_000) { load.await() } as NovumResult.Success).value
                    assertEquals(1000, calendar.entries.size)
                    assertEquals(1000L, calendar.counts[1])
                    assertEquals(UhdMediaId.encode("tv", "show-999"), calendar.entries.last().media.id)
                    assertEquals("https://fixture.example/poster/999", calendar.entries.last().media.imageUrl)
                    assertTrue(queued.threads.isNotEmpty())
                    assertEquals(setOf("fixture-calendar-worker"), queued.threads.toSet())
                }
        } finally { fixture.close() }
    }

    @Test
    fun cancellingAQueuedFeatureLoadDoesNotStartRequestsOrBecomeAnErrorResult() = runBlocking {
        val queued = HoldingDispatcher()
        val fixture = Fixture(queued)
        try {
            val load = async(start = CoroutineStart.UNDISPATCHED) { fixture.repository.calendar(1) }
            load.cancel()
            queued.releaseTo(Dispatchers.Unconfined)
            assertTrue(runCatching { load.await() }.exceptionOrNull() is CancellationException)
            assertTrue(fixture.requests.isEmpty())
        } finally { fixture.close() }
    }

    @Test
    fun queuedFeatureLoadsCannotUseTheNextLoginsIdentity() = runBlocking {
        val queued = HoldingDispatcher()
        val fixture = Fixture(queued)
        try {
            val calendar = async(start = CoroutineStart.UNDISPATCHED) { fixture.repository.calendar(1) }
            val libraries = async(start = CoroutineStart.UNDISPATCHED) { fixture.repository.librarySettings() }
            fixture.sessions.update(Session("https://next.example", "next-token", "", "", "", "device", ServiceKind.UhdNow))
            queued.releaseTo(Dispatchers.Unconfined)
            assertTrue((calendar.await() as NovumResult.Failure).error is NovumError.Unauthorized)
            assertTrue((libraries.await() as NovumResult.Failure).error is NovumError.Unauthorized)
            assertTrue(fixture.requests.isEmpty())
        } finally { fixture.close() }
    }

    private class Fixture(private val worker: CoroutineDispatcher) {
        val sessions = SessionHolder().apply {
            update(Session("https://fixture.example", "fixture-token", "", "", "", "device", ServiceKind.UhdNow))
        }
        val requests = CopyOnWriteArrayList<Request>()
        private val rows = (0 until 1000).joinToString(",") { index ->
            """{"id":"show-$index","type":"tv","title":"Title $index","poster_url":"/poster/$index"}"""
        }
        private val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request
            val data = when {
                request.url.encodedPath.endsWith("/me/library") ->
                    """{"collections":[],"preferences":{"mode":"normal","normal_collection_ids":null}}"""
                request.url.encodedPath.endsWith("/calendar/days") -> """[{"weekday":1,"total":1000}]"""
                request.url.encodedPath.endsWith("/calendar/items") -> """{"items":[$rows]}"""
                else -> error("Unexpected feature endpoint")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("fixture")
                .body("""{"ok":true,"data":$data}""".toResponseBody("application/json".toMediaType())).build()
        }.build()
        private val client = UhdNowClient(Json, sessions, http)
        val repository = UhdFeaturesRepository(client, sessions, UhdLibraryModeStore(client, sessions),
            object : DispatcherProvider {
                override val default = worker
                override val io = Dispatchers.IO
                override val main = Dispatchers.Unconfined
            })
        fun close() {
            (worker as? HoldingDispatcher)?.releaseTo(Dispatchers.Unconfined)
            http.dispatcher.cancelAll()
            http.dispatcher.executorService.shutdown()
            http.connectionPool.evictAll()
        }
    }

    /** Holds the initial dispatch, then delegates every continuation to a real worker. */
    private class HoldingDispatcher : CoroutineDispatcher() {
        private val initial = mutableListOf<Pair<CoroutineContext, Runnable>>()
        private var delegate: CoroutineDispatcher? = null
        val threads = CopyOnWriteArrayList<String>()
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            val target = synchronized(this) {
                delegate.also { if (it == null) initial += context to block }
            } ?: return
            execute(target, context, block)
        }
        fun releaseTo(worker: CoroutineDispatcher) {
            val tasks = synchronized(this) {
                delegate = worker
                initial.toList().also { initial.clear() }
            }
            tasks.forEach { (context, block) -> execute(worker, context, block) }
        }
        private fun execute(worker: CoroutineDispatcher, context: CoroutineContext, block: Runnable) {
            val tracked = Runnable { threads += Thread.currentThread().name; block.run() }
            if (worker.isDispatchNeeded(context)) worker.dispatch(context, tracked) else tracked.run()
        }
    }
}
