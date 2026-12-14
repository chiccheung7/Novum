package com.novum.tv.ui.screen.player

import android.content.Context
import android.graphics.BitmapFactory
import android.util.TypedValue
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.novum.tv.ui.theme.NovumTheme
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1280dp-h720dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlayerControlsClearLogoTest {
    @get:Rule val composeRule = createComposeRule()
    private lateinit var validLogo: String
    private lateinit var nextLogo: String
    private lateinit var missingLogo: String

    @Before
    fun prepareRealPngResource() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        fun pngUrl(resource: Int): String {
            val value = TypedValue().also { context.resources.getValue(resource, it, true) }
            assertTrue("The success fixture must be a PNG, not an adaptive drawable XML: ${value.string}",
                value.string.toString().endsWith(".png"))
            val bitmap = context.resources.openRawResource(resource).use(BitmapFactory::decodeStream)
            assertNotNull("The real resource must decode before testing the image UI", bitmap)
            requireNotNull(bitmap).recycle()
            return "android.resource://${context.packageName}/$resource"
        }
        // Resolve through this test application's Resources, which includes framework resources.
        // sym_def_app_icon is adaptive XML on API35 and was not a raster logo fixture.
        validLogo = pngUrl(android.R.drawable.ic_menu_gallery)
        nextLogo = pngUrl(android.R.drawable.ic_menu_camera)
        missingLogo = "android.resource://${context.packageName}/0"
        ShadowLog.clear()
    }

    @Test
    fun successfulLogoReplacesTheTextTitleAndKeepsTheEpisodeTitle() {
        showOverlay(mutableStateOf(validLogo))

        // A configured logo suppresses the fallback immediately; it must not be
        // visible underneath the image during the network fade-in.
        assertTrue(composeRule.onAllNodesWithText(TITLE).fetchSemanticsNodes().isEmpty())
        awaitLogo()
        composeRule.onNodeWithText(EPISODE).assertIsDisplayed()
        val bounds = composeRule.onNodeWithContentDescription(TITLE).fetchSemanticsNode().boundsInRoot
        assertTrue("Logo must retain a nonzero image viewport", bounds.width > 0f && bounds.height > 0f)
    }

    @Test
    fun failedLogoKeepsAReadableTitleInsteadOfAnEmptyHeader() {
        ShadowLog.clear()
        showOverlay(mutableStateOf(missingLogo))

        composeRule.waitUntil(timeoutMillis = 5_000) {
            ShadowLog.getLogsForTag("NovumImage").isNotEmpty()
        }
        composeRule.onNodeWithText(TITLE).assertIsDisplayed()
        composeRule.onNodeWithText(EPISODE).assertIsDisplayed()
    }

    @Test
    fun changingTheLogoUrlRestoresTheFallbackAndCanDisplayTheNextLogo() {
        val logo = mutableStateOf<String?>(validLogo)
        showOverlay(logo)
        awaitLogo()

        composeRule.runOnIdle { logo.value = missingLogo }
        // Observe the stable UI outcome for the new failing URL. A fresh Logcat entry
        // is not part of the image contract (and a cached result need not emit one).
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText(TITLE).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(TITLE).assertIsDisplayed()
        composeRule.onNodeWithText(EPISODE).assertIsDisplayed()

        // Use a different real PNG URL so success cannot be mistaken for the old image.
        composeRule.runOnIdle { logo.value = nextLogo }
        awaitLogo()
    }

    @Test
    fun seekButtonsShowTheirDefaultStepSeconds() {
        showOverlay(mutableStateOf(validLogo))

        composeRule.onNodeWithContentDescription("后退5秒").assertIsDisplayed()
        composeRule.onNodeWithText("5 秒").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("快进10秒").assertIsDisplayed()
        composeRule.onNodeWithText("10 秒").assertIsDisplayed()
    }

    @Test
    fun seekButtonsShowIndependentlyConfiguredStepSeconds() {
        showOverlay(mutableStateOf(validLogo), seekBackStepSeconds = 30, seekForwardStepSeconds = 15)

        composeRule.onNodeWithContentDescription("后退30秒").assertIsDisplayed()
        composeRule.onNodeWithText("30 秒").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("快进15秒").assertIsDisplayed()
        composeRule.onNodeWithText("15 秒").assertIsDisplayed()
    }

    private fun awaitLogo() {
        try {
            composeRule.waitUntil(timeoutMillis = 5_000) {
                composeRule.onAllNodesWithText(TITLE).fetchSemanticsNodes().isEmpty()
            }
        } catch (timeout: ComposeTimeoutException) {
            val failures = ShadowLog.getLogsForTag("NovumImage").joinToString("\n") { it.msg }
            throw AssertionError("The real PNG logo did not replace its text fallback. Image errors:\n$failures", timeout)
        }
        composeRule.mainClock.advanceTimeBy(600L)
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription(TITLE).assertIsDisplayed()
    }

    private fun showOverlay(
        logo: State<String?>,
        seekBackStepSeconds: Int = 5,
        seekForwardStepSeconds: Int = 10,
    ) {
        composeRule.setContent {
            val requesters = remember { ControlItem.entries.associateWith { FocusRequester() } }
            val progress = remember { FocusRequester() }
            NovumTheme {
                Box(Modifier.requiredSize(1280.dp, 720.dp)) {
                    PlayerControlOverlay(
                        title = TITLE,
                        logoUrl = logo.value,
                        episodeTitle = EPISODE,
                        isPlaying = true,
                        interactive = false,
                        focusedItem = ControlItem.PlayPause,
                        speedText = "1.0x",
                        scaleText = "默认",
                        seekBackStepSeconds = seekBackStepSeconds,
                        seekForwardStepSeconds = seekForwardStepSeconds,
                        alpha = remember { mutableStateOf(1f) },
                        position = remember { mutableStateOf(0L) },
                        duration = remember { mutableStateOf(60_000L) },
                        buffered = remember { mutableStateOf(0L) },
                        scrubTarget = null,
                        requesters = requesters,
                        progressRequester = progress,
                        onFocusedItemChange = {},
                        onActivate = {},
                    )
                }
            }
        }
    }

    private companion object {
        const val TITLE = "测试作品"
        const val EPISODE = "S01E02 · 第二集"
    }
}
