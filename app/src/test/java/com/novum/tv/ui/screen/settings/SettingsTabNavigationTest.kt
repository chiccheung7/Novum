package com.novum.tv.ui.screen.settings

import android.app.Application
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.dp
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ApplicationProvider
import androidx.tv.material3.Text
import com.novum.tv.data.line.LineProbe
import com.novum.tv.data.remote.emby.EmbyApi
import com.novum.tv.data.remote.emby.EmbyApiProvider
import com.novum.tv.data.remote.emby.SessionHolder
import com.novum.tv.navigation.HomeRoute
import com.novum.tv.navigation.SearchRoute
import com.novum.tv.navigation.SettingsRoute
import com.novum.tv.navigation.navigateBrowseTab
import com.novum.tv.navigation.tabIndex
import com.novum.tv.testing.FakeSettingsRepository
import com.novum.tv.testing.NoopAuthRepository
import com.novum.tv.testing.NoopNovumLogger
import com.novum.tv.testing.RecordingToastSink
import com.novum.tv.ui.LinePickerViewModel
import com.novum.tv.ui.component.LocalNovumTabNavigation
import com.novum.tv.ui.component.LocalNovumToast
import com.novum.tv.ui.component.NovumButton
import com.novum.tv.ui.component.NovumInitialFocus
import com.novum.tv.ui.component.NovumNavTab
import com.novum.tv.ui.component.NovumTabNavigationState
import com.novum.tv.ui.component.NovumTopBar
import com.novum.tv.ui.component.NovumToastController
import com.novum.tv.ui.component.novumTabContentFocus
import com.novum.tv.ui.component.novumTabContentInset
import com.novum.tv.ui.theme.NovumDimens
import com.novum.tv.ui.theme.NovumTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** JetStream profile navigation: focus previews a section, OK/Right enters it, Back returns to its sidebar row. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w960dp-h540dp-land-mdpi")
class SettingsTabNavigationTest {
    @get:Rule val composeRule = createAndroidComposeRule<ComponentActivity>()
    private var backCount = 0

    @Test
    fun sidebarFocusChangesTheRightPageBeforeConfirmationAndRightEntersItsFirstControl() {
        mount()
        composeRule.onNode(hasText("账户信息") and hasClickAction()).assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.onNode(hasText("首页与外观") and hasClickAction()).assertIsFocused().assertIsSelected()
        composeRule.onNodeWithContentDescription("界面大小").assertIsDisplayed()
        composeRule.onNode(hasText("首页与外观") and hasClickAction())
            .performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.onNodeWithContentDescription("界面大小").assertIsFocused().assertIsDisplayed()
    }

    @Test
    fun backFromTheRightPageRestoresTheSelectedSidebarAndTheNextBackLeavesSettings() {
        mount()
        composeRule.onNode(hasText("播放设置") and hasClickAction())
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .performKeyInput { pressKey(Key.DirectionCenter) }
        composeRule.onNodeWithContentDescription("音频直通").assertIsFocused()
        composeRule.runOnIdle { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
        composeRule.onNode(hasText("播放设置") and hasClickAction()).assertIsFocused().assertIsSelected()
        composeRule.runOnIdle { assertTrue(backCount == 0) }
        composeRule.runOnIdle { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
        composeRule.runOnIdle { assertTrue(backCount == 1) }
    }

    @Test
    fun rightEntersTheFirstSubtitleSwitchInsteadOfSkippingToAWiderList() {
        mount()
        composeRule.onNode(hasText("字幕与弹幕") and hasClickAction())
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.onNodeWithContentDescription("默认开启字幕").assertIsFocused()
    }

    @Test
    fun directFocusFromTheRightPaneCanSelectADifferentSidebarCategory() {
        mount()
        composeRule.onNode(hasText("账户信息") and hasClickAction())
            .performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.onNode(hasText("退出登录") and hasClickAction()).assertIsFocused()
        composeRule.onNode(hasText("播放设置") and hasClickAction())
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .assertIsFocused().assertIsSelected()
        composeRule.onNodeWithContentDescription("优先视频质量").assertIsDisplayed()
    }

    @Test
    fun appearanceHasNoWatchedFilterControlAndKeepsItsSidebarAvailable() {
        mount()
        val appearance = composeRule.onNode(hasText("首页与外观") and hasClickAction())
        appearance.performSemanticsAction(SemanticsActions.RequestFocus)
        composeRule.onNodeWithContentDescription("包含已看作品").assertDoesNotExist()
        composeRule.onNodeWithText("推荐来源").assertIsDisplayed()
        composeRule.runOnIdle { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
        appearance.assertIsFocused()
        composeRule.onNode(hasText("账户信息") and hasClickAction())
            .performSemanticsAction(SemanticsActions.RequestFocus)
        appearance.performSemanticsAction(SemanticsActions.RequestFocus)
        composeRule.onNodeWithContentDescription("包含已看作品").assertDoesNotExist()
        composeRule.onNode(hasText("账户信息") and hasClickAction()).assertIsDisplayed()
        composeRule.onNodeWithText("所有设置").assertDoesNotExist()
    }

    private fun mount() {
        val settings = FakeSettingsRepository()
        val session = SessionHolder()
        val viewModel = SettingsViewModel(
            settingsRepository = settings,
            authRepository = NoopAuthRepository,
            sessionHolder = session,
            toast = RecordingToastSink(),
            logger = NoopNovumLogger,
            appContext = ApplicationProvider.getApplicationContext<Context>(),
        )
        val lines = LinePickerViewModel(
            sessionHolder = session,
            lineProbe = LineProbe(
                clients = object : EmbyApiProvider {
                    override fun api(baseUrl: String): EmbyApi = error("Navigation tests must not connect to a server")
                },
                sessionHolder = session,
                logger = NoopNovumLogger,
            ),
            settings = settings,
        )
        composeRule.setContent {
            NovumTheme {
                CompositionLocalProvider(LocalNovumToast provides remember { NovumToastController() }) {
                    SettingsScreen(
                        onBack = { backCount++ }, onLoggedOut = {},
                        viewModel = viewModel, linePickerViewModel = lines,
                    )
                }
            }
        }
    }
}
