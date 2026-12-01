package com.novum.tv.data.repository

import com.novum.tv.core.dispatcher.DispatcherProvider
import com.novum.tv.core.result.NovumResult
import com.novum.tv.data.remote.danmu.DanmuClient
import com.novum.tv.data.remote.emby.SessionHolder
import com.novum.tv.data.session.Session
import com.novum.tv.testing.FakeMediaStrings
import com.novum.tv.testing.NoopNovumLogger
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Requests only target an ephemeral loopback server with a synthetic session. */
class DefaultDanmuRepositoryTest {
    @Test
    fun everyResponseIsParsedOnTheDefaultDispatcher() = runBlocking {
        withServer { server ->
            Executors.newSingleThreadExecutor { Thread(it, "fixture-danmu-parser") }
                .asCoroutineDispatcher().use { worker ->
                    val threads = CopyOnWriteArrayList<String>()
                    val parser = object : CoroutineDispatcher() {
                        override fun dispatch(context: CoroutineContext, block: Runnable) {
                            worker.dispatch(context) {
                                threads += Thread.currentThread().name
                                block.run()
                            }
                        }
                    }
                    val repository = repository(server, parser)

                    assertTrue(repository.match("fixture.mkv") is NovumResult.Success)
                    assertTrue(repository.searchAnime("fixture") is NovumResult.Success)
                    assertTrue(repository.episodes("fixture") is NovumResult.Success)
                    val result = repository.comments("fixture") as NovumResult.Success

                    assertEquals(listOf(1_000L, 20_000L), result.value.map { it.timeMs })
                    assertEquals(List(4) { "fixture-danmu-parser" }, threads.toList())
                }
        }
    }

    @Test
    fun cancellationWhileParsingIsQueuedStillPropagatesToTheCaller() = runBlocking {
        withServer { server ->
            val ready = CountDownLatch(1)
            val queued = AtomicReference<Runnable>()
            val parser = object : CoroutineDispatcher() {
                override fun dispatch(context: CoroutineContext, block: Runnable) {
                    queued.set(block)
                    ready.countDown()
                }
            }
            val pending = async { repository(server, parser).comments("fixture") }
            try {
                withContext(Dispatchers.IO) {
                    assertTrue("Parsing was not dispatched", ready.await(5, TimeUnit.SECONDS))
                }
                pending.cancel()
                queued.getAndSet(null)?.run()

                assertTrue(runCatching { pending.await() }.exceptionOrNull() is CancellationException)
            } finally {
                pending.cancel()
                queued.getAndSet(null)?.run()
            }
        }
    }

    @Test
    fun requestsAppendEveryEndpointBeforeTheProxyRoutingQuery() = runBlocking {
        val requests = CopyOnWriteArrayList<URI>()
        withServer(requests) { server ->
            val repository = repository(server, Dispatchers.Default, "/proxy/emby/?route=one%2Ftwo#section")
            val keyword = "fixture +&?#"
            val id = "episode/id ?#"
            assertTrue(repository.match("fixture.mkv") is NovumResult.Success)
            assertTrue(repository.searchAnime(keyword) is NovumResult.Success)
            assertTrue(repository.episodes(id) is NovumResult.Success)
            assertTrue(repository.comments(id) is NovumResult.Success)

            val prefix = "/proxy/emby/api/v1/danmu/fixture-token/api/v2"
            assertEquals(listOf(
                "$prefix/match", "$prefix/search/anime",
                "$prefix/bangumi/episode%2Fid%20%3F%23", "$prefix/comment/episode%2Fid%20%3F%23",
            ), requests.map { it.rawPath })
            val urls = requests.map { ("http://127.0.0.1" + it.toString()).toHttpUrl() }
            assertTrue(urls.all { it.queryParameter("route") == "one/two" && it.fragment == null })
            assertEquals(keyword, urls[1].queryParameter("keyword"))
            assertEquals("json", urls[3].queryParameter("format"))
        }
    }

    private fun repository(
        server: HttpServer,
        parser: CoroutineDispatcher,
        serverSuffix: String = "",
    ): DefaultDanmuRepository {
        val holder = SessionHolder().apply {
            update(Session(
                server = "http://127.0.0.1:${server.address.port}$serverSuffix",
                token = "fixture-token",
                userId = "fixture-user",
                userName = "Fixture",
                serverName = "Fixture",
                deviceId = "fixture-device",
            ))
        }
        return DefaultDanmuRepository(
            client = DanmuClient(Json, holder),
            mediaStrings = FakeMediaStrings,
            logger = NoopNovumLogger,
            dispatchers = object : DispatcherProvider {
                override val default = parser
                override val io = Dispatchers.IO
                override val main = Dispatchers.Unconfined
            },
        )
    }

    private suspend fun withServer(
        requests: MutableList<URI> = CopyOnWriteArrayList(),
        block: suspend (HttpServer) -> Unit,
    ) {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            requests += exchange.requestURI
            val response = when {
                "/comment/" in exchange.requestURI.path ->
                    """{"comments":[{"p":"20,1,16777215","m":"later"},{"p":"1,1,16777215","m":"earlier"}]}"""
                "/bangumi/" in exchange.requestURI.path -> """{"bangumi":{"episodes":[]}}"""
                "/search/" in exchange.requestURI.path -> """{"animes":[]}"""
                else -> """{"isMatched":false}"""
            }.toByteArray()
            exchange.requestBody.use { it.readBytes() }
            exchange.responseHeaders.set("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, response.size.toLong())
            exchange.responseBody.use { it.write(response) }
            exchange.close()
        }
        server.start()
        try {
            block(server)
        } finally {
            server.stop(0)
        }
    }
}
