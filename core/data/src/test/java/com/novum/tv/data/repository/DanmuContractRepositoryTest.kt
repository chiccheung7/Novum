package com.novum.tv.data.repository

import com.novum.tv.core.dispatcher.DispatcherProvider
import com.novum.tv.core.error.NovumError
import com.novum.tv.core.log.NovumLogger
import com.novum.tv.core.result.NovumResult
import com.novum.tv.data.remote.danmu.DanmuClient
import com.novum.tv.data.remote.emby.SessionHolder
import com.novum.tv.data.session.Session
import com.novum.tv.testing.FakeMediaStrings
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DanmuContractRepositoryTest {
    @Test
    fun contractStatusesUseLocalMessagesWithoutChangingTheMediaSessionOrLoggingTheRequest() = runBlocking {
        for (code in listOf(401, 403, 404, 429, 502, 503, 504)) {
            withServer(code, "{\"message\":\"$PRIVATE_URL\"}", retryAfter = "17") { server, _ ->
                val holder = holder(server)
                val identity = holder.capture()
                val logger = RecordingLogger()
                val result = repository(holder, logger).searchAnime("fixture") as NovumResult.Failure
                val error = result.error as NovumError.Server
                assertEquals(code, error.code)
                assertEquals(
                    if (code == 429) FakeMediaStrings.danmuRateLimited(17L) else FakeMediaStrings.danmuHttpError(code),
                    error.message,
                )
                assertEquals(identity, holder.capture())
                assertTrue(logger.messages.single().contains("HTTP $code"))
                assertTrue(logger.throwables.all { it == null })
                assertFalse(logger.messages.joinToString().contains("fixture-token"))
                assertFalse(logger.messages.joinToString().contains("http"))
                assertFalse(error.message.orEmpty().contains(PRIVATE_URL))
            }
        }
    }

    @Test
    fun retryAfterAppliesToMatchSearchEpisodesAndCommentsWithoutMoreNetworkRequests() = runBlocking {
        withServer(429, "{}", retryAfter = "120") { server, calls ->
            val repository = repository(holder(server), RecordingLogger())
            val results = listOf(
                repository.searchAnime("fixture"), repository.match("fixture.mkv"),
                repository.episodes("fixture"), repository.comments("fixture"), repository.searchAnime("again"),
            )
            assertEquals(1, calls.get())
            results.forEach { result ->
                val error = (result as NovumResult.Failure).error as NovumError.Server
                assertEquals(429, error.code)
                assertTrue(error.message.orEmpty().contains("秒"))
            }
        }
    }

    @Test
    fun malformedResponsesDoNotRetainOrLogTheOriginalParserException() = runBlocking {
        withServer(200, "not-json $PRIVATE_URL") { server, _ ->
            val logger = RecordingLogger()
            val result = repository(holder(server), logger).searchAnime("fixture") as NovumResult.Failure
            assertTrue(result.error is NovumError.Parse)
            assertNull((result.error as NovumError.Parse).cause)
            assertTrue(logger.throwables.all { it == null })
            assertFalse(logger.messages.joinToString().contains("fixture-token"))
            assertFalse(logger.messages.joinToString().contains("http"))
        }
    }

    @Test
    fun cancellingAnInFlightHttpRequestPropagatesWithoutFailureLogs() = runBlocking {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        withServer(200, "{\"animes\":[]}", entered = entered, release = release) { server, _ ->
            val logger = RecordingLogger()
            val pending = async { repository(holder(server), logger).searchAnime("fixture") }
            try {
                withContext(Dispatchers.IO) { assertTrue(entered.await(5, TimeUnit.SECONDS)) }
                pending.cancel()
                assertTrue(runCatching { pending.await() }.exceptionOrNull() is CancellationException)
                assertTrue(logger.messages.isEmpty())
            } finally {
                pending.cancel()
                release.countDown()
            }
        }
    }

    @Test
    fun missingDanmuCredentialsRemainLocalInsteadOfProducingUnauthorized() = runBlocking {
        val result = repository(SessionHolder(), RecordingLogger()).searchAnime("fixture") as NovumResult.Failure
        assertEquals(NovumError.Server(401, FakeMediaStrings.danmuHttpError(401)), result.error)
    }

    private fun holder(server: HttpServer) = SessionHolder().apply {
        update(Session(
            server = "http://127.0.0.1:${server.address.port}", token = "fixture-token",
            userId = "fixture-user", userName = "Fixture", serverName = "Fixture", deviceId = "fixture-device",
        ))
    }

    private fun repository(holder: SessionHolder, logger: NovumLogger) = DefaultDanmuRepository(
        client = DanmuClient(Json, holder), mediaStrings = FakeMediaStrings, logger = logger,
        dispatchers = object : DispatcherProvider {
            override val default = Dispatchers.Default
            override val io = Dispatchers.IO
            override val main = Dispatchers.Unconfined
        },
    )

    private suspend fun withServer(
        code: Int,
        body: String,
        retryAfter: String? = null,
        entered: CountDownLatch? = null,
        release: CountDownLatch? = null,
        block: suspend (HttpServer, AtomicInteger) -> Unit,
    ) {
        val calls = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            calls.incrementAndGet()
            exchange.requestBody.use { it.readBytes() }
            entered?.countDown()
            release?.await(5, TimeUnit.SECONDS)
            try {
                exchange.responseHeaders.set("Content-Type", "application/json")
                retryAfter?.let { exchange.responseHeaders.set("Retry-After", it) }
                val bytes = body.toByteArray()
                exchange.sendResponseHeaders(code, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            } finally { exchange.close() }
        }
        server.start()
        try { block(server, calls) } finally { release?.countDown(); server.stop(0) }
    }

    private class RecordingLogger : NovumLogger {
        val messages = CopyOnWriteArrayList<String>()
        val throwables = CopyOnWriteArrayList<Throwable?>()
        override val isEnabled = true
        override fun d(tag: String, message: String) { messages += message }
        override fun w(tag: String, message: String, throwable: Throwable?) {
            messages += message
            throwables += throwable
        }
        override fun e(tag: String, message: String, throwable: Throwable?) = w(tag, message, throwable)
    }
}

private const val PRIVATE_URL = "https://fixture.invalid/api/v1/danmu/fixture-token/api/v2/search/anime"
