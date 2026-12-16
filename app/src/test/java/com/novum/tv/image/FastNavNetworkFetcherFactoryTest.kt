package com.novum.tv.image

import android.content.Context
import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import coil3.ImageLoader
import coil3.Uri
import coil3.annotation.DelicateCoilApi
import coil3.annotation.ExperimentalCoilApi
import coil3.asImage
import coil3.decode.DataSource
import coil3.decode.DecodeResult
import coil3.decode.Decoder
import coil3.decode.ImageSource
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.fetch.SourceFetchResult
import coil3.memory.MemoryCache
import coil3.request.ImageRequest
import coil3.request.Options
import coil3.request.SuccessResult
import coil3.toUri
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okio.Buffer
import okio.FileSystem
import okio.ForwardingSource
import okio.buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(DelicateCoilApi::class, ExperimentalCoilApi::class, ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FastNavNetworkFetcherFactoryTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun cachedImageBypassesTheFastNavigationGateAndFetcher() = runBlocking {
        var navigating = false
        var fetches = 0
        var waits = 0
        val gate = FastNavNetworkFetcherFactory(
            delegate = Fetcher.Factory<Uri> { _, _, _ ->
                Fetcher {
                    fetches++
                    ImageFetchResult(Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).asImage(),
                        isSampled = false, dataSource = DataSource.NETWORK)
                }
            },
            awaitIdle = { check(!navigating) { "A cached image must not wait for scrolling" }; waits++ },
        )
        val loader = loader(gate)
        try {
            val request = ImageRequest.Builder(context).data("https://example.test/poster.png")
                .size(16, 16).memoryCacheKey("poster-fixture").build()
            assertTrue(loader.execute(request) is SuccessResult)
            assertEquals(1, fetches)
            val previousWaits = waits
            navigating = true
            val cached = loader.execute(request) as SuccessResult
            assertEquals(DataSource.MEMORY_CACHE, cached.dataSource)
            assertEquals(1, fetches)
            assertEquals(previousWaits, waits)
        } finally { loader.shutdown() }
    }

    @Test
    fun cacheMissWaitsWithoutStartingTheDelegate() = runTest {
        val idle = CompletableDeferred<Unit>()
        var fetched = false
        val gate = FastNavNetworkFetcherFactory(
            Fetcher.Factory<Uri> { _, _, _ -> Fetcher { fetched = true; null } },
            awaitIdle = { idle.await() },
        )
        val loader = loader(gate)
        try {
            val pending = async {
                gate.create("https://example.test/miss.png".toUri(), Options(context), loader)!!.fetch()
            }
            runCurrent()
            assertFalse(fetched)
            idle.complete(Unit)
            pending.await()
            assertTrue(fetched)
        } finally { loader.shutdown() }
    }

    @Test
    fun cancellationReleasesFetchPermitsForTheNextRequest() = runTest {
        var active = 0
        var started = 0
        val gate = FastNavNetworkFetcherFactory(
            Fetcher.Factory<Uri> { _, _, _ -> Fetcher {
                active++
                started++
                try { awaitCancellation() } finally { active-- }
            } },
            awaitIdle = {}, concurrency = 2,
        )
        val loader = loader(gate)
        try {
            val requests = List(5) { index -> async {
                gate.create("https://example.test/$index.png".toUri(), Options(context), loader)!!.fetch()
            } }
            runCurrent()
            assertEquals(2, active)
            assertEquals(2, started)
            requests.forEach { it.cancel() }
            requests.forEach { it.join() }
            assertEquals(0, active)
            val next = async {
                gate.create("https://example.test/next.png".toUri(), Options(context), loader)!!.fetch()
            }
            runCurrent()
            assertEquals(3, started)
            next.cancelAndJoin()
            assertEquals(0, active)
        } finally { loader.shutdown() }
    }

    @Test
    fun responseArrivingDuringNavigationWaitsBeforeCoilDecodesIt() = runTest {
        val responseReady = CompletableDeferred<Unit>()
        val navigationEnded = CompletableDeferred<Unit>()
        var navigating = false
        var decoded = false
        val source = TrackingImageSource()
        val gate = FastNavNetworkFetcherFactory(
            Fetcher.Factory<Uri> { _, _, _ -> Fetcher {
                responseReady.await()
                SourceFetchResult(source.imageSource, "image/png", DataSource.NETWORK)
            } },
            awaitIdle = { if (navigating) navigationEnded.await() },
        )
        val loader = loader(gate)
        try {
            val request = ImageRequest.Builder(context).data("https://example.test/late-response.png")
                .size(16, 16)
                .decoderFactory(Decoder.Factory { _, _, _ -> Decoder {
                    decoded = true
                    DecodeResult(Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).asImage(), false)
                } })
                .build()
            val pending = async { loader.execute(request) }
            runCurrent()
            navigating = true
            responseReady.complete(Unit)
            runCurrent()
            assertFalse("An in-flight download must not begin decoding during key repeats", decoded)
            assertFalse(source.closed)
            navigationEnded.complete(Unit)
            assertTrue(pending.await() is SuccessResult)
            assertTrue(decoded)
            assertTrue("Coil closes the response after decoding", source.closed)
        } finally { loader.shutdown() }
    }

    @Test
    fun cancellingAResponseWaitingForNavigationClosesItsSourceAndReleasesThePermit() = runTest {
        var waits = 0
        var fetches = 0
        val handoffReached = CompletableDeferred<Unit>()
        val source = TrackingImageSource()
        val gate = FastNavNetworkFetcherFactory(
            Fetcher.Factory<Uri> { _, _, _ -> Fetcher {
                fetches++
                SourceFetchResult(source.imageSource, "image/png", DataSource.DISK)
            } },
            awaitIdle = {
                waits++
                if (waits == 3) {
                    handoffReached.complete(Unit)
                    awaitCancellation()
                }
            },
            concurrency = 1,
        )
        val loader = loader(gate)
        try {
            val pending = async {
                gate.create("https://example.test/disk-hit.png".toUri(), Options(context), loader)!!.fetch()
            }
            handoffReached.await()
            assertEquals(1, fetches)
            assertFalse(source.closed)
            pending.cancelAndJoin()
            assertTrue("An unclaimed disk snapshot must be released on cancellation", source.closed)
            val next = gate.create("https://example.test/next.png".toUri(), Options(context), loader)!!.fetch()
            assertTrue(next is SourceFetchResult)
            assertEquals(2, fetches)
            (next as SourceFetchResult).source.close()
        } finally { loader.shutdown() }
    }

    private class TrackingImageSource {
        var closed = false
        val imageSource = ImageSource(
            source = object : ForwardingSource(Buffer()) {
                override fun close() {
                    closed = true
                    super.close()
                }
            }.buffer(),
            fileSystem = FileSystem.SYSTEM,
        )
    }

    private fun loader(gate: FastNavNetworkFetcherFactory) = ImageLoader.Builder(context)
        .mainCoroutineContext(Dispatchers.Unconfined)
        .coroutineContext(Dispatchers.Unconfined)
        .memoryCache(MemoryCache.Builder().maxSizeBytes(1024L * 1024).build())
        .diskCache(null)
        .components { add(gate) }
        .build()
}
