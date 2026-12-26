package com.novum.tv.ui.component

import android.content.Context
import android.graphics.Color
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import coil3.ColorImage
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import coil3.decode.DataSource
import coil3.intercept.Interceptor
import coil3.request.ImageResult
import coil3.request.SuccessResult
import com.novum.tv.ui.theme.NovumTheme
import com.novum.tv.ui.theme.NovumType
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1280dp-h720dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(DelicateCoilApi::class)
class NovumMediaInfoBlockTest {
    @get:Rule
    val composeRule = createComposeRule()

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private lateinit var originalImageLoader: ImageLoader
    private lateinit var fixtureImageLoader: ImageLoader
    private lateinit var pendingLogoStarted: CompletableDeferred<Unit>
    private lateinit var pendingLogoGate: CompletableDeferred<Unit>

    @Before
    fun installImageFixtures() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        originalImageLoader = SingletonImageLoader.get(context)
        pendingLogoStarted = CompletableDeferred()
        pendingLogoGate = CompletableDeferred()
        // Android 的 file URI 在 Windows JVM 下会保留盘符前的斜杠。
        // 成功夹具通过 Coil 拦截器返回内存图片；失败夹具仍走真实文件加载链。
        fixtureImageLoader = ImageLoader.Builder(context)
            .components {
                add(object : Interceptor {
                    override suspend fun intercept(chain: Interceptor.Chain): ImageResult =
                        when (chain.request.data) {
                            VALID_LOGO_URL -> SuccessResult(
                                image = ColorImage(color = Color.WHITE, width = 320, height = 100),
                                request = chain.request,
                                dataSource = DataSource.MEMORY,
                            )
                            PENDING_LOGO_URL -> {
                                pendingLogoStarted.complete(Unit)
                                pendingLogoGate.await()
                                SuccessResult(
                                    image = ColorImage(color = Color.WHITE, width = 320, height = 100),
                                    request = chain.request,
                                    dataSource = DataSource.NETWORK,
                                )
                            }
                            else -> chain.proceed()
                        }
                })
            }
            .build()
        SingletonImageLoader.setUnsafe(fixtureImageLoader)
    }

    @After
    fun restoreImageLoader() {
        SingletonImageLoader.setUnsafe(originalImageLoader)
        fixtureImageLoader.shutdown()
    }

    @Test
    fun blankLogoKeepsTheTextTitleVisible() {
        mountInfoBlock(" ")

        composeRule.onNodeWithText("测试作品").assertIsDisplayed()
    }

    @Test
    fun missingLogoUsesTheSystemFontForTheTitle() {
        mountInfoBlock("")
        val layouts = mutableListOf<TextLayoutResult>()
        composeRule.onNodeWithText("测试作品")
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { action -> action(layouts) }

        composeRule.runOnIdle {
            assertTrue(layouts.isNotEmpty())
            assertEquals(FontFamily.Default, layouts.single().layoutInput.style.fontFamily)
        }
    }

    @Test
    fun logoReplacesTheTextTitleAndKeepsMetadataBelowIt() {
        mountInfoBlock(VALID_LOGO_URL, titleMaxLines = 2, metaParts = listOf("2026", "电影", "8.5"))

        val logo = awaitLogoDisplayed()
        composeRule.onNodeWithText("测试作品").assertDoesNotExist()
        val metadataBounds = composeRule.onNodeWithText("2026 · 电影 · 8.5")
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue(metadataBounds.top > logo.fetchSemanticsNode().boundsInRoot.bottom)
    }

    @Test
    fun logoWithoutOtherMetadataDoesNotAddATextTitle() {
        mountInfoBlock(VALID_LOGO_URL)

        awaitLogoDisplayed()
        composeRule.onNodeWithText("测试作品").assertDoesNotExist()
    }

    @Test
    fun pendingAndFadingLogoNeverShowATextTitle() {
        mountInfoBlock(PENDING_LOGO_URL, metaParts = listOf("2026", "剧集", "8.5"))
        composeRule.waitUntil(timeoutMillis = 5_000) { pendingLogoStarted.isCompleted }
        composeRule.onNodeWithText("测试作品").assertDoesNotExist()
        composeRule.onNodeWithText("2026 · 剧集 · 8.5").assertIsDisplayed()

        composeRule.mainClock.autoAdvance = false
        pendingLogoGate.complete(Unit)
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.onNodeWithText("测试作品").assertDoesNotExist()
        composeRule.mainClock.advanceTimeBy(600)
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        awaitLogoDisplayed()
        composeRule.onNodeWithText("测试作品").assertDoesNotExist()
    }

    @Test
    fun cachedReplacementSettlesOnDeliveryAndCancelsTheOutgoingLogoFade() {
        val logo = mutableStateOf(PENDING_LOGO_URL)
        val loaded = mutableMapOf<String, Long>()
        val settled = mutableListOf<Pair<String, Long>>()
        composeRule.setContent {
            val url = logo.value
            NovumImage(
                url = url, contentDescription = "Logo", modifier = Modifier.size(160.dp, 50.dp),
                requestSize = IntSize(320, 100),
                onLoadState = { if (it) loaded[url] = composeRule.mainClock.currentTime },
                onSettled = { if (it) settled += url to composeRule.mainClock.currentTime },
            )
        }
        composeRule.waitUntil(5_000) { pendingLogoStarted.isCompleted }
        composeRule.mainClock.autoAdvance = false
        pendingLogoGate.complete(Unit)
        composeRule.waitUntil(5_000) { PENDING_LOGO_URL in loaded }
        composeRule.mainClock.advanceTimeBy(100)
        assertTrue(settled.isEmpty())
        composeRule.runOnIdle { logo.value = VALID_LOGO_URL }
        composeRule.mainClock.advanceTimeBy(64)
        composeRule.waitUntil(5_000) { VALID_LOGO_URL in loaded }
        val expected = listOf(VALID_LOGO_URL to loaded.getValue(VALID_LOGO_URL))
        assertEquals(expected, settled)
        composeRule.mainClock.advanceTimeBy(600)
        assertEquals(expected, settled)
    }

    @Test
    fun oversizedMetadataEllipsizesWithoutAddingATextTitle() {
        val metadata = listOf("2026", "剧集", "非常长的分级与版本信息".repeat(12))
        mountInfoBlock(VALID_LOGO_URL, metaParts = metadata, width = 420.dp)

        awaitLogoDisplayed()
        composeRule.onNodeWithText("测试作品").assertDoesNotExist()
        val metadataNode = composeRule.onNodeWithText(metadata.joinToString(" · "))
            .assertIsDisplayed()
        val layouts = mutableListOf<TextLayoutResult>()
        metadataNode.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }

        composeRule.runOnIdle { assertTrue(layouts.single().isLineEllipsized(0)) }
    }

    @Test
    fun failedLogoWithMetadataFallsBackToOneDisplayTitle() {
        val missingImage = temporaryFolder.newFile("missing-detail-logo.png")
        check(missingImage.delete())
        mountInfoBlock(missingImage.toURI().toString(), metaParts = listOf("2026", "剧集"))
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithContentDescription("测试作品").fetchSemanticsNodes().isEmpty()
        }
        val layouts = mutableListOf<TextLayoutResult>()
        composeRule.onNodeWithText("测试作品").assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { action -> action(layouts) }

        composeRule.runOnIdle {
            assertEquals(NovumType.Display.fontSize, layouts.single().layoutInput.style.fontSize)
        }
        composeRule.onNodeWithText("2026 · 剧集").assertIsDisplayed()
        assertEquals(1, composeRule.onAllNodesWithText("测试作品").fetchSemanticsNodes().size)
    }

    @Test
    fun failedLogoFallsBackToTheTextTitle() {
        val missingImage = temporaryFolder.newFile("missing-logo.png")
        check(missingImage.delete())
        mountInfoBlock(missingImage.toURI().toString())
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("测试作品").fetchSemanticsNodes().isNotEmpty()
        }

        composeRule.onNodeWithText("测试作品").assertIsDisplayed()
    }

    @Test
    fun actualOverviewOverflowIsReportedAcrossFontScaleChangesWithoutCreatingActions() {
        val scale = mutableFloatStateOf(1f)
        var overflows: Boolean? = null
        composeRule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, scale.floatValue)) {
                NovumTheme {
                    Box(Modifier.width(420.dp)) {
                        NovumMediaInfoBlock(
                            title = null, metaParts = emptyList(), genreTags = emptyList(), formatBadges = emptyList(),
                            overview = "甲乙丙丁戊己庚辛壬癸".repeat(5), overviewLines = 3,
                            onOverviewOverflowChanged = { overflows = it },
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.runOnIdle { assertEquals(false, overflows) }
        composeRule.onNodeWithText("查看完整简介").assertDoesNotExist()
        composeRule.runOnIdle { scale.floatValue = 2f }
        composeRule.waitForIdle()
        composeRule.runOnIdle { assertEquals(true, overflows) }
        composeRule.onNodeWithText("查看完整简介").assertDoesNotExist()
        composeRule.runOnIdle { scale.floatValue = 1f }
        composeRule.waitForIdle()
        composeRule.runOnIdle { assertEquals(false, overflows) }
        composeRule.onNodeWithText("查看完整简介").assertDoesNotExist()
    }

    @Test
    fun homeSummaryDoesNotGainAFullOverviewEntry() {
        composeRule.setContent {
            NovumTheme {
                Box(Modifier.width(420.dp)) {
                    NovumMediaInfoBlock(
                        title = null, metaParts = emptyList(), genreTags = emptyList(), formatBadges = emptyList(),
                        overview = "很长的首页简介".repeat(100),
                    )
                }
            }
        }
        composeRule.onNodeWithText("查看完整简介").assertDoesNotExist()
    }

    private fun awaitLogoDisplayed(): SemanticsNodeInteraction {
        val logo = composeRule.onNodeWithContentDescription("测试作品")
        // 等待真实 AsyncImage 成功回调驱动组件的可见状态。
        composeRule.waitUntil(timeoutMillis = 5_000) {
            runCatching { logo.assertIsDisplayed() }.isSuccess
        }
        return logo.assertIsDisplayed()
    }

    private fun mountInfoBlock(
        logoUrl: String,
        titleMaxLines: Int = 1,
        title: String = "测试作品",
        metaParts: List<String> = emptyList(),
        width: Dp = 640.dp,
    ) {
        composeRule.setContent {
            NovumTheme {
                Box(Modifier.width(width)) {
                    NovumMediaInfoBlock(
                        title = title,
                        logoUrl = logoUrl,
                        metaParts = metaParts,
                        genreTags = emptyList(),
                        formatBadges = emptyList(),
                        overview = null,
                        titleMaxLines = titleMaxLines,
                    )
                }
            }
        }
    }
}

private const val VALID_LOGO_URL = "test://clear-logo"
private const val PENDING_LOGO_URL = "test://pending-clear-logo"
