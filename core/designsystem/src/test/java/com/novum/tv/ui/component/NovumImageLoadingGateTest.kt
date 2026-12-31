package com.novum.tv.ui.component

import android.content.Context
import android.graphics.Color
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import coil3.ColorImage
import coil3.EventListener
import coil3.annotation.ExperimentalCoilApi
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.Uri
import coil3.annotation.DelicateCoilApi
import coil3.decode.DataSource
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.request.ImageRequest
import coil3.request.ErrorResult
import coil3.request.SuccessResult
import com.novum.tv.ui.theme.NovumTheme
import java.util.concurrent.ConcurrentHashMap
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
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Real Coil requests with local, controllable fetchers. No network or account state. */
@OptIn(DelicateCoilApi::class, ExperimentalCoilApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NovumImageLoadingGateTest {
    @get:Rule val composeRule = createComposeRule()

    private lateinit var original: ImageLoader
    private lateinit var loader: ImageLoader
    private val starts = CopyOnWriteArrayList<String>()
    private val fetches = CopyOnWriteArrayList<String>()
    private val cancellations = CopyOnWriteArrayList<String>()
    private val returns = CopyOnWriteArrayList<String>()
    private val holds = ConcurrentHashMap<String, CompletableDeferred<Unit>>()
    private val nonCancellable = ConcurrentHashMap.newKeySet<String>()
    private val callbacks = CopyOnWriteArrayList<String>()
    private val successes = CopyOnWriteArrayList<String>()
    private val failures = CopyOnWriteArrayList<String>()

    @Before
    fun installLocalFetcher() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        original = SingletonImageLoader.get(context)
        loader = ImageLoader.Builder(context)
            // Match the existing cache lifecycle fixture. Robolectric pauses its
            // Android main queue while Compose advances its own test dispatcher.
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
                        check(!url.contains("failure")) { "Synthetic late image failure" }
                        ImageFetchResult(
                            image = ColorImage(if (url.contains("green")) Color.GREEN else Color.RED, 64, 64),
                            isSampled = false,
                            dataSource = DataSource.DISK,
                        )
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
    fun pausedImageCreatesNoCoilRequestUntilEnabled() {
        val enabled = mutableStateOf(false)
        var hostCompositions = 0
        composeRule.setContent {
            SideEffect { hostCompositions++ }
            NovumImage("fixture://red", null, Modifier.size(64.dp).testTag("image"),
                requestSize = IntSize(64, 64), imageLoadEnabled = { enabled.value },
                onLoadState = { callbacks += "loaded:$it" })
        }
        composeRule.onNodeWithTag("image").assertExists()
        composeRule.mainClock.advanceTimeBy(1_000)
        val before = composeRule.runOnIdle {
            assertTrue(starts.isEmpty())
            assertTrue(fetches.isEmpty())
            assertTrue(callbacks.isEmpty())
            enabled.value = true
            hostCompositions
        }
        awaitCallback("loaded:true")
        composeRule.runOnIdle { assertEquals(before, hostCompositions) }
        assertEquals(listOf("fixture://red"), starts)
        assertEquals(listOf("fixture://red"), fetches)
    }

    @Test
    fun pausingASuccessfulImageRetainsItsPixelsAndRequest() {
        val enabled = mutableStateOf(true)
        composeRule.setContent {
            NovumImage("fixture://red", null, Modifier.size(64.dp).testTag("image"),
                requestSize = IntSize(64, 64), imageLoadEnabled = { enabled.value },
                onSettled = { callbacks += "settled:$it" })
        }
        awaitCallback("settled:true")
        val before = pixel()
        assertEquals(Color.RED, before)
        composeRule.runOnIdle { enabled.value = false }
        composeRule.mainClock.advanceTimeBy(1_000)
        assertEquals(before, pixel())
        composeRule.runOnIdle { enabled.value = true }
        composeRule.waitForIdle()
        assertEquals(before, pixel())
        assertEquals(1, starts.size)
        assertEquals(listOf("settled:true"), callbacks)
    }

    @Test
    fun pausingAnUnfinishedRequestCancelsItAndResumingStartsAgain() {
        val url = "fixture://pending-red"
        val hold = CompletableDeferred<Unit>().also { holds[url] = it }
        val enabled = mutableStateOf(true)
        composeRule.setContent {
            NovumImage(url, null, Modifier.size(64.dp).testTag("image"),
                requestSize = IntSize(64, 64), imageLoadEnabled = { enabled.value },
                onLoadState = { callbacks += "loaded:$it" })
        }
        awaitEvent("initial pending fetch") { url in fetches }
        composeRule.runOnIdle { enabled.value = false }
        awaitEvent("paused request cancellation") { url in cancellations }
        composeRule.runOnIdle {
            assertTrue(callbacks.isEmpty())
            hold.complete(Unit)
        }
        composeRule.mainClock.advanceTimeBy(1_000)
        assertTrue(callbacks.isEmpty())
        composeRule.runOnIdle { enabled.value = true }
        awaitCallback("loaded:true")
        assertEquals(2, starts.size)
        assertEquals(2, fetches.size)
        assertEquals(listOf("loaded:true"), callbacks)
    }

    @Test
    fun switchingUrlWhilePausedDoesNotReuseThePreviousSuccess() {
        val url = mutableStateOf("fixture://red")
        val enabled = mutableStateOf(true)
        composeRule.setContent {
            Box(Modifier.size(64.dp).background(ComposeColor.Black).testTag("image")) {
                val shownUrl = url.value
                NovumImage(shownUrl, null, Modifier.size(64.dp), requestSize = IntSize(64, 64),
                    imageLoadEnabled = { enabled.value }, onSettled = { callbacks += "$shownUrl:$it" })
            }
        }
        awaitCallback("fixture://red:true")
        composeRule.runOnIdle { enabled.value = false; url.value = "fixture://green" }
        composeRule.waitForIdle()
        assertEquals(Color.BLACK, pixel())
        assertEquals(listOf("fixture://red"), starts)
        composeRule.runOnIdle { enabled.value = true }
        awaitCallback("fixture://green:true")
        assertEquals(Color.GREEN, pixel())
        assertEquals(listOf("fixture://red", "fixture://green"), starts)
    }

    @Test
    fun aLateSuccessFromADisposedUrlCannotReplaceTheNewImageOrCallBack() = verifyLateResult(false)

    @Test
    fun aLateFailureFromADisposedUrlCannotPublishAFailureCallback() = verifyLateResult(true)

    private fun verifyLateResult(failure: Boolean) {
        val previous = if (failure) "fixture://late-failure" else "fixture://late-red"
        val hold = CompletableDeferred<Unit>().also { holds[previous] = it }
        nonCancellable += previous
        val url = mutableStateOf(previous)
        composeRule.setContent {
            val shownUrl = url.value
            NovumImage(shownUrl, null, Modifier.size(64.dp).testTag("image"),
                requestSize = IntSize(64, 64),
                onLoadState = { callbacks += "load:$shownUrl:$it" },
                onSettled = { callbacks += "settled:$shownUrl:$it" })
        }
        awaitEvent("old URL fetch") { previous in fetches }
        composeRule.runOnIdle { url.value = "fixture://green" }
        awaitCallback("settled:fixture://green:true")
        val before = pixel()
        composeRule.runOnIdle { hold.complete(Unit) }
        awaitEvent("old URL late return") { previous in returns }
        composeRule.mainClock.advanceTimeBy(1_000)
        composeRule.waitForIdle()
        assertEquals(Color.GREEN, before)
        assertEquals(before, pixel())
        assertEquals(listOf("load:fixture://green:true", "settled:fixture://green:true"), callbacks)
    }

    @Test
    fun aPausedCaptionedCardRetainsItsPlaceholderTitleFocusAndClick() = verifyPausedCard(true)

    @Test
    fun aPausedImageOnlyCardRetainsItsPlaceholderFocusAndClick() = verifyPausedCard(false)

    @Test
    fun movingFocusBetweenCaptionedCardsKeepsTheirPendingArtworkRequests() {
        val urls = (0..2).flatMap { listOf("fixture://poster-$it", "fixture://green-logo-$it") }
        urls.forEach { holds[it] = CompletableDeferred() }
        var clicks = 0
        composeRule.setContent {
            NovumTheme {
                Row(Modifier.padding(28.dp)) {
                    repeat(3) { index ->
                        NovumCard(title = "卡片$index", width = 160.dp,
                            imageUrl = "fixture://poster-$index", logoUrl = "fixture://green-logo-$index",
                            onClick = { clicks++ })
                    }
                }
            }
        }
        awaitEvent("all card artwork requests") { fetches.size == urls.size }
        listOf(0, 1, 2, 1, 0, 2).forEach { index ->
            composeRule.onNodeWithContentDescription("卡片$index")
                .performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
            composeRule.waitForIdle()
        }
        composeRule.onNodeWithContentDescription("卡片2").performKeyInput { pressKey(Key.DirectionCenter) }
        composeRule.runOnIdle {
            assertEquals(1, clicks)
            assertEquals(urls.sorted(), starts.sorted())
            assertTrue("Focus changes must retain pending requests", cancellations.isEmpty())
            holds.values.forEach { it.complete(Unit) }
        }
        awaitEvent("all pending artwork successes") { successes.size == urls.size }
        composeRule.onNodeWithContentDescription("卡片2").assertIsFocused().assertIsDisplayed()
        assertEquals(urls.sorted(), starts.sorted())
        assertTrue(cancellations.isEmpty())
    }

    private fun verifyPausedCard(showText: Boolean) {
        val enabled = mutableStateOf(false)
        var clicked = 0
        composeRule.setContent {
            NovumTheme {
                Box(Modifier.padding(28.dp)) {
                    NovumCard(title = "选集卡", width = 160.dp, showText = showText,
                        imageUrl = "fixture://red", logoUrl = "fixture://green-logo",
                        imageLoadEnabled = { enabled.value }, onClick = { clicked++ })
                }
            }
        }
        val card = composeRule.onNodeWithContentDescription("选集卡")
        card.performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused().assertIsDisplayed()
        if (showText) composeRule.onNodeWithText("选集卡").assertIsDisplayed()
        val before = card.captureToImage().asAndroidBitmap()
        assertTrue("The card placeholder remains visible", Color.red(before.getPixel(before.width / 2, before.height / 2)) > 0)
        composeRule.runOnIdle { assertTrue(starts.isEmpty()); enabled.value = true }
        awaitEvent("poster and logo fetches") { fetches.toSet() == setOf("fixture://red", "fixture://green-logo") }
        composeRule.waitForIdle()
        composeRule.runOnIdle { enabled.value = false }
        card.assertIsFocused().assertIsDisplayed().performSemanticsAction(SemanticsActions.OnClick)
        composeRule.runOnIdle { assertEquals(1, clicked) }
        assertEquals(setOf("fixture://red", "fixture://green-logo"), starts.toSet())
    }

    private fun awaitCallback(value: String) {
        awaitEvent("callback $value") { value in callbacks }
    }

    private fun awaitEvent(description: String, condition: () -> Boolean) {
        // Apply the enabled/URL change and dispatch AsyncImage's onRemembered or
        // onForgotten before awaiting its asynchronous Coil event.
        composeRule.waitForIdle()
        try {
            composeRule.waitUntil(5_000, condition)
        } catch (error: Throwable) {
            throw AssertionError("Expected $description, starts=$starts, fetches=$fetches, " +
                "returns=$returns, cancellations=$cancellations, successes=$successes, " +
                "callbacks=$callbacks, failures=$failures", error)
        }
        composeRule.waitForIdle()
    }

    private fun pixel(): Int {
        val bitmap = composeRule.onNodeWithTag("image").captureToImage().asAndroidBitmap()
        return bitmap.getPixel(bitmap.width / 2, bitmap.height / 2)
    }
}
