package com.novum.tv.ui.screen.settings

import android.os.Build
import android.app.Application
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.foundation.layout.Column
import com.novum.tv.ui.theme.NovumPalette
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ApplicationProvider
import com.novum.tv.core.designsystem.R
import com.novum.tv.core.result.NovumResult
import com.novum.tv.data.line.LineProbe
import com.novum.tv.data.repository.MediaRepository
import com.novum.tv.model.MediaLibrary
import com.novum.tv.testing.NoopMediaRepository
import com.novum.tv.BuildConfig
import com.novum.tv.update.installedAppArchitecture
import com.novum.tv.data.remote.emby.EmbyApi
import com.novum.tv.data.remote.emby.EmbyApiProvider
import com.novum.tv.data.remote.emby.SessionHolder
import com.novum.tv.data.settings.AppSettings
import com.novum.tv.data.session.Session
import com.novum.tv.testing.FakeSettingsRepository
import com.novum.tv.testing.NoopAuthRepository
import com.novum.tv.testing.NoopNovumLogger
import com.novum.tv.testing.RecordingToastSink
import com.novum.tv.testing.RepoPaths
import com.novum.tv.ui.preview.saveCurrentPagePreview
import com.novum.tv.ui.component.NovumContentScaffold
import com.novum.tv.ui.component.NovumNavTab
import com.novum.tv.ui.component.NovumBrowseHeader
import com.novum.tv.ui.component.novumTabContentFocus
import com.novum.tv.ui.component.LocalNovumTabNavigation
import com.novum.tv.ui.component.NovumTabNavigationState
import com.novum.tv.ui.LinePickerViewModel
import com.novum.tv.ui.component.LocalNovumToast
import com.novum.tv.ui.component.NovumToastController
import com.novum.tv.ui.theme.NovumTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Real settings rows, with offline PNGs under app/build/reports/ui-preview/. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w1280dp-h720dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SettingsScreenLayoutTest {
    @get:Rule val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun currentFullSettingsPagesRenderWithProductionNavigation() {
        showSettings(includeNavigation = true, session = previewSession())
        savePreview("current-settings-account.png")
        selectSection("首页与外观")
        composeRule.onNodeWithText("电影").assertIsDisplayed()
        savePreview("current-settings-appearance.png")
        selectSection("播放设置")
        savePreview("current-settings-playback.png")
        selectSection("字幕与弹幕")
        savePreview("current-settings-subtitles.png")
        composeRule.onNodeWithContentDescription("弹幕开关").performScrollTo()
            .performSemanticsAction(SemanticsActions.RequestFocus)
        savePreview("current-settings-danmaku.png")
        selectSection("关于")
        savePreview("current-settings-about.png")
    }

    @Test
    @Config(qualifiers = "w640dp-h360dp-land-mdpi")
    fun scrollingEitherSettingsPaneKeepsTheNavigationTabsFixed() {
        showSettings(width = 640, height = 360, includeNavigation = true,
            startSection = null, snapshot = AppSettings(danmuEnabled = true))
        val header = composeRule.onNodeWithContentDescription("设置").assertIsDisplayed()
        header.performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionDown) }
        val headerBounds = header.fetchSemanticsNode().boundsInRoot
        val account = composeRule.onNode(hasText("账户信息") and hasClickAction()).assertIsFocused()
        val accountTop = account.getUnclippedBoundsInRoot().top
        fun assertHeaderFixed() {
            header.assertIsDisplayed()
            val bounds = header.fetchSemanticsNode().boundsInRoot
            assertEquals("The settings tab keeps its top position", headerBounds.top, bounds.top, 0.5f)
            assertEquals("The settings tab remains completely visible", headerBounds.height, bounds.height, 0.5f)
        }
        listOf("首页与外观", "播放设置", "字幕与弹幕", "关于").forEach { label ->
            composeRule.onNode(hasClickAction() and isFocused())
                .performKeyInput { pressKey(Key.DirectionDown) }
            composeRule.onNode(hasText(label) and hasClickAction()).assertIsFocused().assertIsDisplayed()
            assertHeaderFixed()
        }
        assertTrue("The sidebar itself must scroll to reveal its last category",
            account.getUnclippedBoundsInRoot().top < accountTop)
        composeRule.onNode(hasText("关于") and hasClickAction())
            .performKeyInput { pressKey(Key.DirectionUp) }
        composeRule.onNode(hasText("字幕与弹幕") and hasClickAction()).assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.onNodeWithContentDescription("默认开启字幕").assertIsFocused()
            .performKeyInput { repeat(9) { pressKey(Key.DirectionDown) } }
        composeRule.onNodeWithContentDescription("密度").assertIsFocused().assertIsDisplayed()
        assertHeaderFixed()
        composeRule.onNodeWithContentDescription("密度").performKeyInput { pressKey(Key.DirectionLeft) }
        composeRule.onNode(hasText("字幕与弹幕") and hasClickAction()).assertIsFocused()
            .performKeyInput { repeat(3) { pressKey(Key.DirectionUp) } }
        account.assertIsFocused().assertIsDisplayed()
            .performKeyInput { pressKey(Key.DirectionUp) }
        header.assertIsFocused().assertIsDisplayed()
        assertHeaderFixed()
    }

    @Test
    fun categoryHubNavigatesWithDpadAndRestoresTheOpenedItem() {
        var backCount = 0
        showSettings(startSection = null, onBack = { backCount++ })
        composeRule.onNode(hasText("账户信息") and hasClickAction()).assertIsFocused()
        listOf("首页与外观", "播放设置", "字幕与弹幕", "关于").forEach {
            composeRule.onNode(hasText(it) and hasClickAction()).assertIsDisplayed()
        }
        composeRule.onNode(hasText("网络与测速") and hasClickAction()).assertDoesNotExist()
        composeRule.onAllNodesWithText("数据与缓存").assertCountEquals(0)
        composeRule.onAllNodesWithText("团队管理").assertCountEquals(0)
        savePreview("settings-categories.png")
        composeRule.onNode(hasText("账户信息") and hasClickAction()).performKeyInput {
            keyDown(Key.DirectionDown); keyUp(Key.DirectionDown)
        }
        composeRule.onNode(hasText("首页与外观") and hasClickAction()).assertIsFocused()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithText("所有设置").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("界面大小").assertIsFocused()
        composeRule.runOnIdle { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
        composeRule.onNode(hasText("首页与外观") and hasClickAction()).assertIsFocused()
        assertEquals(0, backCount)
        composeRule.runOnIdle { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
        assertEquals(1, backCount)
    }

    @Test
    fun subtitleAndDanmuControlsShareOneScrollablePage() {
        showSettings(startSection = null, snapshot = AppSettings(danmuEnabled = true))
        selectSection("字幕与弹幕")
        composeRule.onNodeWithContentDescription("默认开启字幕").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("弹幕开关").assertExists()
        composeRule.onNodeWithText("字幕与音轨").assertDoesNotExist()
        composeRule.onNodeWithText("弹幕").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("默认开启字幕")
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .performKeyInput {
                pressKey(Key.DirectionDown)
            }
        composeRule.onNodeWithContentDescription("弹幕开关").assertIsFocused().assertIsDisplayed()
        composeRule.onNodeWithContentDescription("弹幕开关").performKeyInput {
            repeat(8) { pressKey(Key.DirectionDown) }
        }
        composeRule.onNodeWithContentDescription("密度").assertIsFocused().assertIsDisplayed()
        fun assertFullyVisible(label: String) {
            val node = composeRule.onNodeWithContentDescription(label).fetchSemanticsNode()
            assertEquals("$label must be entirely visible", node.size.height.toFloat(), node.boundsInRoot.height, 1f)
        }
        assertFullyVisible("密度")
        // The page identity remains visible at the end of a long settings list.
        composeRule.onNodeWithText("字幕与弹幕").assertIsSelected()
        savePreview("settings-subtitles-danmaku.png")
        composeRule.onNodeWithContentDescription("密度").performKeyInput { repeat(9) { pressKey(Key.DirectionUp) } }
        composeRule.onNodeWithContentDescription("默认开启字幕").assertIsFocused()
        assertFullyVisible("默认开启字幕")
        composeRule.onNodeWithText("首选字幕语言").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("弹幕大小").performScrollTo().assertIsDisplayed()
        selectSection("关于")
        composeRule.onNodeWithText("数据与缓存").assertDoesNotExist()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.settings_clear_cache))
            .performScrollTo().assertIsDisplayed()
    }

    @Test
    fun narrowCategoryHubKeepsNativeTeamAndTheLastCardReachableWithLargeText() {
        val tabNavigation = NovumTabNavigationState().apply { active = true }
        val sectionFocusers = SettingsSection.entries.associateWith { FocusRequester() }
        val contentFocus = FocusRequester()
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 2f)) {
                CompositionLocalProvider(LocalNovumTabNavigation provides tabNavigation) {
                    NovumTheme {
                        // 150% UI uses a 640 × 360 dp canvas. The sidebar only gets
                        // 32% of the width remaining after the scaffold's safe area.
                        NovumContentScaffold(modifier = Modifier.requiredSize(640.dp, 360.dp)) {
                            SettingsCategoryHub(
                                nativeFeaturesAvailable = true,
                                selectedSection = SettingsSection.Team,
                                sectionFocusers = sectionFocusers,
                                onSectionFocused = {},
                                contentFocus = contentFocus,
                                modifier = Modifier.fillMaxWidth(0.32f),
                            )
                        }
                    }
                }
            }
        }
        val teamLabel = composeRule.activity.getString(R.string.uhd_team_title)
        composeRule.onNode(hasText(teamLabel) and hasClickAction())
            .performScrollTo()
            .assertIsFocused().assertIsDisplayed()
            .performKeyInput {
                keyDown(Key.DirectionDown)
                keyUp(Key.DirectionDown)
            }
        composeRule.onNode(hasText("关于") and hasClickAction()).assertIsFocused().assertIsDisplayed()
        SettingsSection.entries.forEach { section ->
            val layouts = mutableListOf<TextLayoutResult>()
            composeRule.onNodeWithText(composeRule.activity.getString(section.labelRes), useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            composeRule.runOnIdle {
                assertTrue("${section.name} label must fit at large font scale", !layouts.single().hasVisualOverflow)
                if (section == SettingsSection.Appearance) {
                    assertTrue("The long label must exercise wrapping", layouts.single().lineCount > 1)
                }
            }
        }
    }

    @Test
    fun longActionValuesLeaveTheirLabelReadableAndWrapWithoutOverlap() {
        val label = "检查应用程序更新"
        val value = "已发现新版本，下载安装后生效"
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 2f)) {
                NovumTheme {
                    Box(Modifier.width(600.dp)) { SettingsRow(label, value, {}) }
                }
            }
        }
        val labelLayouts = mutableListOf<TextLayoutResult>()
        val valueLayouts = mutableListOf<TextLayoutResult>()
        val labelNode = composeRule.onNodeWithText(label, useUnmergedTree = true).assertIsDisplayed()
        val valueNode = composeRule.onNodeWithText(value, useUnmergedTree = true).assertIsDisplayed()
        labelNode.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(labelLayouts) }
        valueNode.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(valueLayouts) }
        composeRule.runOnIdle {
            assertTrue(!labelLayouts.single().hasVisualOverflow)
            assertTrue(!valueLayouts.single().hasVisualOverflow)
        }
        assertTrue(labelNode.fetchSemanticsNode().boundsInRoot.right <= valueNode.fetchSemanticsNode().boundsInRoot.left)
    }

    @Test
    @Config(qualifiers = "w800dp-h450dp-land-mdpi")
    fun largestUiScaleKeepsSettingLabelsAndBottomActionsReachable() {
        showSettings(width = 800, height = 450)
        selectSection("关于")
        val update = composeRule.onNode(hasText("检查更新") and hasClickAction())
        update.performScrollTo().assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.RequestFocus)
        update.assertIsFocused()
        selectSection("字幕与弹幕")
        composeRule.onNodeWithContentDescription("默认开启字幕")
            .performScrollTo().assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .assertIsFocused()
    }

    @Test
    fun longPinnedLineDoesNotConsumeTheSettingLabelAtLargestUiScale() {
        val value = "香港专线备用线路-".repeat(6)
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 1f)) {
                NovumTheme {
                    Box(Modifier.width(432.dp)) { SettingsRow("播放线路", value, {}) }
                }
            }
        }
        val labelLayouts = mutableListOf<TextLayoutResult>()
        composeRule.onNodeWithText("播放线路", useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(labelLayouts) }
        composeRule.runOnIdle {
            assertEquals("The action label keeps its readable width", 1, labelLayouts.single().lineCount)
        }
        val valueLayouts = mutableListOf<TextLayoutResult>()
        composeRule.onNodeWithText(value, useUnmergedTree = true).assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(valueLayouts) }
        composeRule.runOnIdle { assertTrue(!valueLayouts.single().hasVisualOverflow) }
    }

    @Test
    fun playbackLineShowsItsSavedFriendlyNameWhenTheDirectoryIsUnavailable() {
        val url = "https://line.example/emby"
        val session = SessionHolder().apply {
            update(Session(url, "test-token", "user-a", "Test user", "", "device-1"))
        }
        showSettings(
            snapshot = AppSettings(
                pinnedLineUrl = url,
                pinnedLineName = "中国大陆优化",
                pinnedLineAccountKey = requireNotNull(session.playbackPrefsNamespace()),
            ),
            session = session,
        )
        selectSection("播放设置")

        composeRule.onNodeWithText("中国大陆优化").assertIsDisplayed()
        composeRule.onAllNodesWithText("line.example", substring = true).assertCountEquals(0)
    }

    @Test
    fun playbackLineNeverShowsTheLegacyAddressNameWhileResolvingAnUnavailableDirectory() {
        val url = "https://line.example/emby"
        val session = SessionHolder().apply {
            update(Session(url, "test-token", "user-a", "Test user", "", "device-1"))
        }
        showSettings(
            snapshot = AppSettings(
                pinnedLineUrl = url,
                pinnedLineName = "line.example/emby",
                pinnedLineAccountKey = requireNotNull(session.playbackPrefsNamespace()),
            ),
            session = session,
        )
        selectSection("播放设置")

        composeRule.onNodeWithText("播放线路").assertIsDisplayed()
        composeRule.onAllNodesWithText("line.example", substring = true).assertCountEquals(0)
    }

    private object PreviewLibraries : MediaRepository by NoopMediaRepository {
        override suspend fun libraries() = NovumResult.Success(listOf(
            MediaLibrary("movies", "电影", "movies", null, null),
            MediaLibrary("recent", "全库追新", null, null, null),
        ))
    }

    private fun previewSession() = SessionHolder().apply {
        update(Session("https://preview.example", "demo", "account-123", "小满", "", "device"))
    }

    @Test
    fun accountShowsANameAndNoDuplicateLabelsOrUserId() {
        showSettings(session = previewSession())

        val label = textBounds("当前登录")
        assertTrue("分类标识位于设置列表左侧", sidebarBounds("账户信息").right < label.left)
        assertEquals("只读行与动作行标签同列", label.left, textBounds("用户名").left, 0.5f)
        composeRule.onNodeWithText("小满").assertIsDisplayed()
        composeRule.onNodeWithText("account-123").assertDoesNotExist()
        composeRule.onNodeWithText("退出").assertDoesNotExist()
        assertTrue(label.right < composeRule.onNodeWithText("退出登录").fetchSemanticsNode().boundsInRoot.left)
        composeRule.onAllNodesWithText("账户信息").assertCountEquals(1)
        composeRule.onNodeWithText("用户名、订阅与使用情况").assertDoesNotExist()

        savePreview("settings-account.png")
    }

    @Test
    fun aboutShowsTheInstalledBuildVersion() {
        showSettings()
        selectSection("关于")

        composeRule.onAllNodesWithContentDescription("Novum").assertCountEquals(0)
        composeRule.onNodeWithText("Novum").assertDoesNotExist()
        composeRule.onNodeWithText("架构版本").assertDoesNotExist()
        composeRule.onNodeWithText("检查 GitHub 稳定版").assertDoesNotExist()
        composeRule.onNodeWithText("版本号").assertIsDisplayed()
        val architecture = installedAppArchitecture(
            nativeLibraryDir = composeRule.activity.applicationInfo.nativeLibraryDir,
            deviceSupportedAbis = Build.SUPPORTED_ABIS.toList(),
        )
        composeRule.onNodeWithText("$architecture ${BuildConfig.VERSION_NAME}").assertIsDisplayed()
        composeRule.onNodeWithText("检查更新").assertIsDisplayed()
        composeRule.onNodeWithText("清除图片缓存").assertIsDisplayed()
        composeRule.onNodeWithText("数据与缓存").assertDoesNotExist()
        composeRule.onNodeWithText("0 KB").assertDoesNotExist()
        val updateBounds = composeRule.onNode(hasText("检查更新") and hasClickAction())
            .fetchSemanticsNode().boundsInRoot
        val clearCacheBounds = composeRule.onNode(hasText("清除图片缓存") and hasClickAction())
            .fetchSemanticsNode().boundsInRoot
        assertTrue("图片缓存位于应用更新前", clearCacheBounds.bottom < updateBounds.top)
        savePreview("settings-about.png")
        composeRule.onNode(hasText("清除图片缓存") and hasClickAction())
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .performKeyInput { keyDown(Key.DirectionDown); keyUp(Key.DirectionDown) }
        composeRule.onNode(hasText("检查更新") and hasClickAction()).assertIsFocused()
    }

    @Test
    fun backFromAnAboutActionReturnsToTheSelectedSectionThenLeavesSettings() {
        var backCount = 0
        showSettings(onBack = { backCount++ })
        selectSection("关于")
        composeRule.onNode(hasText("检查更新") and hasClickAction())
            .performSemanticsAction(SemanticsActions.RequestFocus)
        composeRule.runOnIdle { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
        composeRule.onNode(hasText("关于") and hasClickAction()).assertIsFocused()
        assertEquals(0, backCount)

        composeRule.runOnIdle { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
        assertEquals(1, backCount)
    }

    @Test
    fun appearanceKeepsScaleControlAndRemovesExtraHint() {
        showSettings()
        selectSection("首页与外观")

        composeRule.onNodeWithText("界面大小").assertIsDisplayed()
        composeRule.onNodeWithText("100%", useUnmergedTree = true).assertIsDisplayed()
        assertTrue("分类标识位于调节行左侧", sidebarBounds("首页与外观").right < textBounds("界面大小").left)
        assertHintAbsent("画面显示不全就调小，字太小就调大")

        savePreview("settings-appearance.png")
    }

    @Test
    fun appearanceHidesTheRemovedWatchedFilter() {
        showSettings()
        selectSection("首页与外观")
        composeRule.onNodeWithText("推荐来源").assertIsDisplayed()
        composeRule.onNodeWithText("暂无可用媒体库").assertIsDisplayed()
        composeRule.onNodeWithText("推荐来源").assertHasNoClickAction()
        composeRule.onNodeWithContentDescription("包含已看作品").assertDoesNotExist()
        savePreview("settings-home.png")
    }

    @Test
    fun playbackUsesOnePersistentSwitchForBothMarkerTypes() {
        showSettings(AppSettings(autoSkipMarkers = true, skipIntro = true, skipIntroSeconds = 120))
        selectSection("播放设置")
        val combined = composeRule.onNodeWithContentDescription("自动跳过片头/片尾")
        combined.performScrollTo()
        assertEquals("开", combined.fetchSemanticsNode().config[SemanticsProperties.StateDescription])
        composeRule.onAllNodesWithText("自动跳过片头").assertCountEquals(0)
        composeRule.onAllNodesWithText("自动跳过片尾").assertCountEquals(0)
        composeRule.onAllNodesWithText("未标记时跳过固定片头").assertCountEquals(0)
        composeRule.onAllNodesWithText("片头时长").assertCountEquals(0)
        combined.performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals("关", combined.fetchSemanticsNode().config[SemanticsProperties.StateDescription])
        selectSection("账户信息")
        selectSection("播放设置")
        combined.performScrollTo()
        assertEquals("关", combined.fetchSemanticsNode().config[SemanticsProperties.StateDescription])
        combined.performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals("开", combined.fetchSemanticsNode().config[SemanticsProperties.StateDescription])
        composeRule.onAllNodesWithText("未标记时跳过固定片头").assertCountEquals(0)
        composeRule.onAllNodesWithText("片头时长").assertCountEquals(0)
    }

    @Test
    fun playbackLabelsRemainStaticAndOnlyTheAlignedValuesAreClickable() {
        showSettings()
        selectSection("播放设置")

        val actionLabel = textBounds("优先视频质量")
        assertTrue("分类标识位于设置列表左侧", sidebarBounds("播放设置").right < actionLabel.left)
        composeRule.onAllNodesWithText("播放内核").assertCountEquals(0)
        composeRule.onAllNodesWithText("播放模式").assertCountEquals(0)
        val actionRow = composeRule.onNodeWithContentDescription("优先视频质量")
            .fetchSemanticsNode().boundsInRoot
        composeRule.onAllNodesWithText("匹配视频刷新率").assertCountEquals(0)
        composeRule.onAllNodesWithContentDescription("多线程缓冲").assertCountEquals(0)
        composeRule.onAllNodesWithContentDescription("自动联播").assertCountEquals(0)
        composeRule.onAllNodesWithText("多线程缓冲").assertCountEquals(0)
        val switchRow = composeRule.onNodeWithContentDescription("音频直通")
            .fetchSemanticsNode().boundsInRoot
        assertTrue("Only the value is inside the focus target", actionLabel.right < actionRow.left)
        composeRule.onNodeWithText("优先视频质量").assertHasNoClickAction()
        composeRule.onNodeWithText("音频直通").assertHasNoClickAction()
        assertEquals("开关和选项的右侧对齐", actionRow.right, switchRow.right, 0.5f)
        val backStep = composeRule.onNodeWithContentDescription("快退步长").performScrollTo()
        assertEquals("5 秒", backStep.fetchSemanticsNode().config[SemanticsProperties.StateDescription])
        val forwardStep = composeRule.onNodeWithContentDescription("快进步长").performScrollTo()
        assertEquals("10 秒", forwardStep.fetchSemanticsNode().config[SemanticsProperties.StateDescription])
        assertHintAbsent("播放行为")
        assertHintAbsent("弹幕显示")
        assertHintAbsent("这些选项影响后续播放；音频直通还取决于电视和音响支持。")
        assertHintAbsent("弹幕可用时应用这些默认样式，播放侧栏也可随时调整。")

        savePreview("settings-playback.png")
    }

    @Test
    fun playbackSwitchChangesOnlyOnCenterAndLeftReturnsToTheSection() {
        showSettings()
        selectSection("播放设置")
        val category = composeRule.onNode(hasText("播放设置") and hasClickAction())
        val switch = composeRule.onNodeWithContentDescription("音频直通")
        switch.performScrollTo().performSemanticsAction(SemanticsActions.RequestFocus)
            .performKeyInput { pressKey(Key.DirectionCenter) }
        assertEquals("关", switch.fetchSemanticsNode().config[SemanticsProperties.StateDescription])
        switch.performKeyInput { pressKey(Key.DirectionRight) }
        switch.assertIsFocused()
        assertEquals("关", switch.fetchSemanticsNode().config[SemanticsProperties.StateDescription])
        switch.performKeyInput { pressKey(Key.DirectionLeft) }
        category.assertIsFocused().assertIsSelected().performKeyInput { pressKey(Key.DirectionRight) }
        switch.assertIsFocused()
        composeRule.onAllNodesWithContentDescription("多线程缓冲").assertCountEquals(0)
        composeRule.onAllNodesWithText("自动联播").assertCountEquals(0)
    }

    @Test
    fun audioLanguageLivesInPlaybackAndKeepsLegacyChineseIndependentOfSubtitleScripts() {
        showSettings(AppSettings(audioLanguage = "zht", subtitleLanguage = "chi"), startSection = "播放设置")
        composeRule.onNodeWithContentDescription("首选字幕语言").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("优先视频质量")
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .performKeyInput { pressKey(Key.DirectionDown) }
        val audio = composeRule.onNodeWithContentDescription("首选音频语言").assertIsFocused()
        assertEquals("中文", audio.fetchSemanticsNode().config[SemanticsProperties.StateDescription])
        audio.performKeyInput { pressKey(Key.DirectionCenter) }
        fun option(label: String) = composeRule.onNode(hasText(label) and hasAnyAncestor(isDialog()))
        listOf("默认", "中文", "英语", "日语", "韩语").forEach { option(it).assertExists() }
        listOf("简体中文", "繁体中文", "中英双语").forEach { option(it).assertDoesNotExist() }
        option("中文").assertIsSelected()
        option("日语").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals("日语", audio.fetchSemanticsNode().config[SemanticsProperties.StateDescription])

        selectSection("字幕与弹幕")
        composeRule.onNodeWithContentDescription("首选音频语言").assertDoesNotExist()
        val subtitle = composeRule.onNodeWithContentDescription("首选字幕语言")
        assertEquals("简体中文", subtitle.fetchSemanticsNode().config[SemanticsProperties.StateDescription])
        subtitle.performSemanticsAction(SemanticsActions.OnClick)
        listOf("简体中文", "繁体中文", "中英双语").forEach { option(it).assertExists() }
        option("中文").assertDoesNotExist()
    }

    @Test
    fun forwardAndBackStepsCanBeSelectedIndependently() {
        showSettings()
        selectSection("播放设置")
        val back = composeRule.onNodeWithContentDescription("快退步长").performScrollTo()
        val forward = composeRule.onNodeWithContentDescription("快进步长").performScrollTo()
        assertEquals("5 秒", back.fetchSemanticsNode().config[SemanticsProperties.StateDescription])
        assertEquals("10 秒", forward.fetchSemanticsNode().config[SemanticsProperties.StateDescription])

        back.performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNode(hasText("15 秒") and hasAnyAncestor(isDialog()))
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals("15 秒", back.fetchSemanticsNode().config[SemanticsProperties.StateDescription])
        assertEquals("10 秒", forward.fetchSemanticsNode().config[SemanticsProperties.StateDescription])

        forward.performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNode(hasText("30 秒") and hasAnyAncestor(isDialog()))
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals("15 秒", back.fetchSemanticsNode().config[SemanticsProperties.StateDescription])
        assertEquals("30 秒", forward.fetchSemanticsNode().config[SemanticsProperties.StateDescription])
    }

    @Test
    fun subtitleSettingsKeepLocalControlsAndOmitServerBurnInOptionAndHint() {
        showSettings()
        selectSection("字幕与弹幕")
        composeRule.onNodeWithText("默认开启字幕").assertIsDisplayed()
        composeRule.onAllNodesWithText("ASS 字幕烧录保样式").assertCountEquals(0)
        composeRule.onAllNodesWithText("服务器转码支持").assertCountEquals(0)
        savePreview("settings-subtitles.png")
    }

    @Test
    fun logoutRequiresConfirmationAndCancelLeavesTheSessionAlone() {
        var loggedOut = false
        showSettings(onLoggedOut = { loggedOut = true })
        selectSection("账户信息")

        composeRule.onNode(hasText("退出登录") and hasClickAction())
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithText("退出登录？").assertIsDisplayed()
        val overlayBounds = composeRule.onNodeWithTag(SETTINGS_LOGOUT_OVERLAY_TAG)
            .fetchSemanticsNode().boundsInRoot
        assertTrue("logout confirmation should occupy a wide lower-screen overlay", overlayBounds.width > 900f)
        assertTrue("logout confirmation should be anchored near the lower screen edge", overlayBounds.bottom > 600f)
        composeRule.onNodeWithText("取消").assertIsFocused()
        composeRule.runOnIdle { assertTrue(!loggedOut) }

        composeRule.onNodeWithText("取消").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onAllNodesWithText("退出登录？").assertCountEquals(0)
        composeRule.runOnIdle { assertTrue(!loggedOut) }

        composeRule.onNode(hasText("退出登录") and hasClickAction())
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithText("确认退出").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        composeRule.runOnIdle { assertTrue(loggedOut) }
    }

    @Test
    fun rightPaneActionsMaintainContrastAcrossFocusChanges() {
        composeRule.setContent {
            NovumTheme {
                Column {
                    SettingsRow("画质", "当前画质", {})
                    SettingsRow("播放线路", "当前线路", {})
                }
            }
        }
        fun assertColor(text: String, expected: androidx.compose.ui.graphics.Color) {
            val results = mutableListOf<TextLayoutResult>()
            composeRule.onNodeWithText(text, useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
            assertEquals(expected, results.single().layoutInput.style.color)
        }
        composeRule.onNodeWithContentDescription("画质")
            .performSemanticsAction(SemanticsActions.RequestFocus)
        assertColor("画质", NovumPalette.Paper)
        assertColor("当前画质", NovumPalette.ControlInk)
        assertColor("播放线路", NovumPalette.Paper)
        assertColor("当前线路", NovumPalette.ControlLabel)
        composeRule.onNodeWithContentDescription("播放线路")
            .performSemanticsAction(SemanticsActions.RequestFocus)
        assertColor("画质", NovumPalette.Paper)
        assertColor("当前画质", NovumPalette.ControlLabel)
        assertColor("播放线路", NovumPalette.Paper)
        assertColor("当前线路", NovumPalette.ControlInk)
    }

    @Test
    fun categoryLabelsAndIconsStayVerticallyCenteredInsideEachRow() {
        showSettings(includeNavigation = true, session = previewSession())
        val sections = listOf(
            "账户信息" to "Account",
            "首页与外观" to "Appearance",
            "播放设置" to "Playback",
            "字幕与弹幕" to "Subtitle",
            "关于" to "About",
        )
        sections.forEach { (label, key) ->
            val row = sidebarBounds(label)
            val text = composeRule.onNodeWithText(label).fetchSemanticsNode().boundsInRoot
            val icon = composeRule.onNodeWithTag("settings-section-icon-$key", useUnmergedTree = true)
                .fetchSemanticsNode().boundsInRoot
            val rowCenter = (row.top + row.bottom) / 2f
            val textCenter = (text.top + text.bottom) / 2f
            val iconCenter = (icon.top + icon.bottom) / 2f
            assertEquals("$label text must be centered in its row", rowCenter, textCenter, 1.5f)
            assertEquals("$label icon must be centered in its row", rowCenter, iconCenter, 1.5f)
            assertEquals("$label text and icon must share a center line", textCenter, iconCenter, 1.5f)
        }
    }

    private fun showSettings(
        snapshot: AppSettings = AppSettings(),
        onBack: () -> Unit = {},
        onLoggedOut: () -> Unit = {},
        width: Int = 1280,
        height: Int = 720,
        session: SessionHolder = SessionHolder(),
        startSection: String? = "账户信息",
        includeNavigation: Boolean = false,
    ) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val settings = FakeSettingsRepository(snapshot)
        val viewModel = SettingsViewModel(
            settingsRepository = settings,
            authRepository = NoopAuthRepository,
            sessionHolder = session,
            toast = RecordingToastSink(),
            logger = NoopNovumLogger,
            appContext = context,
            mediaRepository = if (includeNavigation) PreviewLibraries else null,
        )
        val lines = LinePickerViewModel(
            sessionHolder = session,
            lineProbe = LineProbe(
                clients = object : EmbyApiProvider {
                    override fun api(baseUrl: String): EmbyApi = error("Layout tests must not connect to a server")
                },
                sessionHolder = session,
                logger = NoopNovumLogger,
            ),
            settings = settings,
        )
        composeRule.activityRule.scenario.onActivity { activity ->
            activity.enableEdgeToEdge()
            WindowCompat.getInsetsController(activity.window, activity.window.decorView)
                .hide(WindowInsetsCompat.Type.systemBars())
        }
        composeRule.setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(1f, fontScale = 1f),
                LocalNovumToast provides NovumToastController(),
            ) {
                NovumTheme {
                    Box(Modifier.requiredSize(width.dp, height.dp)) {
                        if (includeNavigation) {
                            val navigation = remember {
                                NovumTabNavigationState().apply { active = true; headerAvailable = true }
                            }
                            CompositionLocalProvider(LocalNovumTabNavigation provides navigation) {
                                SettingsScreen(onBack, onLoggedOut, viewModel = viewModel, linePickerViewModel = lines,
                                    modifier = Modifier.fillMaxSize().novumTabContentFocus())
                                NovumBrowseHeader(NovumNavTab.Settings, {}, nativeFeaturesAvailable = viewModel.nativeFeaturesAvailable)
                            }
                        } else {
                            SettingsScreen(onBack, onLoggedOut, viewModel = viewModel, linePickerViewModel = lines)
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()
        if (startSection != null) selectSection(startSection)
    }

    private fun selectSection(label: String) {
        val sidebar = composeRule.onNode(hasText(label) and hasClickAction())
        sidebar.performScrollTo().performSemanticsAction(SemanticsActions.RequestFocus)
        composeRule.waitForIdle()
        sidebar.assertIsFocused().assertIsSelected()
        // JetStream previews the new right page on focus. Confirm only after
        // that composition has replaced the old page, as a real OK press does.
        sidebar.performKeyInput { keyDown(Key.DirectionCenter); keyUp(Key.DirectionCenter) }
        composeRule.waitForIdle()
    }

    private fun sidebarBounds(text: String): Rect = composeRule
        .onNode(hasText(text) and hasClickAction()).fetchSemanticsNode().boundsInRoot

    /** Prefer the section title if another label shares the same text. */
    private fun textBounds(text: String): Rect = composeRule
        .onAllNodesWithText(text, useUnmergedTree = true)
        .fetchSemanticsNodes()
        .maxBy { it.boundsInRoot.left }
        .boundsInRoot

    private fun assertHintAbsent(text: String) {
        composeRule.onAllNodesWithText(text).assertCountEquals(0)
    }

    private fun savePreview(filename: String, width: Int = 1280, height: Int = 720) {
        val output = RepoPaths.root.resolve("app/build/reports/ui-preview/$filename")
        composeRule.saveCurrentPagePreview(composeRule.activity, output, expectedWidth = width, expectedHeight = height)
    }
}
