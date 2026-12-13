package com.novum.tv.ui.screen.calendar

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.dp
import com.novum.tv.core.state.UiState
import com.novum.tv.data.repository.UhdCalendar
import com.novum.tv.data.repository.UhdCalendarEntry
import com.novum.tv.model.MediaItem
import com.novum.tv.ui.component.LocalNovumTabNavigation
import com.novum.tv.ui.component.NovumNavTab
import com.novum.tv.ui.component.NovumTabNavigationState
import com.novum.tv.ui.component.NovumTopBar
import com.novum.tv.ui.component.novumTabContentFocus
import com.novum.tv.ui.theme.NovumDimens
import com.novum.tv.ui.theme.NovumTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-mdpi")
class CalendarScreenLayoutTest {
    @get:Rule val rule = createComposeRule()

    @Test
    fun weekdaysAreVerticalAndSelectedDayKeepsFocusWhenResultsReload() {
        var selected by mutableIntStateOf(5)
        var state by mutableStateOf<UiState<UhdCalendar>>(loadedCalendar())
        rule.setContent {
            NovumTheme {
                Box(Modifier.requiredSize(960.dp, 540.dp)) {
                    CalendarContent(selected, state, true, { selected = it; state = UiState.Loading }, {}, {}, {})
                }
            }
        }
        rule.onNodeWithTag("calendar-day-5").assertIsFocused().assertIsSelected()
        val days = (1..7).map { rule.onNodeWithTag("calendar-day-$it").assertIsDisplayed().fetchSemanticsNode().boundsInRoot }
        days.zipWithNext().forEach { (a, b) ->
            assertEquals(a.left, b.left, .1f)
            assertTrue(a.bottom <= b.top)
        }
        rule.onNodeWithTag("calendar-day-5").performKeyInput {
            pressKey(Key.DirectionDown); pressKey(Key.DirectionCenter)
        }
        rule.onNodeWithTag("calendar-day-6").assertIsSelected().assertIsFocused()
        rule.runOnIdle { state = loadedCalendar() }
        rule.onNodeWithTag("calendar-day-6").assertIsFocused()
    }

    @Test
    fun postersNavigateHorizontallyAndLeftFromFirstColumnReturnsToTheSelectedWeekday() {
        var opened: String? = null
        rule.setContent {
            NovumTheme {
                Box(Modifier.requiredSize(960.dp, 540.dp)) {
                    CalendarContent(5, loadedCalendar(), true, {}, {}, { opened = it }, {})
                }
            }
        }
        rule.onNodeWithContentDescription("作品 0")
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .performKeyInput { pressKey(Key.DirectionRight) }
        rule.onNodeWithContentDescription("作品 1").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionLeft) }
        rule.onNodeWithContentDescription("作品 0").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionLeft) }
        rule.onNodeWithTag("calendar-day-5").assertIsFocused()
        rule.onNodeWithContentDescription("作品 1")
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .performKeyInput { pressKey(Key.DirectionCenter) }
        rule.runOnIdle { assertEquals("1", opened) }
    }

    @Test
    fun returningFromTheCalendarTabEntersTheNewlySelectedWeekdayAfterResultsReload() {
        var selected by mutableIntStateOf(1)
        var state by mutableStateOf<UiState<UhdCalendar>>(loadedCalendar())
        val navigation = NovumTabNavigationState().apply { active = true; retainHeaderFocus = true }
        rule.setContent {
            CompositionLocalProvider(LocalNovumTabNavigation provides navigation) {
                NovumTheme {
                    LaunchedEffect(Unit) {
                        withFrameNanos { }
                        navigation.selectedTabFocus.requestFocus()
                    }
                    Box(Modifier.requiredSize(960.dp, 540.dp)) {
                        CalendarContent(
                            selected, state, true, { selected = it; state = UiState.Loading }, {}, {}, {},
                            modifier = Modifier.novumTabContentFocus(),
                        )
                        NovumTopBar(
                            current = NovumNavTab.Calendar,
                            onNavigateTab = {},
                            selectedTabFocus = navigation.selectedTabFocus,
                            showCalendar = true,
                            showWatchParty = true,
                            modifier = Modifier.padding(
                                horizontal = NovumDimens.SafeHorizontal,
                                vertical = NovumDimens.SafeVertical,
                            ),
                        )
                    }
                }
            }
        }
        rule.onNodeWithContentDescription("日历").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionDown) }
        rule.onNodeWithTag("calendar-day-1").assertIsFocused().performKeyInput {
            pressKey(Key.DirectionDown); pressKey(Key.DirectionCenter)
        }
        rule.onNodeWithTag("calendar-day-2").assertIsSelected().assertIsFocused().performKeyInput {
            pressKey(Key.DirectionUp); pressKey(Key.DirectionUp)
        }
        rule.onNodeWithContentDescription("日历").assertIsFocused()
        rule.runOnIdle { state = loadedCalendar() }
        rule.onNodeWithContentDescription("日历").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionDown) }
        rule.onNodeWithTag("calendar-day-2").assertIsSelected().assertIsFocused()
    }

    private fun loadedCalendar() = UiState.Success(UhdCalendar(emptyMap(), List(12) { index ->
        UhdCalendarEntry(MediaItem(id = "$index", title = "作品 $index", subtitle = "2026-12-11",
            year = 2026, rating = 8.0f, imageUrl = null, type = "Series"), "2026-12-11", false)
    }))
}
