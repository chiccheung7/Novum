package com.novum.tv.ui.screen.player

import android.view.KeyEvent as NativeKeyEvent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.unit.dp
import com.novum.tv.ui.theme.NovumTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-mdpi")
class PlayerOsdMenuRestoreTest {
    @get:Rule val compose = createComposeRule()

    @Test fun popupRestoresTheInvokingRowAfterParentListChangesWhileAChildIsOpen() {
        val state = mutableStateOf(PlayerOsdMenuState(ControlItem.More, PlayerOsdMenuPage.More))
        val inserted = mutableStateOf(false)
        compose.setContent {
            NovumTheme {
                val current = state.value
                val rows = if (current.page == PlayerOsdMenuPage.More) buildList {
                    if (inserted.value) repeat(8) { add(option("Inserted $it")) }
                    add(option("Selected", selected = true))
                    add(PlayerOsdMenuOption("Advanced", key = "advanced", opensPage = true) {
                        state.value = current.push(PlayerOsdMenuPage.Advanced, 1, "advanced")
                    })
                } else listOf(option("Child"))
                PlayerOsdAnchoredMenu(
                    content = PlayerOsdMenuContent(current.page, "Settings", rows,
                        current.restoreIndex, current.restoreKey),
                    anchorTop = 300.dp,
                    onBack = { current.parent?.let { state.value = it } },
                    onDismiss = {},
                )
            }
        }
        compose.onNodeWithText("Selected").assertIsFocused().performKeyPress(KeyEvent(NativeKeyEvent(
            NativeKeyEvent.ACTION_DOWN, NativeKeyEvent.KEYCODE_DPAD_DOWN)))
        compose.onNodeWithText("Advanced").assertIsFocused().performKeyPress(KeyEvent(NativeKeyEvent(
            NativeKeyEvent.ACTION_DOWN, NativeKeyEvent.KEYCODE_DPAD_RIGHT)))
        compose.onNodeWithText("Child").assertIsFocused()
        compose.runOnIdle { inserted.value = true }
        compose.onNodeWithText("Child").performKeyPress(KeyEvent(NativeKeyEvent(
            NativeKeyEvent.ACTION_DOWN, NativeKeyEvent.KEYCODE_BACK)))
        compose.onNodeWithText("Advanced").assertIsDisplayed().assertIsFocused()
    }

    @Test fun returningToParentFindsStableItemAfterListInsertion() {
        val parent = PlayerOsdMenuState(ControlItem.More, PlayerOsdMenuPage.More)
        val child = parent.push(PlayerOsdMenuPage.Advanced, 1, "advanced")
        val rows = listOf(option("new"), option("speed"), option("advanced"))
        val restoredParent = requireNotNull(child.parent)
        assertEquals(2, initialOsdOption(rows, restoredParent.restoreKey, restoredParent.restoreIndex))
    }

    @Test fun consecutiveBackPressesRestoreFocusAtEveryNestedListLevel() {
        val state = mutableStateOf(PlayerOsdMenuState(ControlItem.More, PlayerOsdMenuPage.More))
        compose.setContent {
            NovumTheme {
                val current = state.value
                val rows = when (current.page) {
                    PlayerOsdMenuPage.More -> listOf(
                        PlayerOsdMenuOption("Advanced", opensPage = true, key = "advanced") {
                            state.value = current.push(PlayerOsdMenuPage.Advanced, 0, "advanced")
                        },
                    )
                    PlayerOsdMenuPage.Advanced -> listOf(
                        PlayerOsdMenuOption("Overview", opensPage = true, key = "overview") {
                            state.value = current.push(PlayerOsdMenuPage.Overview, 0, "overview")
                        },
                    )
                    else -> listOf(option("Leaf"))
                }
                PlayerOsdAnchoredMenu(
                    content = PlayerOsdMenuContent(
                        current.page, "Settings", rows, current.restoreIndex,
                        restoreKey = current.restoreKey, focusEpoch = current.focusEpoch,
                    ),
                    anchorTop = 300.dp,
                    onBack = { state.value = current.parentForBack() ?: current },
                    onDismiss = {},
                )
            }
        }

        compose.onNodeWithText("Advanced").assertIsFocused().performKeyPress(key(NativeKeyEvent.KEYCODE_DPAD_RIGHT))
        compose.onNodeWithText("Overview").assertIsFocused().performKeyPress(key(NativeKeyEvent.KEYCODE_DPAD_RIGHT))
        compose.onNodeWithText("Leaf").assertIsFocused().performKeyPress(key(NativeKeyEvent.KEYCODE_BACK))
        compose.onNodeWithText("Overview").assertIsFocused()
        compose.onNodeWithText("Overview").performKeyPress(key(NativeKeyEvent.KEYCODE_BACK))
        compose.onNodeWithText("Advanced").assertIsDisplayed().assertIsFocused()
    }

    @Test fun backingOutAdvancesTheParentFocusEpoch() {
        val root = PlayerOsdMenuState(ControlItem.More, PlayerOsdMenuPage.More)
        val child = root.push(PlayerOsdMenuPage.Advanced, 2, "advanced")

        assertEquals("advanced", child.parentForBack()?.restoreKey)
        assertEquals(1, child.parentForBack()?.focusEpoch)
    }

    @Test fun unavailableRestoreTargetFallsBackToVisibleSelectedRow() {
        val rows = listOf(option("removed", enabled = false), option("current", selected = true))
        assertEquals(1, initialOsdOption(rows, "removed", 0))
    }

    private fun option(id: String, enabled: Boolean = true, selected: Boolean = false) =
        PlayerOsdMenuOption(id, enabled = enabled, selected = selected, key = id) {}

    private fun key(code: Int) = KeyEvent(NativeKeyEvent(0, 0, NativeKeyEvent.ACTION_DOWN, code, 0))
}
