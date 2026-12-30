@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package com.novum.tv.ui.screen.home

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.core.app.ApplicationProvider
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import coil3.asImage
import coil3.decode.DataSource
import coil3.intercept.Interceptor
import coil3.request.ImageResult
import coil3.request.SuccessResult
import com.novum.tv.model.HomeEntry
import com.novum.tv.model.HomeFeed
import com.novum.tv.ui.theme.NovumTheme
import com.novum.tv.ui.component.NovumFastNav
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1280dp-h720dp-land-mdpi")
class HomeHeroPrefetchTest {
    @get:Rule val composeRule = createComposeRule()

    @Before
    fun resetNavigationClock() {
        // Robolectric resets uptime while this process-wide gate can retain a prior test's deadline.
        NovumFastNav.resetForTests()
    }

    @Test
    fun preloadFollowsBothDirectionsAndNeverRequestsTheVisibleImage() {
        val pages = (0..6).map { HomeEntry("$it", "影片 $it", backdropUrl = "image-$it") }
        assertEquals(listOf("image-1", "image-6"), adjacentHeroImages(pages, 0))
        assertEquals(listOf("image-0", "image-5"), adjacentHeroImages(pages, 6))
        assertEquals(listOf("image-5", "image-3"), adjacentHeroImages(pages, 4))
        assertEquals(listOf("image-1"), adjacentHeroImages(pages.take(2), 0))
        assertEquals(emptyList<String>(), adjacentHeroImages(listOf(pages[0], pages[0]), 0))
        assertEquals(emptyList<String>(), adjacentHeroImages(emptyList(), 0))
    }

