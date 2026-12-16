package com.novum.tv.ui.screen.home

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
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
import com.novum.tv.model.HomeLatestRow
import com.novum.tv.model.HomeRow
import com.novum.tv.ui.theme.NovumTheme
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Exercise input while real Coil consumers are suspended, then complete them together. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-mdpi")
class HomeLoadingNavigationTest {
    @get:Rule val composeRule = createComposeRule()

    @OptIn(DelicateCoilApi::class)
    @Test
    fun navigationKeepsItsTargetWhenImagesAndMetadataArriveTogether() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val originalLoader = SingletonImageLoader.get(context)
        val ready = CompletableDeferred<Unit>()
        val started = ConcurrentHashMap.newKeySet<String>()
        val completed = ConcurrentHashMap.newKeySet<String>()
        val image = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).asImage()
        val loader = ImageLoader.Builder(context).components {
            add(object : Interceptor {
                override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
                    val url = chain.request.data.toString()
                    started.add(url)
                    ready.await()
                    completed.add(url)
                    return SuccessResult(image, chain.request, DataSource.MEMORY)
                }
            })
        }.build()
        SingletonImageLoader.setUnsafe(loader)
        val feed = mutableStateOf(HomeFeed(
            hero = listOf(
                HomeEntry("hero", "推荐作品", type = "Movie", backdropUrl = "test://hero"),
                HomeEntry("next", "相邻推荐", type = "Movie", backdropUrl = "test://next"),
            ),
            resume = HomeRow(HOME_ROW_RESUME, (0..7).map { index ->
                HomeEntry("resume$index", "继续观看 $index", type = "Movie",
                    imageUrl = "test://resume$index", logoUrl = "test://logo$index", progress = .3f)
            }),
            nextUp = null,
            latest = listOf(HomeLatestRow("library", "电影库", (0..7).map { index ->
                HomeEntry("latest$index", "电影 $index", type = "Movie", posterUrl = "test://poster$index")
            })),
        ))
        try {
            composeRule.setContent {
                NovumTheme {
                    HomeNavigationFixture {
                        HomeContent(
                            feed.value, onOpenDetail = {}, onPlay = {}, onOpenLibrary = { _, _ -> },
                            heroRotateIdleMs = 600_000L,
                        )
                    }
                }
            }
            val play = composeRule.onNodeWithText("立即播放")
            play.assertIsFocused().performKeyInput { pressKey(Key.DirectionRight) }
            composeRule.onNodeWithText("详情").assertIsFocused()
                .performKeyInput { pressKey(Key.DirectionLeft) }
            play.assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
            repeat(2) { index ->
                composeRule.onNodeWithContentDescription("继续观看 $index").assertIsFocused()
                    .performKeyInput { pressKey(Key.DirectionRight) }
                composeRule.mainClock.advanceTimeBy(120L)
            }
            val currentCard = composeRule.onNodeWithContentDescription("继续观看 2")
            currentCard.assertIsFocused().assertIsDisplayed()
            composeRule.runOnIdle {
                assertTrue("背景和可见卡图尚在加载，导航应已完成",
                    started.containsAll(listOf("test://hero", "test://resume2")) && completed.isEmpty())
                ready.complete(Unit)
                val current = feed.value
                feed.value = current.copy(
                    hero = current.hero.map { it.copy(overview = "加载完成后的作品信息") },
                    resume = current.resume?.let { row -> row.copy(items = row.items.map { it.copy(progress = .4f) }) },
                )
            }
            composeRule.waitUntil(5_000L) { completed.containsAll(listOf("test://hero", "test://resume2")) }
            composeRule.waitForIdle()
            currentCard.assertIsFocused().assertIsDisplayed()
                .performKeyInput { pressKey(Key.DirectionLeft) }
            composeRule.mainClock.advanceTimeBy(120L)
            composeRule.onNodeWithContentDescription("继续观看 1").assertIsFocused()
                .performKeyInput { pressKey(Key.DirectionUp) }
            play.assertIsFocused().assertIsDisplayed()
        } finally {
            SingletonImageLoader.setUnsafe(originalLoader)
            loader.shutdown()
        }
    }
}
