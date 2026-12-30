package com.novum.tv.ui.component

import android.content.Context
import android.graphics.Color
import android.os.Looper
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import coil3.ColorImage
import coil3.EventListener
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.Uri
import coil3.annotation.DelicateCoilApi
import coil3.annotation.ExperimentalCoilApi
import coil3.decode.DataSource
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.request.ImageRequest
import coil3.size.Size
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(DelicateCoilApi::class, ExperimentalCoilApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NovumBackdropImageTest {
    @get:Rule val composeRule = createComposeRule()

    private lateinit var original: ImageLoader
    private lateinit var loader: ImageLoader
    private val requests = CopyOnWriteArrayList<ImageRequest>()
    private val fetches = CopyOnWriteArrayList<String>()
    private val returns = CopyOnWriteArrayList<String>()
    private val cancellations = CopyOnWriteArrayList<String>()
    private val settled = CopyOnWriteArrayList<String?>()
    private val failures = CopyOnWriteArrayList<String>()
    private val holds = ConcurrentHashMap<String, CompletableDeferred<Unit>>()
    private val nonCancellable = ConcurrentHashMap.newKeySet<String>()

    @Before
    fun installLocalFetcher() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        original = SingletonImageLoader.get(context)
        loader = ImageLoader.Builder(context)
            .mainCoroutineContext(Dispatchers.Unconfined)
            .components {
                add(Fetcher.Factory<Uri> { data, _, _ ->
                    val url = data.toString()
                    if (!url.startsWith("fixture://")) null else Fetcher {
                        fetches += url
                        holds[url]?.let { gate ->
                            if (url in nonCancellable) withContext(NonCancellable) { gate.await() }
                            else gate.await()
                        }
                        returns += url
                        ImageFetchResult(ColorImage(if (url.contains("green")) Color.GREEN else Color.RED, 64, 64),
                            false, DataSource.DISK)
                    }
                })
            }
            .eventListener(object : EventListener() {
                override fun onStart(request: ImageRequest) { requests += request }
                override fun onCancel(request: ImageRequest) { cancellations += request.data.toString() }
            })
            .build()
        SingletonImageLoader.setUnsafe(loader)
    }

    @After
    fun restoreLoader() {
        holds.values.forEach { it.complete(Unit) }
        SingletonImageLoader.setUnsafe(original)
        loader.shutdown()
    }

    @Test
    fun anInitiallyPausedBackdropStartsOnlyTheLatestImageAfterItIsEnabled() {
        val url = mutableStateOf("fixture://red")
        val enabled = mutableStateOf(false)
        show(url, enabled)
        composeRule.mainClock.advanceTimeBy(1_000)
        composeRule.runOnIdle {
            assertTrue(requests.isEmpty())
            assertTrue(settled.isEmpty())
            url.value = "fixture://green"
        }
        composeRule.waitForIdle()
        assertTrue(requests.isEmpty())
        composeRule.runOnIdle { enabled.value = true }
        awaitSettled("fixture://green")
        assertEquals(listOf("fixture://green"), requests.map { it.data.toString() })
        assertEquals(Color.GREEN, pixel())
    }

    @Test
    fun aCancelledLateImageCannotReplaceTheNewImageOrNotifyItsCompletion() {
        val oldUrl = "fixture://pending-red"
        val old = CompletableDeferred<Unit>().also { holds[oldUrl] = it }
        nonCancellable += oldUrl
        val url = mutableStateOf(oldUrl)
        val enabled = mutableStateOf(true)
        show(url, enabled)
        awaitEvent { oldUrl in fetches }
        composeRule.runOnIdle { enabled.value = false }
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            url.value = "fixture://green"
            enabled.value = true
        }
        awaitSettled("fixture://green")
        composeRule.runOnIdle { old.complete(Unit) }
        awaitEvent { oldUrl in returns }
        composeRule.mainClock.advanceTimeBy(1_000)
        composeRule.waitForIdle()
        assertEquals(Color.GREEN, pixel())
        assertEquals(listOf("fixture://green"), settled.filterNotNull())
        assertTrue(failures.isEmpty())
    }

    @Test
    fun pausingAnInflightLoadCancelsItAndResumingRestartsTheSameUrl() {
        val value = "fixture://pending-green"
        val gate = CompletableDeferred<Unit>().also { holds[value] = it }
        val enabled = mutableStateOf(true)
        show(mutableStateOf(value), enabled)
        awaitEvent { value in fetches }
        composeRule.runOnIdle { enabled.value = false }
        awaitEvent { value in cancellations }
        composeRule.runOnIdle { gate.complete(Unit) }
        assertTrue(settled.filterNotNull().isEmpty())
        composeRule.runOnIdle { enabled.value = true }
        awaitSettled(value)
        assertEquals(2, requests.size)
        assertEquals(Color.GREEN, pixel())
    }

    @Test
    fun pausingDuringACrossfadeLetsItFinishAndSameImageResumeDoesNotReload() {
        val value = "fixture://green"
        val enabled = mutableStateOf(true)
        composeRule.mainClock.autoAdvance = false
        show(mutableStateOf(value), enabled, fadeMillis = 10_000)
        awaitEvent { value in returns }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.runOnIdle { enabled.value = false }
        composeRule.mainClock.advanceTimeBy(11_000)
        composeRule.waitForIdle()
        assertEquals(listOf(value), settled.filterNotNull())
        assertEquals(Color.GREEN, pixel())
        composeRule.runOnIdle { enabled.value = true }
        composeRule.mainClock.advanceTimeBy(11_000)
        composeRule.waitForIdle()
        assertEquals(1, requests.size)
        assertEquals(listOf(value), settled.filterNotNull())
    }

    @Test
    fun changingWindowSizeReloadsTheSameUrlWithTheSharedBackdropDimensions() {
        val value = "fixture://green"
        val windowSize = mutableStateOf(IntSize(960, 540))
        show(mutableStateOf(value), windowSize = windowSize)
        awaitSettled(value)
        composeRule.runOnIdle { windowSize.value = IntSize(1280, 720) }
        awaitEvent { requests.size == 2 }
        composeRule.mainClock.advanceTimeBy(1_000)
        composeRule.waitForIdle()
        assertEquals(listOf(IntSize(960, 540), IntSize(1280, 720)).map {
            val size = backdropRequestSize(it, Density(1f))
            Size(size.width, size.height)
        }, requests.map { request -> runBlocking { request.sizeResolver.size() } })
        assertEquals(listOf(value, value), settled.filterNotNull())
        assertEquals(Color.GREEN, pixel())
    }

    @Test
    fun anOlderCrossfadeCannotNotifySettledAfterANewerRequestHasStarted() {
        val nextUrl = "fixture://pending-green"
        val gate = CompletableDeferred<Unit>().also { holds[nextUrl] = it }
        val url = mutableStateOf("fixture://red")
        composeRule.mainClock.autoAdvance = false
        show(url, fadeMillis = 10_000)
        awaitEvent { "fixture://red" in returns }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.runOnIdle { url.value = nextUrl }
        awaitEvent { nextUrl in fetches }
        composeRule.mainClock.advanceTimeBy(11_000)
        composeRule.waitForIdle()
        assertTrue("Only the latest requested background may finish Home's loading handoff",
            settled.filterNotNull().isEmpty())
        composeRule.runOnIdle { gate.complete(Unit) }
        awaitEvent { nextUrl in returns }
        composeRule.mainClock.advanceTimeBy(11_000)
        composeRule.waitForIdle()
        assertEquals(listOf(nextUrl), settled.filterNotNull())
        assertEquals(Color.GREEN, pixel())
    }

    @Test
    fun returningToTheDisplayedImageAfterItsSuppressedFadeCompletesRestoresTheSettledHandoff() {
        val originalUrl = "fixture://red"
        val pendingUrl = "fixture://pending-green"
        holds[pendingUrl] = CompletableDeferred()
        val url = mutableStateOf(originalUrl)
        composeRule.mainClock.autoAdvance = false
        show(url, fadeMillis = 10_000)
        awaitEvent { originalUrl in returns }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.runOnIdle { url.value = pendingUrl }
        awaitEvent { pendingUrl in fetches }
        composeRule.mainClock.advanceTimeBy(11_000)
        composeRule.waitForIdle()
        assertTrue(settled.filterNotNull().isEmpty())

        composeRule.runOnIdle { url.value = originalUrl }
        composeRule.mainClock.advanceTimeByFrame()
        awaitEvent { originalUrl in settled }
        assertEquals("The retained image restores handoff without another decode",
            listOf(originalUrl, pendingUrl), requests.map { it.data.toString() })
        assertEquals(listOf(originalUrl), settled.filterNotNull())
        assertEquals(Color.RED, pixel())
    }

    @Test
    fun aPreviouslySettledUrlMustFinishItsNewLoadBeforeItCanNotifyAgain() {
        val originalUrl = "fixture://red"
        val url = mutableStateOf(originalUrl)
        composeRule.mainClock.autoAdvance = false
        show(url, fadeMillis = 10_000)
        awaitEvent { originalUrl in returns }
        composeRule.mainClock.advanceTimeBy(11_000)
        awaitEvent { originalUrl in settled }
        composeRule.runOnIdle { url.value = "fixture://green" }
        awaitEvent { "fixture://green" in returns }
        composeRule.mainClock.advanceTimeByFrame()

        val reload = CompletableDeferred<Unit>()
        composeRule.runOnIdle {
            loader.memoryCache?.clear()
            holds[originalUrl] = reload
            settled.clear()
            url.value = originalUrl
        }
        awaitEvent { fetches.count { it == originalUrl } == 2 }
        composeRule.mainClock.advanceTimeBy(1_000)
        composeRule.waitForIdle()
        assertTrue("The first display's completion cannot settle a newer in-flight load",
            settled.filterNotNull().isEmpty())
        composeRule.runOnIdle { reload.complete(Unit) }
        awaitEvent { returns.count { it == originalUrl } == 2 }
        composeRule.mainClock.advanceTimeBy(11_000)
        awaitEvent { originalUrl in settled }
        assertEquals(listOf(originalUrl), settled.filterNotNull())
        assertEquals(Color.RED, pixel())
    }

    private fun show(
        url: MutableState<String>,
        enabled: MutableState<Boolean> = mutableStateOf(true),
        windowSize: MutableState<IntSize> = mutableStateOf(IntSize(960, 540)),
        fadeMillis: Int = 300,
    ) {
        composeRule.setContent {
            val originalWindow = LocalWindowInfo.current
            val window = remember(originalWindow) {
                object : WindowInfo by originalWindow {
                    override val containerSize: IntSize get() = windowSize.value
                }
            }
            CompositionLocalProvider(LocalWindowInfo provides window) {
                Box(Modifier.size(320.dp, 180.dp).background(ComposeColor.Black).testTag("backdrop-host")) {
                    NovumBackdropImage(url.value, Modifier.testTag("artwork"), enabled.value, fadeMillis,
                        onFailure = { failures += it }, onSettled = { settled += it })
                }
            }
        }
    }

    private fun awaitSettled(url: String) {
        awaitEvent { url in returns }
        composeRule.mainClock.advanceTimeBy(1_000)
        awaitEvent { url in settled }
    }

    private fun awaitEvent(condition: () -> Boolean) {
        composeRule.waitForIdle()
        composeRule.waitUntil(5_000) {
            if (!composeRule.mainClock.autoAdvance) {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                composeRule.mainClock.advanceTimeByFrame()
            }
            condition()
        }
        composeRule.waitForIdle()
    }

    private fun pixel(): Int {
        val image = composeRule.onNodeWithTag("artwork").captureToImage().asAndroidBitmap()
        return image.getPixel(image.width / 2, image.height / 2)
    }
}