    @OptIn(DelicateCoilApi::class)
    @Test
    fun prefetchWaitsForVisibleArtworkThenTracksUrlsAndVisibility() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val originalLoader = SingletonImageLoader.get(context)
        val requests = CopyOnWriteArrayList<ObservedRequest>()
        fun started(url: String) = requests.count { it.url == url }
        fun cancelled(url: String) = requests.count { it.url == url && it.cancelled.get() }
        fun active(url: String) = requests.count { it.url == url && !it.cancelled.get() && !it.completed.get() }
        val visibleArtworkReady = CompletableDeferred<Unit>()
        val visibleArtwork = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).asImage()
        val loader = ImageLoader.Builder(context)
            .components {
                add(object : Interceptor {
                    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
                        val observed = ObservedRequest(
                            url = chain.request.data.toString(),
                            size = chain.size.toString(),
                            hasTarget = chain.request.target != null,
                        )
                        requests += observed
                        try {
                            if (observed.url == VISIBLE_URL) {
                                visibleArtworkReady.await()
                                observed.completed.set(true)
                                return SuccessResult(visibleArtwork, chain.request, DataSource.MEMORY)
                            }
                            awaitCancellation()
                        } finally {
                            if (!observed.completed.get()) observed.cancelled.set(true)
                        }
                    }
                })
            }
            .build()
        SingletonImageLoader.setUnsafe(loader)
        val listState = LazyListState()
        val feed = mutableStateOf(heroFeed(OLD_PREFETCH_URL))
        val visible = mutableStateOf(true)
        val mounted = mutableStateOf(true)
        try {
            composeRule.setContent {
                NovumTheme {
                    if (mounted.value) {
                        HomeContent(
                            feed = feed.value,
                            listState = listState,
                            onOpenDetail = {},
                            onPlay = {},
                            onOpenLibrary = { _, _ -> },
                            isPageVisible = visible.value,
                            heroRotateIdleMs = 600_000L,
                        )
                    }
                }
            }
            composeRule.waitUntil(timeoutMillis = 5_000) {
                active(VISIBLE_URL) == 1
            }
            composeRule.waitForIdle()
            assertEquals("当前背景尚未完成时不预取相邻大图", 0, started(OLD_PREFETCH_URL))
            assertEquals("另一方向也等待当前画面", 0, started(PREVIOUS_PREFETCH_URL))
            composeRule.runOnIdle { visibleArtworkReady.complete(Unit) }
            composeRule.waitUntil(timeoutMillis = 5_000) {
                active(OLD_PREFETCH_URL) == 1 && active(PREVIOUS_PREFETCH_URL) == 1
            }
            composeRule.waitForIdle()
            // LocalWindowInfo can publish its initial size after the first composition,
            // legitimately restarting the size-keyed request. Compare against settled layout.
            val baseline = composeRule.runOnIdle { started(OLD_PREFETCH_URL) to cancelled(OLD_PREFETCH_URL) }
            assertEquals("布局稳定后只保留一个预取请求", 1, active(OLD_PREFETCH_URL))
            assertEquals("邻图预取开始前当前显示图已完成", 0, active(VISIBLE_URL))
            assertEquals(0, started(NEW_PREFETCH_URL))
            composeRule.runOnIdle {
                feed.value = feed.value.copy(hero = feed.value.hero.map { it.copy(title = "补全标题") })
            }
            composeRule.waitForIdle()
            composeRule.runOnIdle {
                assertEquals("元信息更新不应重启相同图片的预取", baseline.first, started(OLD_PREFETCH_URL))
                assertEquals(baseline.second, cancelled(OLD_PREFETCH_URL))
                // The server can replace an image URL without changing the media ID.
                feed.value = heroFeed(NEW_PREFETCH_URL)
            }
            composeRule.waitForIdle()
            composeRule.waitUntil(timeoutMillis = 5_000) {
                cancelled(OLD_PREFETCH_URL) == baseline.first && started(NEW_PREFETCH_URL) == 1
            }
            assertEquals(1, active(NEW_PREFETCH_URL))

            composeRule.runOnIdle { visible.value = false }
            composeRule.waitForIdle()
            composeRule.waitUntil(timeoutMillis = 5_000) { cancelled(NEW_PREFETCH_URL) == 1 }
            composeRule.runOnIdle {
                assertEquals("隐藏页面不再启动预取", 1, started(NEW_PREFETCH_URL))
                assertEquals("隐藏页面保留已完成的当前背景", 0, active(VISIBLE_URL))
                visible.value = true
            }
            composeRule.waitForIdle()
            composeRule.waitUntil(timeoutMillis = 5_000) { started(NEW_PREFETCH_URL) == 2 }
            assertEquals(1, active(NEW_PREFETCH_URL))
            composeRule.runOnIdle { mounted.value = false }
            composeRule.waitForIdle()
            composeRule.waitUntil(timeoutMillis = 5_000) { requests.all { it.cancelled.get() || it.completed.get() } }
        } catch (failure: Throwable) {
            val layout = composeRule.runOnIdle {
                "index=${listState.firstVisibleItemIndex}, offset=${listState.firstVisibleItemScrollOffset}, " +
                    "items=${listState.layoutInfo.visibleItemsInfo.map { Triple(it.key, it.offset, it.size) }}, fastNav=${NovumFastNav.isActive()}"
            }
            throw AssertionError("合成图片请求记录：${requests.joinToString()}，布局 $layout", failure)
        } finally {
            SingletonImageLoader.setUnsafe(originalLoader)
            loader.shutdown()
        }
    }

    @OptIn(DelicateCoilApi::class)
    @Test
    fun aHiddenHomeDefersVisibleArtworkAndReusesItOnSubsequentReturns() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val original = SingletonImageLoader.get(context)
        val starts = CopyOnWriteArrayList<String>()
        val image = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).asImage()
        val loader = ImageLoader.Builder(context).components {
            add(object : Interceptor {
                override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
                    starts += chain.request.data.toString()
                    return SuccessResult(image, chain.request, DataSource.MEMORY)
                }
            })
        }.build()
        val visible = mutableStateOf(false)
        val listState = LazyListState()
        val feed = HomeFeed(listOf(HomeEntry("h1", "推荐", type = "Movie", backdropUrl = VISIBLE_URL)),
            null, nextUp = null, latest = emptyList())
        SingletonImageLoader.setUnsafe(loader)
        try {
            composeRule.setContent {
                NovumTheme {
                    HomeContent(feed, onOpenDetail = {}, onPlay = {}, onOpenLibrary = { _, _ -> },
                        isPageVisible = visible.value, listState = listState)
                }
            }
            composeRule.mainClock.advanceTimeBy(1_000)
            composeRule.runOnIdle {
                assertEquals("隐藏页面不加载背景", emptyList<String>(), starts.toList())
                visible.value = true
            }
            composeRule.waitForIdle()
            try {
                composeRule.waitUntil(5_000) { starts.contains(VISIBLE_URL) }
            } catch (failure: Throwable) {
                val layout = composeRule.runOnIdle {
                    "index=${listState.firstVisibleItemIndex}, offset=${listState.firstVisibleItemScrollOffset}, " +
                        "items=${listState.layoutInfo.visibleItemsInfo.map { Triple(it.key, it.offset, it.size) }}, " +
                        "viewport=${listState.layoutInfo.viewportSize}, visible=${visible.value}"
                }
                throw AssertionError("显示首页后尚未请求背景，requests=$starts，layout=$layout", failure)
            }
            composeRule.mainClock.advanceTimeBy(1_000)
            val loaded = starts.size
            composeRule.runOnIdle { visible.value = false }
            composeRule.mainClock.advanceTimeBy(1_000)
            composeRule.runOnIdle { visible.value = true }
            composeRule.mainClock.advanceTimeBy(1_000)
            composeRule.runOnIdle { assertEquals("返回页面复用已显示背景", loaded, starts.size) }
        } finally {
            SingletonImageLoader.setUnsafe(original)
            loader.shutdown()
        }
    }

    private fun heroFeed(prefetchUrl: String) = HomeFeed(
        hero = listOf(
            // The interceptor controls the visible load separately from its neighbors.
            HomeEntry("h1", "当前推荐", type = "Movie", backdropUrl = VISIBLE_URL),
            HomeEntry("h2", "待显示推荐", type = "Movie", backdropUrl = prefetchUrl),
            HomeEntry("h3", "反向相邻推荐", type = "Movie", backdropUrl = PREVIOUS_PREFETCH_URL),
        ),
        resume = null,
        nextUp = null,
        latest = emptyList(),
    )
}

private const val VISIBLE_URL = "test://backdrop/visible"
private const val OLD_PREFETCH_URL = "test://backdrop/old"
private const val NEW_PREFETCH_URL = "test://backdrop/new"
private const val PREVIOUS_PREFETCH_URL = "test://backdrop/previous"

private class ObservedRequest(val url: String, val size: String, val hasTarget: Boolean) {
    val cancelled = AtomicBoolean(false)
    val completed = AtomicBoolean(false)

    override fun toString(): String = "$url size=$size target=$hasTarget cancelled=${cancelled.get()} completed=${completed.get()}"
}
