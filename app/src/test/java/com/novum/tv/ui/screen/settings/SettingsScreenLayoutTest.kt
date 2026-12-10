package com.novum.tv.ui.screen.settings

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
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
import com.novum.tv.data.line.LineProbe
import com.novum.tv.BuildConfig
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
import com.novum.tv.ui.LinePickerViewModel
import com.novum.tv.ui.component.LocalNovumToast
import com.novum.tv.ui.component.NovumToastController
import com.novum.tv.ui.theme.NovumTheme
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Real settings rows, with offline PNGs under app/build/reports/ui-preview/. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w1280dp-h720dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SettingsScreenLayoutTest {
    @get:Rule val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun categoryHubNavigatesWithDpadAndRestoresTheOpenedCard() {
        var backCount = 0
        showSettings(startSection = null, onBack = { backCount++ })
        composeRule.onNode(hasText("账户信息") and hasClickAction()).assertIsFocused()
        listOf("首页与外观", "播放设置", "字幕与弹幕", "网络与测速", "关于").forEach {
            composeRule.onNode(hasText(it) and hasClickAction()).assertIsDisplayed()
        }
        composeRule.onAllNodesWithText("数据与缓存").assertCountEquals(0)
        composeRule.onAllNodesWithText("团队管理").assertCountEquals(0)
        savePreview("settings-categories.png")
        composeRule.onNode(hasText("账户信息") and hasClickAction()).performKeyInput {
            keyDown(Key.DirectionRight); keyUp(Key.DirectionRight)
        }
        composeRule.onNode(hasText("首页与外观") and hasClickAction()).assertIsFocused()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithText("所有设置").assertIsFocused()
        composeRule.onNodeWithContentDescription("界面大小")
            .performSemanticsAction(SemanticsActions.RequestFocus)
        composeRule.runOnIdle { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
        composeRule.onNode(hasText("首页与外观") and hasClickAction()).assertIsFocused()
        assertEquals(0, backCount)
        composeRule.runOnIdle { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
        assertEquals(1, backCount)
    }

    @Test
    fun subtitleCategoryOwnsDanmuAndAboutOwnsCache() {
        showSettings(startSection = null)
        selectSection("字幕与弹幕")
        composeRule.onNodeWithContentDescription("默认开启字幕").assertIsDisplayed()
        composeRule.onAllNodesWithText("开启弹幕").assertCountEquals(0)
        composeRule.onNodeWithText("弹幕").performSemanticsAction(SemanticsActions.RequestFocus)
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithContentDescription("弹幕开关").assertIsDisplayed()
        composeRule.onAllNodesWithText("默认开启字幕").assertCountEquals(0)
        selectSection("关于")
        composeRule.onNodeWithText("数据与缓存").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.settings_clear_cache))
            .performScrollTo().assertIsDisplayed()
    }

    @Test
    fun narrowCategoryHubKeepsNativeTeamAndTheLastCardReachableWithLargeText() {
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 2f)) {
                NovumTheme {
                    Box(Modifier.requiredSize(432.dp, 450.dp)) {
                        SettingsCategoryHub(
                            nativeFeaturesAvailable = true,
                            lastSection = SettingsSection.Team.name,
                            onOpenSection = {},
                        )
                    }
                }
            }
        }
        val teamLabel = composeRule.activity.getString(R.string.uhd_team_title)
        composeRule.onNode(hasText(teamLabel) and hasClickAction())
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
                    Box(Modifier.width(600.dp)) { SettingRow(label, value, {}) }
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
                    Box(Modifier.width(432.dp)) { SettingRow("播放线路", value, {}) }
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
        selectSection("网络与测速")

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
        selectSection("网络与测速")

        composeRule.onNodeWithText("播放线路").assertIsDisplayed()
        composeRule.onAllNodesWithText("line.example", substring = true).assertCountEquals(0)
    }

    @Test
    fun accountInfoAndActionShareLabelAndValueEdges() {
        showSettings()

        val label = textBounds("退出登录")
        assertEquals("右栏标题与选项标签同列", label.left, textBounds("账户信息").left, 0.5f)
        assertEquals("只读行与动作行标签同列", label.left, textBounds("用户名").left, 0.5f)
        assertEquals("只读行与动作行尾值同列", textBounds("退出").right, textBounds("未登录").right, 0.5f)

        savePreview("settings-account.png")
    }

    @Test
    fun aboutShowsTheInstalledBuildVersion() {
        showSettings()
        selectSection("关于")

        composeRule.onNodeWithContentDescription("Novum").assertIsDisplayed()
        composeRule.onNodeWithText("版本号").assertIsDisplayed()
        composeRule.onNodeWithText(BuildConfig.VERSION_NAME).assertIsDisplayed()
        composeRule.onNodeWithText("检查更新").assertIsDisplayed()
        savePreview("settings-about.png")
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
        assertEquals("标题和调节行标签同列", textBounds("界面大小").left, textBounds("首页与外观").left, 0.5f)
        assertHintAbsent("画面显示不全就调小，字太小就调大")

        savePreview("settings-appearance.png")
    }

    @Test
    fun homeRecommendationsExposeTheDefaultSourceAndPersistentRewatchSwitch() {
        showSettings()
        selectSection("首页与外观")
        composeRule.onNodeWithText("推荐来源").assertIsDisplayed()
        composeRule.onNodeWithText("默认（首个媒体库）").assertIsDisplayed()
        val rewatch = composeRule.onNodeWithContentDescription("包含已看作品")
        assertEquals("关", rewatch.fetchSemanticsNode().config[SemanticsProperties.StateDescription])
        rewatch.performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        selectSection("账户信息")
        selectSection("首页与外观")
        assertEquals("开", rewatch.fetchSemanticsNode().config[SemanticsProperties.StateDescription])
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
    fun playbackActionsSwitchesSteppersAndGroupsShareTheSameColumns() {
        showSettings()
        selectSection("播放设置")

        val actionLabel = textBounds("优先视频质量")
        listOf("播放设置").forEach { text ->
            assertEquals("$text 应与动作行标签同列", actionLabel.left, textBounds(text).left, 0.5f)
        }
        composeRule.onAllNodesWithText("播放内核").assertCountEquals(0)
        composeRule.onAllNodesWithText("播放模式").assertCountEquals(0)
        val valueRight = textBounds("默认").right
        val actionRow = composeRule.onNode(hasText("优先视频质量") and hasClickAction())
            .fetchSemanticsNode().boundsInRoot
        composeRule.onNodeWithContentDescription("匹配视频刷新率").performScrollTo()
        val switchRow = composeRule.onNodeWithContentDescription("匹配视频刷新率")
            .fetchSemanticsNode().boundsInRoot
        assertEquals("独立开关与行尾值对齐，保留20dp内边距", actionRow.right - 20f, switchRow.right, 0.5f)
        assertEquals("行尾值保留20dp内边距", actionRow.right - 20f, valueRight, 0.5f)
        composeRule.onNodeWithContentDescription("快进 / 快退步长").performScrollTo()
        assertEquals("快进 / 快退步长 应与动作行标签同列", actionLabel.left, textBounds("快进 / 快退步长").left, 0.5f)
        assertEquals("调节行与动作行尾值同列", valueRight, textBounds("10 秒").right, 0.5f)
        assertHintAbsent("播放行为")
        assertHintAbsent("弹幕显示")
        assertHintAbsent("这些选项影响后续播放；音频直通还取决于电视和音响支持。")
        assertHintAbsent("弹幕可用时应用这些默认样式，播放侧栏也可随时调整。")

        savePreview("settings-playback.png")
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
    fun rightPaneActionLabelsAndValuesStayBrightAcrossFocusChanges() {
        composeRule.setContent {
            NovumTheme {
                Column {
                    SettingRow("画质", "当前画质", {})
                    SettingRow("播放线路", "当前线路", {})
                }
            }
        }
        fun assertBright(text: String) {
            val results = mutableListOf<TextLayoutResult>()
            composeRule.onNodeWithText(text, useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
            assertEquals(NovumPalette.Paper, results.single().layoutInput.style.color)
        }
        composeRule.onNode(hasText("画质") and hasClickAction())
            .performSemanticsAction(SemanticsActions.RequestFocus)
        listOf("画质", "当前画质", "播放线路", "当前线路").forEach(::assertBright)
        composeRule.onNode(hasText("播放线路") and hasClickAction())
            .performSemanticsAction(SemanticsActions.RequestFocus)
        listOf("画质", "当前画质", "播放线路", "当前线路").forEach(::assertBright)
    }

    private fun showSettings(
        snapshot: AppSettings = AppSettings(),
        onBack: () -> Unit = {},
        onLoggedOut: () -> Unit = {},
        width: Int = 1280,
        height: Int = 720,
        session: SessionHolder = SessionHolder(),
        startSection: String? = "账户信息",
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
                        SettingsScreen(onBack, onLoggedOut, viewModel = viewModel, linePickerViewModel = lines)
                    }
                }
            }
        }
        composeRule.waitForIdle()
        if (startSection != null) selectSection(startSection)
    }

    private fun selectSection(label: String) {
        if (composeRule.onAllNodesWithText("所有设置").fetchSemanticsNodes().isNotEmpty()) {
            composeRule.onNodeWithText("所有设置").performSemanticsAction(SemanticsActions.OnClick)
            composeRule.waitForIdle()
        }
        composeRule.onNode(hasText(label) and hasClickAction()).performScrollTo()
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
    }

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
        composeRule.mainClock.advanceTimeBy(800L)
        composeRule.waitForIdle()
        shadowOf(Looper.getMainLooper()).idleFor(32L, TimeUnit.MILLISECONDS)
        val output = RepoPaths.root.resolve("app/build/reports/ui-preview/$filename")
        assertTrue(output.parentFile!!.isDirectory || output.parentFile!!.mkdirs())
        composeRule.activityRule.scenario.onActivity { activity ->
            val view = activity.window.decorView
            assertEquals(width, view.width)
            assertEquals(height, view.height)
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.invalidate()
            view.draw(Canvas(bitmap))
            output.outputStream().use { stream ->
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream))
            }
            bitmap.recycle()
        }
        assertTrue("Preview must contain pixel data", output.length() > 0L)
        println("UI_PREVIEW ${output.absolutePath}")
    }
}
