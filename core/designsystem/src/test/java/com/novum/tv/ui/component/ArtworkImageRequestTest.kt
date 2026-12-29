package com.novum.tv.ui.component

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import coil3.EventListener
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import coil3.decode.DataSource
import coil3.memory.MemoryCache
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.size.Precision
import coil3.size.Scale
import com.novum.tv.ui.theme.NovumTheme
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ArtworkImageRequestTest {
    @get:Rule val composeRule = createComposeRule()
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test fun posterRequestsUseTheSameFillAndInexactPolicyAsAsyncImage() {
        val request = artworkImageRequest(context, "fixture", IntSize(120, 180))
        assertEquals(Scale.FILL, request.scale)
        assertEquals(Precision.INEXACT, request.precision)
    }

    @Test fun uncroppedLogosRetainFitDecoding() {
        for (scale in listOf(ContentScale.Fit, ContentScale.Inside)) {
            assertEquals(Scale.FIT, artworkImageRequest(context, "fixture", null, scale).scale)
        }
    }

    @Test fun backdropPrefetchCanRetainItsExistingExactFitPolicy() {
        val request = artworkImageRequest(context, "fixture", IntSize(1280, 900), ContentScale.Fit, Precision.EXACT)
        assertEquals(Scale.FIT, request.scale)
        assertEquals(Precision.EXACT, request.precision)
    }

    @Test fun wideArtworkPrefetchIsReusedByTheDisplayedPoster() = assertPrefetchReuse(1200, 300)
    @Test fun tallArtworkPrefetchIsReusedByTheDisplayedPoster() = assertPrefetchReuse(300, 1200)

    @OptIn(DelicateCoilApi::class)
    private fun assertPrefetchReuse(width: Int, height: Int) {
        val file = File.createTempFile("novum-artwork-", ".png", context.cacheDir)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        bitmap.recycle()
        val results = CopyOnWriteArrayList<DataSource>()
        val failures = CopyOnWriteArrayList<Throwable>()
        val original = SingletonImageLoader.get(context)
        val loader = ImageLoader.Builder(context)
            .memoryCache { MemoryCache.Builder().maxSizeBytes(8L * 1024 * 1024).build() }
            .eventListener(object : EventListener() {
                override fun onSuccess(request: ImageRequest, result: SuccessResult) { results += result.dataSource }
                override fun onError(request: ImageRequest, result: ErrorResult) { failures += result.throwable }
            })
            .build()
        SingletonImageLoader.setUnsafe(loader)
        try {
            val url = file.toURI().toString()
            runBlocking { flowOf(listOf(url)).prefetchImages(context, IntSize(120, 180)) }
            assertTrue(failures.joinToString { it.stackTraceToString() }, results.size == 1)
            var displayed = false
            composeRule.setContent {
                NovumTheme {
                    NovumImage(url, null, Modifier.size(120.dp, 180.dp), requestSize = IntSize(120, 180),
                        onLoadState = { displayed = it })
                }
            }
            composeRule.waitUntil(timeoutMillis = 5_000) { displayed }
            assertEquals(2, results.size)
            assertEquals(DataSource.MEMORY_CACHE, results.last())
        } finally {
            SingletonImageLoader.setUnsafe(original)
            loader.shutdown()
            file.delete()
        }
    }
}
