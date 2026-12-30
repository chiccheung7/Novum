@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package com.novum.tv.ui.screen.home

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.test.core.app.ApplicationProvider
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import coil3.asImage
import coil3.decode.DataSource
import coil3.intercept.Interceptor
import coil3.request.ImageResult
import coil3.request.SuccessResult
import com.novum.tv.model.HOME_ROW_RESUME
import com.novum.tv.model.HomeEntry
import com.novum.tv.model.HomeFeed
import com.novum.tv.model.HomeRow
import com.novum.tv.ui.component.NovumFastNav
import com.novum.tv.ui.theme.NovumTheme
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-mdpi")
class HomeRowPrefetchTest {
    @get:Rule val composeRule = createComposeRule()

    @Before fun resetNavigationClock() = NovumFastNav.resetForTests()

    @OptIn(DelicateCoilApi::class)
    @Test
    fun rowPrefetchWaitsForContentFocusAndRearmsWhenThePageReturns() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val original = SingletonImageLoader.get(context)
        val requests = CopyOnWriteArrayList<RowRequest>()
        val logoLookups = CopyOnWriteArrayList<String>()
        val cancelledLookups = CopyOnWriteArrayList<String>()
        val image = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).asImage()
        val loader = ImageLoader.Builder(context).components {
            add(object : Interceptor {
                override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
                    val request = RowRequest(chain.request.data.toString())
                    requests += request
                    if (request.url == SPECULATIVE_URL) {
                        try {
                            awaitCancellation()
                        } finally {
                            request.cancelled.set(true)
                        }
                    }
                    return SuccessResult(image, chain.request, DataSource.MEMORY)
                }
            })
        }.build()
        val visible = mutableStateOf(true)
        var contentReadyReports = 0
        val feed = HomeFeed(
            hero = emptyList(),
            resume = HomeRow(HOME_ROW_RESUME, List(30) { index ->
                HomeEntry(
                    id = "resume-$index",
                    title = "续播 $index",
                    imageUrl = "test://resume/$index",
                    logoUrl = if (index == 0) null else "test://logo/$index",
                )
            }),
            nextUp = null,
            latest = emptyList(),
        )
        fun speculativeStarts() = requests.count { it.url == SPECULATIVE_URL }
        fun speculativeActive() = requests.count { it.url == SPECULATIVE_URL && !it.cancelled.get() }
        SingletonImageLoader.setUnsafe(loader)
        try {
            composeRule.setContent {
                NovumTheme {
                    HomeNavigationFixture(initialTabFocus = true) {
                        HomeContent(
                            feed, onOpenDetail = {}, onPlay = {}, onOpenLibrary = { _, _ -> },
                            isPageVisible = visible.value,
                            resolveResumeLogo = { entry ->
                                logoLookups += entry.id
                                try {
                                    awaitCancellation()
                                } finally {
                                    cancelledLookups += entry.id
                                }
                            },
                            onContentReady = { contentReadyReports++ },
                        )
                    }
                }
            }
            val header = composeRule.onNodeWithContentDescription("首页")
            val firstCard = composeRule.onNodeWithContentDescription("续播 0")
            header.assertIsFocused()
            firstCard.assertIsDisplayed()
            composeRule.waitUntil(5_000) {
                requests.any { it.url == "test://resume/0" } && requests.any { it.url == "test://logo/1" }
            }
            composeRule.waitForIdle()
            assertEquals("The header still owns focus, so no missing logo needs a detail lookup yet",
                emptyList<String>(), logoLookups)
            // Four visible cards and the two-card composition cache do not reach
            // index 8. Its image is inside the six-image prefetch window only.
            assertEquals("Visible artwork may load while row prefetch waits for content focus",
                0, speculativeStarts())
            composeRule.runOnIdle { assertEquals(0, contentReadyReports) }

            header.performKeyInput { pressKey(Key.DirectionDown) }
            firstCard.assertIsFocused()
            composeRule.waitUntil(5_000) { speculativeActive() == 1 }
            composeRule.waitUntil(5_000) { logoLookups.isNotEmpty() }
            assertEquals(listOf("resume-0"), logoLookups)
            val firstStarts = speculativeStarts()
            composeRule.runOnIdle { assertEquals(1, contentReadyReports) }

            firstCard.performKeyInput { pressKey(Key.DirectionUp) }
            header.assertIsFocused()
            composeRule.waitForIdle()
            assertEquals("Moving back to the header preserves the ready page's prefetch",
                1, speculativeActive())
            assertEquals(firstStarts, speculativeStarts())
            assertEquals(listOf("resume-0"), logoLookups)
            assertEquals(emptyList<String>(), cancelledLookups)

            composeRule.runOnIdle { visible.value = false }
            composeRule.waitForIdle()
            composeRule.waitUntil(5_000) { speculativeActive() == 0 && cancelledLookups.isNotEmpty() }
            assertEquals(listOf("resume-0"), cancelledLookups)
            composeRule.runOnIdle { visible.value = true }
            composeRule.waitForIdle()
            composeRule.mainClock.advanceTimeBy(1_000L)
            header.assertIsFocused()
            assertEquals("A returning page waits for content focus again",
                firstStarts, speculativeStarts())
            assertEquals(listOf("resume-0"), logoLookups)
            composeRule.runOnIdle { assertEquals(1, contentReadyReports) }

            header.performKeyInput { pressKey(Key.DirectionDown) }
            firstCard.assertIsFocused()
            composeRule.waitUntil(5_000) { speculativeActive() == 1 }
            assertEquals(firstStarts + 1, speculativeStarts())
            composeRule.waitUntil(5_000) { logoLookups.size >= 2 }
            assertEquals(listOf("resume-0", "resume-0"), logoLookups)
            composeRule.runOnIdle {
                assertEquals("Prefetch readiness does not repeat the startup notification",
                    1, contentReadyReports)
                visible.value = false
            }
            composeRule.waitForIdle()
            composeRule.waitUntil(5_000) { speculativeActive() == 0 && cancelledLookups.size >= 2 }
            assertEquals(listOf("resume-0", "resume-0"), cancelledLookups)
        } finally {
            SingletonImageLoader.setUnsafe(original)
            loader.shutdown()
        }
    }
}

private const val SPECULATIVE_URL = "test://resume/8"

private class RowRequest(val url: String) {
    val cancelled = AtomicBoolean(false)
}
