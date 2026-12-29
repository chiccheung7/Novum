package com.novum.tv.ui.component

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import com.novum.tv.ui.theme.NovumTheme
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1280dp-h720dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NovumOptionListDialogTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun subtitleDialogFocusIsIndependentOfThePageNavigationOwner() {
        val navigation = NovumTabNavigationState().apply { scrollOwner = Any() }
        composeRule.setContent {
            NovumTheme {
                CompositionLocalProvider(LocalNovumTabNavigation provides navigation) {
                    NovumOptionListDialog(
                        title = "字幕", options = listOf("关闭字幕", "粤语", "繁体", "简体"),
                        selectedIndex = 3, onSelect = {}, onDismiss = {},
                    )
                }
            }
        }
        composeRule.onNodeWithText("简体").assertIsFocused().assertIsDisplayed()
            .performKeyInput { pressKey(Key.DirectionUp) }
        composeRule.onNodeWithText("繁体").assertIsFocused()
    }

    @Test
    fun openDialogIsNotRegisteredAsTheHeaderContentTarget() {
        val navigation = NovumTabNavigationState().apply { active = true }
        composeRule.setContent {
            NovumTheme {
                CompositionLocalProvider(LocalNovumTabNavigation provides navigation) {
                    NovumOptionListDialog(
                        title = "版本", options = listOf("1080p", "4K"),
                        selectedIndex = 1, onSelect = {}, onDismiss = {},
                    )
                }
            }
        }
        composeRule.onNodeWithText("4K").assertIsFocused()
        composeRule.runOnIdle { assertTrue(!navigation.hasCurrentContentTarget()) }
    }

    @Test
    fun selectedRowBeyondFirstScreenScrollsIntoViewAndReceivesFocus() {
        composeRule.setContent {
            val inputMode = LocalInputModeManager.current
            LaunchedEffect(inputMode) { inputMode.requestInputMode(InputMode.Keyboard) }
            NovumTheme {
                NovumOptionListDialog(
                    title = "版本",
                    options = List(20) { "选项 $it" },
                    selectedIndex = 19,
                    onSelect = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("选项 19").assertIsFocused().assertIsDisplayed()
        composeRule.onNodeWithText("版本").assertIsDisplayed()
        val list = composeRule.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollBy))
        list.assertWidthIsEqualTo(560.dp)
        val bounds = list.fetchSemanticsNode().boundsInRoot
        val window = composeRule.onNode(isDialog()).fetchSemanticsNode().boundsInRoot
        assertEquals("列表应水平居中", window.center.x, bounds.center.x, 1f)
        assertTrue("列表高度不超过348dp", bounds.height <= bounds.width * (348f / 560f) + 1f)
        val viewport = list.getUnclippedBoundsInRoot()
        val last = composeRule.onNodeWithText("选项 19").getUnclippedBoundsInRoot()
        assertTrue("聚焦末项应完整保留在视口内", last.top >= viewport.top && last.bottom <= viewport.bottom)
        repeat(19) { index ->
            composeRule.onNodeWithText("选项 "+ (19 - index)).performKeyInput { pressKey(Key.DirectionUp) }
        }
        val first = composeRule.onNodeWithText("选项 0").assertIsFocused().getUnclippedBoundsInRoot()
        assertTrue("聚焦首项应完整保留在视口内", first.top >= viewport.top && first.bottom <= viewport.bottom)
    }

    @Test
    fun arrivingOptionsScrollTheSelectedRowIntoViewAndReceiveFocus() {
        val options = mutableStateOf(emptyList<String>())
        composeRule.setContent {
            val inputMode = LocalInputModeManager.current
            LaunchedEffect(inputMode) { inputMode.requestInputMode(InputMode.Keyboard) }
            NovumTheme {
                NovumOptionListDialog(
                    title = "版本",
                    options = options.value,
                    selectedIndex = 19,
                    onSelect = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.runOnIdle { options.value = List(20) { "选项 $it" } }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("选项 19").assertIsFocused().assertIsDisplayed()
    }

    @Test
    fun longSourceNamesWrapAndDpadMovesWithinTheCompactList() {
        val name = "很长的媒体库名称".repeat(6)
        composeRule.setContent {
            NovumTheme {
                NovumOptionListDialog("推荐来源", listOf(name, "其他媒体库"), 0, {}, {})
            }
        }
        val layouts = mutableListOf<TextLayoutResult>()
        composeRule.onNodeWithText(name)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertEquals(2, layouts.single().lineCount)
        composeRule.onNodeWithText(name).assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.onNodeWithText("其他媒体库").assertIsFocused().assertIsDisplayed()
        composeRule.onNodeWithText("推荐来源").assertIsDisplayed()
    }

    @Test
    fun detailsOpenForTheFocusedVersionWithoutSelectingAndReturnToThatRow() {
        var selections = 0
        composeRule.setContent {
            NovumTheme {
                NovumOptionListDialog(
                    title = "版本", options = listOf("4K · HDR", "1080p · SDR"), selectedIndex = 0,
                    onSelect = { selections++ }, onDismiss = {},
                    optionDetails = listOf("4K 参数", "1080p 参数"),
                )
            }
        }
        composeRule.onNodeWithText("4K · HDR").performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.onNodeWithText("1080p · SDR").assertIsFocused().performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.onNodeWithText("1080p 参数").assertIsDisplayed()
        composeRule.onNodeWithText("4K 参数").assertDoesNotExist()
        composeRule.runOnIdle { assertEquals(0, selections) }
        composeRule.onNodeWithText("关闭").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("1080p · SDR").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionCenter) }
        composeRule.runOnIdle { assertEquals(1, selections) }
    }

    @Test
    fun detailsActionRemainsReachableWhenMovingBetweenVersionRows() {
        var selections = 0
        composeRule.setContent {
            val inputMode = LocalInputModeManager.current
            LaunchedEffect(inputMode) { inputMode.requestInputMode(InputMode.Keyboard) }
            NovumTheme {
                NovumOptionListDialog(
                    title = "版本", options = listOf("4K · HDR", "1080p · SDR"), selectedIndex = 0,
                    onSelect = { selections++ }, onDismiss = {},
                    optionDetails = listOf("4K 参数", "1080p 参数"),
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("4K · HDR").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.onNodeWithText("1080p · SDR").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.onNodeWithText("版本详情").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionCenter) }
        composeRule.onNodeWithText("1080p 参数").assertIsDisplayed()
        composeRule.runOnIdle { assertEquals(0, selections) }
        composeRule.onNodeWithText("关闭").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("1080p · SDR").assertIsFocused()
    }

    @Test
    fun detailsActionKeepsItsPlaceAndReturnsToTheFocusedRowInALongList() {
        composeRule.setContent {
            NovumTheme {
                NovumOptionListDialog(
                    title = "版本", options = List(20) { "版本 $it" }, selectedIndex = 10,
                    onSelect = { error("查看参数不应切换版本") }, onDismiss = {},
                    optionDetails = List(20) { if (it == 11) null else "参数 $it" },
                )
            }
        }
        val details = composeRule.onNodeWithText("版本详情")
        composeRule.onNodeWithText("版本 10").assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        val missing = composeRule.onNodeWithText("版本 11").assertIsFocused()
        details.assertIsDisplayed().assertIsNotEnabled()
        missing.performKeyInput { pressKey(Key.DirectionDown) }
        val row = composeRule.onNodeWithText("版本 12")
        row.assertIsFocused().performKeyInput { pressKey(Key.DirectionLeft) }
        details.assertIsFocused().performKeyInput { pressKey(Key.DirectionUp) }
        row.assertIsFocused().assertIsDisplayed().performKeyInput { pressKey(Key.DirectionLeft) }
        details.assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        composeRule.onNodeWithText("参数 12").assertIsDisplayed()
        composeRule.onNodeWithText("关闭").performClick()
        composeRule.waitForIdle()
        row.assertIsFocused().assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w800dp-h450dp-land-mdpi")
    fun largestUiScaleKeepsTheDetailsActionAndSelectedRowVisible() {
        composeRule.setContent {
            NovumTheme {
                NovumOptionListDialog(
                    title = "选择需要播放的媒体版本与视频规格，当前版本信息如下",
                    options = List(20) { "版本 $it" },
                    selectedIndex = 19,
                    onSelect = {},
                    onDismiss = {},
                    width = 360.dp,
                    optionDetails = List(20) { "版本 $it 的完整参数" },
                )
            }
        }
        val window = composeRule.onNode(isDialog()).fetchSemanticsNode().boundsInRoot
        val panel = composeRule.onNodeWithTag("novum-dialog-panel").assertWidthIsEqualTo(360.dp)
            .fetchSemanticsNode().boundsInRoot
        assertEquals(window.center.x, panel.center.x, 1f)
        assertEquals(window.center.y, panel.center.y, 1f)
        assertTrue(panel.top >= window.top + 24f && panel.bottom <= window.bottom - 24f)
        composeRule.onNodeWithText("版本 19").assertIsFocused().assertIsDisplayed()
        composeRule.onNodeWithText("版本详情").assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .performKeyInput { pressKey(Key.DirectionCenter) }
        composeRule.onNodeWithText("版本 19 的完整参数").assertIsDisplayed()
    }
}
