package com.novum.tv.ui.screen.detail

import android.content.Context
import android.graphics.Color
import android.os.Looper
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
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
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import com.novum.tv.model.Episode
import com.novum.tv.model.MediaDetail
import java.util.concurrent.ConcurrentHashMap
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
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

/** Real Coil requests use controllable local images, without network or account state. */
@OptIn(DelicateCoilApi::class, ExperimentalCoilApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DetailBackdropLoadingTest {
    @get:Rule val composeRule = createComposeRule()

    private lateinit var original: ImageLoader
    private lateinit var loader: ImageLoader
    private val starts = CopyOnWriteArrayList<String>()
    private val fetches = CopyOnWriteArrayList<String>()
    private val cancellations = CopyOnWriteArrayList<String>()
    private val returns = CopyOnWriteArrayList<String>()
    private val successes = CopyOnWriteArrayList<String>()
    private val failures = CopyOnWriteArrayList<String>()
    private val holds = ConcurrentHashMap<String, CompletableDeferred<Unit>>()
    private val nonCancellable = ConcurrentHashMap.newKeySet<String>()

    @Before
    fun installLocalFetcher() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        original = SingletonImageLoader.get(context)
        loader = ImageLoader.Builder(context)
            // Compose and Robolectric drive separate main queues. Use the same
            // controlled loader context as ArtworkCacheLifecycleTest.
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
                        check(!url.contains("failure")) { "Synthetic backdrop failure" }
                        val color = when {
                            url.contains("green") -> Color.GREEN
                            url.contains("blue") -> Color.BLUE
                            else -> Color.RED
                        }
                        ImageFetchResult(ColorImage(color, 64, 64), false, DataSource.DISK)
                    }
                })
            }
            .eventListener(object : EventListener() {
                override fun onStart(request: ImageRequest) { starts += request.data.toString() }
                override fun onCancel(request: ImageRequest) { cancellations += request.data.toString() }
                override fun onSuccess(request: ImageRequest, result: SuccessResult) { successes += request.data.toString() }
                override fun onError(request: ImageRequest, result: ErrorResult) {
                    failures += request.data.toString() + ": " + result.throwable.stackTraceToString()
                }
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
    fun movingEpisodesWhilePausedCreatesNoRequestAndOnlyTheFinalEpisodeLoadsWhenEnabled() {
        val enabled = mutableStateOf(false)
        val focused = mutableStateOf(episode(1, "fixture://first-red"))
        show(focused, enabled)
        composeRule.onNodeWithTag("detail-backdrop").assertDoesNotExist()
        composeRule.mainClock.advanceTimeBy(1_000)
        composeRule.runOnIdle {
            assertTrue(starts.isEmpty())
            assertTrue(fetches.isEmpty())
            focused.value = episode(2, "fixture://second-blue")
        }
        composeRule.mainClock.advanceTimeBy(500)
        composeRule.runOnIdle { focused.value = episode(3, "fixture://final-green") }
        composeRule.mainClock.advanceTimeBy(500)
        composeRule.runOnIdle {
            assertTrue(starts.isEmpty())
            assertTrue(fetches.isEmpty())
            enabled.value = true
        }
        awaitArtwork("fixture://final-green", Color.GREEN)
        assertEquals(listOf("fixture://final-green"), starts)
        assertEquals(listOf("fixture://final-green"), fetches)
    }

    @Test
    fun pausingAndResumingTheDisplayedUrlKeepsItsArtworkWithoutExecutingAnotherRequest() {
        val enabled = mutableStateOf(true)
        val focused = mutableStateOf(episode(1, "fixture://shared-red"))
        show(focused, enabled)
        awaitArtwork("fixture://shared-red", Color.RED)
        val before = pixel()
        composeRule.runOnIdle {
            enabled.value = false
            focused.value = episode(2, "fixture://shared-red")
        }
        composeRule.mainClock.advanceTimeBy(1_000)
        assertEquals(before, pixel())
        composeRule.runOnIdle { enabled.value = true }
        composeRule.mainClock.advanceTimeBy(1_000)
        composeRule.waitForIdle()
        assertEquals(before, pixel())
        assertEquals(listOf("fixture://shared-red"), starts)
        assertEquals(listOf("fixture://shared-red"), fetches)
    }

    @Test
    fun pausingAnUnfinishedRequestCancelsItAndRetainsTheLastDisplayedArtwork() {
        val pending = "fixture://pending-green"
        val gate = CompletableDeferred<Unit>().also { holds[pending] = it }
        val enabled = mutableStateOf(true)
        val focused = mutableStateOf(episode(1, "fixture://red"))
        show(focused, enabled)
        awaitArtwork("fixture://red", Color.RED)
        val before = pixel()
        composeRule.runOnIdle { focused.value = episode(2, pending) }
        awaitEvent("pending request fetch") { pending in fetches }
        assertEquals(before, pixel())
        composeRule.runOnIdle { enabled.value = false }
        awaitEvent("paused request cancellation") { pending in cancellations }
        composeRule.runOnIdle { gate.complete(Unit) }
        composeRule.mainClock.advanceTimeBy(1_000)
        assertEquals(before, pixel())
        assertEquals(listOf("fixture://red", pending), starts)
        composeRule.runOnIdle { enabled.value = true }
        awaitArtwork(pending, Color.GREEN)
        assertEquals(listOf("fixture://red", pending, pending), starts)
        assertEquals(2, fetches.count { it == pending })
    }

    @Test
    fun aCancelledLateSuccessCannotReplaceTheFinalEpisodesArtwork() = verifyLateResult(false)

    @Test
    fun aCancelledLateFailureCannotReplaceTheFinalArtworkOrStartItsFallback() = verifyLateResult(true)

    private fun verifyLateResult(failure: Boolean) {
        val pending = if (failure) "fixture://late-failure-blue" else "fixture://late-blue"
        val gate = CompletableDeferred<Unit>().also { holds[pending] = it }
        nonCancellable += pending
        val enabled = mutableStateOf(true)
        val focused = mutableStateOf(episode(1, "fixture://red"))
        show(focused, enabled)
        awaitArtwork("fixture://red", Color.RED)
        composeRule.runOnIdle { focused.value = episode(2, pending, "fixture://obsolete-fallback-red") }
        awaitEvent("pending request fetch") { pending in fetches }
        composeRule.runOnIdle {
            enabled.value = false
            focused.value = episode(3, "fixture://final-green")
        }
        composeRule.waitForIdle()
        assertEquals(listOf("fixture://red", pending), starts)
        composeRule.runOnIdle { enabled.value = true }
        awaitArtwork("fixture://final-green", Color.GREEN)
        val finalPixel = pixel()
        composeRule.runOnIdle { gate.complete(Unit) }
        awaitEvent("cancelled request late return") { pending in returns }
        composeRule.mainClock.advanceTimeBy(1_000)
        composeRule.waitForIdle()
        assertEquals(finalPixel, pixel())
        assertEquals(listOf("fixture://red", pending, "fixture://final-green"), starts)
    }

    @Test
    fun failedEpisodeSeriesAndDetailImagesFallBackToThePosterInOrder() {
        val enabled = mutableStateOf(true)
        val focused = mutableStateOf(episode(1, "fixture://episode-failure", "fixture://series-failure"))
        show(focused, enabled, detail("fixture://detail-failure", "fixture://poster-green"))
        awaitArtwork("fixture://poster-green", Color.GREEN)
        val expected = listOf("fixture://episode-failure", "fixture://series-failure",
            "fixture://detail-failure", "fixture://poster-green")
        assertEquals(expected, starts)
        assertEquals(expected, fetches)
    }

    @Test
    fun aFailedReplacementKeepsThePreviousArtworkUntilItsFallbackHasLoaded() {
        val fallback = "fixture://fallback-green"
        val gate = CompletableDeferred<Unit>().also { holds[fallback] = it }
        val enabled = mutableStateOf(true)
        val focused = mutableStateOf(episode(1, "fixture://red"))
        show(focused, enabled)
        awaitArtwork("fixture://red", Color.RED)
        val before = pixel()
        composeRule.runOnIdle { focused.value = episode(2, "fixture://replacement-failure", fallback) }
        awaitEvent("replacement fallback fetch") { fallback in fetches }
        assertEquals(before, pixel())
        composeRule.runOnIdle { gate.complete(Unit) }
        awaitArtwork(fallback, Color.GREEN)
        assertEquals(listOf("fixture://red", "fixture://replacement-failure", fallback), starts)
    }

    @Test
    fun pausingNewRequestsDoesNotCancelAnAlreadyDisplayedCrossfade() {
        val enabled = mutableStateOf(true)
        val focused = mutableStateOf(episode(1, "fixture://red"))
        show(focused, enabled)
        awaitArtwork("fixture://red", Color.RED)
        composeRule.mainClock.autoAdvance = false
        composeRule.runOnIdle { focused.value = episode(2, "fixture://green") }
        composeRule.mainClock.advanceTimeByFrame()
        awaitEvent("green image fetch return") { "fixture://green" in returns }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.waitForIdle()
        composeRule.runOnIdle { enabled.value = false }
        composeRule.mainClock.advanceTimeBy(1_000)
        composeRule.waitForIdle()
        assertDominantColor(Color.GREEN)
        assertEquals(listOf("fixture://red", "fixture://green"), starts)
    }

    private fun show(
        focused: MutableState<Episode>,
        enabled: MutableState<Boolean>,
        data: MediaDetail = detail(),
    ) {
        composeRule.setContent {
            Box(Modifier.size(320.dp, 180.dp).background(ComposeColor.Black).testTag("backdrop-host")) {
                DetailBackdrop(data, focused.value, rememberLazyListState(), false, enabled.value)
            }
        }
    }

    private fun awaitArtwork(url: String, color: Int) {
        awaitEvent("artwork fetch return for $url") { url in returns }
        composeRule.waitForIdle()
        composeRule.mainClock.advanceTimeBy(1_000)
        composeRule.waitForIdle()
        assertDominantColor(color)
    }

    private fun awaitEvent(description: String, condition: () -> Boolean) {
        // Commit the episode/enabled update and run LaunchedEffect before
        // waiting for its real asynchronous Coil event.
        composeRule.waitForIdle()
        try {
            composeRule.waitUntil(5_000) {
                if (!composeRule.mainClock.autoAdvance) {
                    // A paused Compose clock also needs Robolectric's main
                    // queue to deliver a newly scheduled recomposition frame.
                    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                    composeRule.mainClock.advanceTimeByFrame()
                }
                condition()
            }
        } catch (error: Throwable) {
            throw AssertionError("Expected $description, starts=$starts, fetches=$fetches, " +
                "returns=$returns, cancellations=$cancellations, successes=$successes, " +
                "failures=$failures", error)
        }
        composeRule.waitForIdle()
    }

    private fun assertDominantColor(expected: Int) {
        val actual = pixel()
        when (expected) {
            Color.RED -> assertTrue("Expected red artwork", Color.red(actual) > Color.green(actual) && Color.red(actual) > Color.blue(actual))
            Color.GREEN -> assertTrue("Expected green artwork", Color.green(actual) > Color.red(actual) && Color.green(actual) > Color.blue(actual))
            else -> error("Unsupported fixture color")
        }
    }

    private fun pixel(): Int {
        val bitmap = composeRule.onNodeWithTag("detail-backdrop").captureToImage().asAndroidBitmap()
        return bitmap.getPixel(bitmap.width * 4 / 5, bitmap.height / 3)
    }

    private fun episode(index: Int, image: String?, seriesWide: String? = null) = Episode(
        id = "episode-$index", title = "第 $index 集", seasonIndex = 1, index = index,
        played = false, progressMs = 0, runtimeMinutes = 45, imageUrl = image,
        seriesWideUrl = seriesWide, overview = null,
    )

    private fun detail(backdrop: String? = null, poster: String? = null) = MediaDetail(
        id = "series", title = "合成剧集", type = "Series", year = null, rating = null,
        officialRating = null, runtimeMinutes = null, overview = null, genres = emptyList(),
        posterUrl = poster, backdropUrl = backdrop, isFavorite = false, played = false,
        resumePositionMs = 0, childCount = 3, premiereDate = null, status = null,
        cast = emptyList(), studios = emptyList(),
    )
}
