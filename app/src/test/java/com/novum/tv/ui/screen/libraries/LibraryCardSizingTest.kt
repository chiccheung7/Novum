package com.novum.tv.ui.screen.libraries

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.novum.tv.core.result.NovumResult
import com.novum.tv.data.repository.MediaRepository
import com.novum.tv.model.MediaLibrary
import com.novum.tv.testing.NoopMediaRepository
import com.novum.tv.ui.component.LANDSCAPE_ASPECT
import com.novum.tv.ui.component.NovumSkeletonCardGrid
import com.novum.tv.ui.theme.NovumTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-xhdpi")
class LibraryCardSizingTest {
    @get:Rule val composeRule = createComposeRule()

    @Test
    fun returningToTheDirectoryRestoresTheOpenedLibraryEvenAfterReordering() {
        val visible = mutableStateOf(true)
        var libraries = (1..24).map { MediaLibrary("lib-$it", "测试库$it", "movies", 10, null) }
        val model = LibrariesViewModel(object : MediaRepository by NoopMediaRepository {
            override suspend fun libraries() = NovumResult.Success(libraries)
        })
        composeRule.setContent {
            val holder = rememberSaveableStateHolder()
            if (visible.value) holder.SaveableStateProvider("libraries") {
                NovumTheme {
                    LibrariesScreen(onOpenLibrary = { _, _ -> visible.value = false }, onBack = {}, viewModel = model)
                }
            }
        }
        composeRule.onNodeWithContentDescription("测试库1").assertIsFocused()
        composeRule.onNode(hasScrollToIndexAction()).performScrollToIndex(19)
        val opened = composeRule.onNodeWithContentDescription("测试库20")
        opened.performSemanticsAction(SemanticsActions.RequestFocus)
            .performSemanticsAction(SemanticsActions.OnClick)
        opened.assertDoesNotExist()
        composeRule.runOnIdle { visible.value = true }
        opened.assertIsDisplayed().assertIsFocused()

        opened.performSemanticsAction(SemanticsActions.OnClick)
        opened.assertDoesNotExist()
        composeRule.runOnIdle {
            libraries = libraries.reversed()
            model.reload()
            visible.value = true
        }
        opened.assertIsDisplayed().assertIsFocused()
    }

    @Test
    fun directoryFillsThreeLandscapeCardsAcrossThePageAndLoadingCardsMatch() {
        val loading = mutableStateOf(false)
        mount(960.dp, loading)
        composeRule.onNodeWithContentDescription("测试库1").assertIsDisplayed().assertWidthIsEqualTo(265.333.dp)
        val first = composeRule.onNodeWithContentDescription("测试库1").fetchSemanticsNode().boundsInRoot
        val third = composeRule.onNodeWithContentDescription("测试库3").fetchSemanticsNode().boundsInRoot
        val fourth = composeRule.onNodeWithContentDescription("测试库4").fetchSemanticsNode().boundsInRoot
        val host = composeRule.onNodeWithTag("library-sizing-host").fetchSemanticsNode().boundsInRoot
        assertEquals("前三张库卡同一行", first.top, third.top, 1f)
        assertEquals("第三张库卡与右侧安全边距对齐", host.right - (first.left - host.left), third.right, 1f)
        assertTrue("第四张卡应进入下一行", fourth.top > first.top)

        composeRule.runOnIdle { loading.value = true }
        composeRule.onNodeWithTag("media-skeleton-card-0").assertIsDisplayed().assertWidthIsEqualTo(265.333.dp)
        val skeletonFirst = composeRule.onNodeWithTag("media-skeleton-card-0").fetchSemanticsNode().boundsInRoot
        val skeletonFourth = composeRule.onNodeWithTag("media-skeleton-card-3").fetchSemanticsNode().boundsInRoot
        assertEquals("加载与完成态首卡对齐", first.left, skeletonFirst.left, 1f)
        assertEquals("骨架第三张卡也铺到右侧安全边距", third.right, composeRule
            .onNodeWithTag("media-skeleton-card-2").fetchSemanticsNode().boundsInRoot.right, 1f)
        assertTrue("骨架按相同三列规格换行", skeletonFourth.top > skeletonFirst.top)
    }

    @Test
    fun narrowDirectoryAndItsSkeletonClampCardsToTheAvailableWidth() {
        val loading = mutableStateOf(false)
        mount(316.dp, loading)
        composeRule.onNodeWithContentDescription("测试库1").assertIsDisplayed().assertWidthIsEqualTo(200.dp)
        val first = composeRule.onNodeWithContentDescription("测试库1").fetchSemanticsNode().boundsInRoot
        val host = composeRule.onNodeWithTag("library-sizing-host").fetchSemanticsNode().boundsInRoot
        assertTrue(first.left >= host.left && first.right <= host.right)

        composeRule.runOnIdle { loading.value = true }
        composeRule.onNodeWithTag("media-skeleton-card-0").assertIsDisplayed().assertWidthIsEqualTo(200.dp)
        val skeleton = composeRule.onNodeWithTag("media-skeleton-card-0").fetchSemanticsNode().boundsInRoot
        assertEquals(first.left, skeleton.left, 1f)
        assertTrue(skeleton.right <= host.right)
    }

    @Test
    @Config(qualifiers = "w1280dp-h720dp-xhdpi")
    fun fractionalPixelCardWidthsKeepAllThreeColumnsInLoadedAndLoadingGrids() {
        val loading = mutableStateOf(false)
        mount(1280.dp, loading)
        val first = composeRule.onNodeWithContentDescription("测试库1").fetchSemanticsNode().boundsInRoot
        val third = composeRule.onNodeWithContentDescription("测试库3").fetchSemanticsNode().boundsInRoot
        val host = composeRule.onNodeWithTag("library-sizing-host").fetchSemanticsNode().boundsInRoot
        assertEquals("卡宽像素取整不能把第三张卡挤到下一行", first.top, third.top, 1f)
        assertEquals("第三张卡保持右侧安全边距", host.right - (first.left - host.left), third.right, 1f)

        composeRule.runOnIdle { loading.value = true }
        val skeletonFirst = composeRule.onNodeWithTag("media-skeleton-card-0").fetchSemanticsNode().boundsInRoot
        val skeletonThird = composeRule.onNodeWithTag("media-skeleton-card-2").fetchSemanticsNode().boundsInRoot
        assertEquals("骨架保持与完成态相同的列数", skeletonFirst.top, skeletonThird.top, 1f)
        assertEquals(third.right, skeletonThird.right, 1f)
    }

    private fun mount(width: Dp, loading: androidx.compose.runtime.MutableState<Boolean>) {
        val libraries = (1..6).map { MediaLibrary("library-$it", "测试库$it", "movies", 10, null) }
        composeRule.setContent {
            NovumTheme {
                Box(Modifier.requiredSize(width, 540.dp).testTag("library-sizing-host")) {
                    if (loading.value) {
                        NovumSkeletonCardGrid(aspectRatio = LANDSCAPE_ASPECT, maxColumns = 3)
                    } else {
                        LibraryGrid(libraries, remember { FocusRequester() }, { _, _ -> }, Modifier.fillMaxSize())
                    }
                }
            }
        }
    }
}
