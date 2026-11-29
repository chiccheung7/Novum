package com.novum.tv.ui.screen.home

import android.content.Context
import android.graphics.Color
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.tv.material3.Text
import coil3.ColorImage
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import coil3.decode.DataSource
import coil3.intercept.Interceptor
import coil3.request.ImageResult
import coil3.request.SuccessResult
import com.novum.tv.model.HomeEntry
import com.novum.tv.ui.theme.NovumTheme
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1280dp-h720dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(DelicateCoilApi::class)
class HomeHeroContentLayoutTest {
    @get:Rule val composeRule = createComposeRule()
    private lateinit var previousLoader: ImageLoader
    private lateinit var fixtureLoader: ImageLoader

    @Before
    fun installLogoFixture() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        previousLoader = SingletonImageLoader.get(context)
        fixtureLoader = ImageLoader.Builder(context).components {
            add(object : Interceptor {
                override suspend fun intercept(chain: Interceptor.Chain): ImageResult = SuccessResult(
                    image = ColorImage(Color.WHITE, width = 320, height = 100),
                    request = chain.request,
                    dataSource = DataSource.MEMORY,
                )
            })
        }.build()
        SingletonImageLoader.setUnsafe(fixtureLoader)
    }

    @After
    fun restoreLoader() {
        SingletonImageLoader.setUnsafe(previousLoader)
        fixtureLoader.shutdown()
    }

    @Test
    fun richMetadataKeepsBothActionsFullHeight() = checkContent(logo = false, fontScale = 1f)

    @Test
    fun logoAndRichMetadataKeepBothActionsFullHeight() = checkContent(logo = true, fontScale = 1f)

    @Test
    fun largeTextCanGrowAndScrollWithoutCrushingTheActions() = checkContent(logo = true, fontScale = 2f)

    @Test
    fun largeTextWrapsTheBusyRefreshActionAndKeepsItsFocus() =
        checkContent(logo = true, fontScale = 2f, includeRefresh = true)

    private fun checkContent(logo: Boolean, fontScale: Float, includeRefresh: Boolean = false) {
        val overview = "一段具有足够长度的剧情简介，保证元信息齐全时仍然保留完整的操作按钮。".repeat(20)
        composeRule.setContent {
            val density = LocalDensity.current
            val inputMode = LocalInputModeManager.current
            LaunchedEffect(Unit) { inputMode.requestInputMode(InputMode.Keyboard) }
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                NovumTheme {
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        HeroSection(
                            entry = HomeEntry(
                                id = "movie",
                                title = "测试作品",
                                type = "Movie",
                                year = 2026,
                                runtimeMinutes = 125,
                                rating = 8.5f,
                                genres = listOf("剧情", "科幻"),
                                videoFormats = listOf("HDR10", "Dolby Vision"),
                                overview = overview,
                                logoUrl = if (logo) "fixture://logo" else null,
                            ),
                            onPlay = {},
                            onDetail = {},
                            firstFocus = null,
                            onRefreshHero = if (includeRefresh) ({}) else null,
                            refreshing = includeRefresh,
                        )
                        Text("下一内容区")
                    }
                }
            }
        }
        val play = composeRule.onNodeWithText("立即播放")
        play.performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(60.dp)
        composeRule.onNodeWithText("详情").performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(60.dp)
        val action = play.fetchSemanticsNode().boundsInRoot
        val synopsis = composeRule.onNodeWithText(overview).fetchSemanticsNode().boundsInRoot
        val next = composeRule.onNodeWithText("下一内容区").fetchSemanticsNode().boundsInRoot
        assertTrue("操作区应排列在简介下方", action.top >= synopsis.bottom)
        assertTrue("后续内容不能覆盖操作区", next.top >= action.bottom)
        if (includeRefresh) {
            val refresh = composeRule.onNodeWithText("正在更换…")
            refresh.performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(60.dp)
                .performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
                .performSemanticsAction(SemanticsActions.OnClick).assertIsFocused()
            val refreshBounds = refresh.fetchSemanticsNode().boundsInRoot
            val followingBounds = composeRule.onNodeWithText("下一内容区").fetchSemanticsNode().boundsInRoot
            assertTrue("大字体换行后的附加动作不能被后续内容覆盖", followingBounds.top >= refreshBounds.bottom)
        }
    }
}
