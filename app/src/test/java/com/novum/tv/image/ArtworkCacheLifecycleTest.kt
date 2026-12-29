package com.novum.tv.image

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import coil3.EventListener
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import coil3.decode.DataSource
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import com.novum.tv.ui.component.NovumImage
import com.novum.tv.ui.component.NovumFastNav
import com.novum.tv.ui.component.prefetchImages
import com.novum.tv.ui.theme.NovumTheme
import java.io.ByteArrayOutputStream
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okio.Buffer
import okio.Path.Companion.toOkioPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(DelicateCoilApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ArtworkCacheLifecycleTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val temporary = TemporaryFolder()

    @Test fun wideArtworkSurvivesMemoryEvictionAndLoaderRecreationOffline() = verifyCaches(1200, 300)
    @Test fun tallArtworkSurvivesMemoryEvictionAndLoaderRecreationOffline() = verifyCaches(300, 1200)

    private fun verifyCaches(width: Int, height: Int) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val bytes = ByteArrayOutputStream().also {
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
        }.toByteArray()
        bitmap.recycle()
        val results = CopyOnWriteArrayList<DataSource>()
        val failures = CopyOnWriteArrayList<Throwable>()
        val events = CopyOnWriteArrayList<String>()
        val original = SingletonImageLoader.get(context)
        val directory = temporary.newFolder().toOkioPath()
        val http = OkHttpClient()
        val server = MockWebServer()
        fun loader() = ImageLoader.Builder(context)
            .mainCoroutineContext(Dispatchers.Unconfined)
            .memoryCache { MemoryCache.Builder().maxSizeBytes(8L * 1024 * 1024).build() }
            .diskCache { DiskCache.Builder().directory(directory).maxSizeBytes(8L * 1024 * 1024).build() }
            .components { add(FastNavNetworkFetcherFactory(OkHttpNetworkFetcherFactory(callFactory = { http }),
                awaitIdle = { events += "idle start"; NovumFastNav.awaitIdle(); events += "idle end" })) }
            .eventListener(object : EventListener() {
                override fun onStart(request: ImageRequest) { events += "request start" }
                override fun onCancel(request: ImageRequest) { events += "request cancelled" }
                override fun onSuccess(request: ImageRequest, result: SuccessResult) { results += result.dataSource }
                override fun onError(request: ImageRequest, result: ErrorResult) { failures += result.throwable }
            }).build()
        var current = loader()
        SingletonImageLoader.setUnsafe(current)
        try {
            server.enqueue(MockResponse.Builder().addHeader("Content-Type", "image/png")
                .addHeader("Cache-Control", "max-age=86400").body(Buffer().write(bytes)).build())
            server.start()
            val url = server.url("/artwork.png").toString()
            runBlocking { flowOf(listOf(url)).prefetchImages(context, IntSize(120, 180)) }
            assertTrue(failures.joinToString { it.stackTraceToString() }, results == listOf(DataSource.NETWORK))
            assertEquals(1, server.requestCount)
            // No server is available for any subsequent display or prefetch.
            server.close()
            val shown = mutableStateOf<String?>(url)
            val generation = mutableStateOf(0)
            compose.setContent {
                NovumTheme {
                    key(generation.value) {
                        NovumImage(shown.value, null, Modifier.size(120.dp, 180.dp), requestSize = IntSize(120, 180))
                    }
                }
            }
            fun awaitResult(count: Int, source: DataSource) {
                try {
                    compose.waitUntil(5_000L) { results.size >= count || failures.isNotEmpty() }
                } catch (error: Throwable) {
                    throw AssertionError("Expected result $count from $source, received $results, failures $failures, events $events", error)
                }
                assertTrue(failures.joinToString { it.stackTraceToString() }, failures.isEmpty())
                assertEquals(count, results.size)
                assertEquals(source, results.last())
            }
            awaitResult(2, DataSource.MEMORY_CACHE)
            compose.runOnIdle { shown.value = null }
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
            current.memoryCache!!.clear()
            compose.runOnIdle { generation.value++; shown.value = url }
            compose.waitForIdle()
            awaitResult(3, DataSource.DISK)
            compose.runOnIdle { shown.value = null }
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
            current.shutdown()
            current = loader()
            SingletonImageLoader.setUnsafe(current)
            runBlocking { flowOf(listOf(url)).prefetchImages(context, IntSize(120, 180)) }
            assertEquals(listOf(DataSource.NETWORK, DataSource.MEMORY_CACHE, DataSource.DISK, DataSource.DISK), results)
            compose.runOnIdle { generation.value++; shown.value = url }
            compose.waitForIdle()
            awaitResult(5, DataSource.MEMORY_CACHE)
        } finally {
            SingletonImageLoader.setUnsafe(original)
            current.shutdown()
            http.dispatcher.executorService.shutdownNow()
            http.connectionPool.evictAll()
            server.close()
        }
    }
}
