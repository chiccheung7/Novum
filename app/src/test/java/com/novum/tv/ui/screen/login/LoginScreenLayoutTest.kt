package com.novum.tv.ui.screen.login

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.Density
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.novum.tv.core.result.NovumResult
import com.novum.tv.data.repository.AuthRepository
import com.novum.tv.data.session.Session
import com.novum.tv.data.session.ServiceKind
import com.novum.tv.testing.NoopAuthRepository
import com.novum.tv.testing.RepoPaths
import com.novum.tv.ui.component.NovumFocusScrollTuning
import com.novum.tv.ui.theme.NovumTheme
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w1280dp-h720dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LoginScreenLayoutTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private var observedImeBottomPx = 0

    @Test
    fun centeredSingleFormHasServiceIconsAndNoBrandPanelOrSavedServerAction() {
        val viewModel = LoginViewModel(NoopAuthRepository)
        showLogin(viewModel)
        composeRule.onAllNodes(hasSetTextAction()).assertCountEquals(4)
        field(0).assertIsFocused()
        composeRule.onNode(hasText("欢迎回来")).assertIsDisplayed()
        composeRule.onNode(hasText("让精彩，\n即刻开场。")).assertDoesNotExist()
        composeRule.onNode(hasText("保存服务器")).assertDoesNotExist()
        composeRule.onNode(hasText("Emby") and hasClickAction()).assertIsSelected().assert(
            SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
        val address = field(0).fetchSemanticsNode().boundsInRoot
        assertEquals("One central form", 640f, address.center.x, 2f)
        loginButton().performScrollTo().assertIsDisplayed()
        savePreview("login-screen.png")
    }

    @Test
    fun uhdLoginUsesOnlyCodeCellsAndSecondaryMethodLink() {
        val viewModel = LoginViewModel(NoopAuthRepository)
        showLogin(viewModel)
        composeRule.onNode(hasText("UHDNow") and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick)
        composeRule.runOnIdle { assertEquals(ServiceKind.UhdNow, viewModel.state.value.serviceKind) }
        composeRule.onNode(hasText("收起") and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onAllNodes(hasSetTextAction()).assertCountEquals(1)
        val code = composeRule.onNode(hasContentDescription("8 位登录码") and hasSetTextAction()).assertIsDisplayed()
        code.performTextInput("0012 3456")
        composeRule.runOnIdle { assertEquals("00123456", viewModel.state.value.loginCode) }
        assertEquals(64f, code.fetchSemanticsNode().boundsInRoot.height, 1f)
        assertSecondaryActionsFullyVisible("使用账号密码登录")
        val method = composeRule.onNode(hasText("使用账号密码登录") and hasClickAction())
        val browser = composeRule.onNode(hasText("网页授权登录") and hasClickAction())
        method.performSemanticsAction(SemanticsActions.RequestFocus).performKeyInput { pressKey(Key.DirectionRight) }
        browser.assertIsFocused().performKeyInput { pressKey(Key.DirectionLeft) }
        method.assertIsFocused()
        savePreview("login-screen-code.png")
        composeRule.onNode(hasText("使用账号密码登录") and hasClickAction()).performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onAllNodes(hasSetTextAction()).assertCountEquals(2)
        composeRule.onNode(hasContentDescription("8 位登录码")).assertDoesNotExist()
        composeRule.onNode(hasText("密码")).assertIsDisplayed()
        composeRule.onNode(hasText("媒体客户端密码")).assertDoesNotExist()
        assertSecondaryActionsFullyVisible("使用登录码登录")
        savePreview("login-screen-password.png")
    }

    @Test
    fun uhdCodeEditingAndMethodSwitchesFollowTheControlledFormState() {
        val viewModel = LoginViewModel(NoopAuthRepository)
        showLogin(viewModel)
        composeRule.onNode(hasText("UHDNow") and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick)
        val code = composeRule.onNode(hasContentDescription("8 位登录码") and hasSetTextAction())
        code.performTextInput("00 12x3456")
        composeRule.runOnIdle { assertEquals("00123456", viewModel.state.value.loginCode) }
        code.performTextInputSelection(TextRange(2, 4))
        code.performTextInput("9 ")
        composeRule.runOnIdle { assertEquals("0093456", viewModel.state.value.loginCode) }
        assertEquals(TextRange(3), code.fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange])
        code.performTextInput("8")
        composeRule.runOnIdle { assertEquals("00983456", viewModel.state.value.loginCode) }

        composeRule.onNode(hasText("使用账号密码登录") and hasClickAction()).performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.runOnIdle { assertEquals("", viewModel.state.value.loginCode) }
        composeRule.onNode(hasContentDescription("用户名") and hasSetTextAction()).performTextInput("viewer")
        composeRule.onNode(hasContentDescription("密码") and hasSetTextAction()).performTextInput("typed-password")
        composeRule.onNode(hasText("收起") and hasClickAction()).performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.runOnIdle {
            assertEquals("viewer", viewModel.state.value.username)
            assertEquals("typed-password", viewModel.state.value.password)
        }
        composeRule.onNode(hasText("使用登录码登录") and hasClickAction()).performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.runOnIdle {
            assertEquals("", viewModel.state.value.loginCode)
            assertEquals("", viewModel.state.value.password)
        }
        composeRule.onNode(hasText("使用账号密码登录") and hasClickAction()).performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNode(hasContentDescription("用户名") and hasSetTextAction()).assertTextEquals("viewer")
        composeRule.runOnIdle {
            assertEquals("viewer", viewModel.state.value.username)
            assertEquals("", viewModel.state.value.password)
        }
    }

    @Test
    fun serverSummaryCanExpandAndCollapseWithoutSavingOrLosingTypedFields() {
        val viewModel = LoginViewModel(NoopAuthRepository)
        showLogin(viewModel)
        field(0).performTextInput("https://media.example:8443")
        composeRule.onNode(hasText("收起") and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onAllNodes(hasSetTextAction()).assertCountEquals(2)
        composeRule.onNode(hasText("https://media.example:8443")).assertIsDisplayed()
        composeRule.onNode(hasText("修改") and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick)
        field(0).assertIsFocused().assertTextEquals("media.example")
        field(1).assertTextEquals("8443")
    }

    @Test
    fun protocolSelectionChangesDefaultPortsWithoutChangingAddress() {
        val viewModel = LoginViewModel(NoopAuthRepository)
        showLogin(viewModel)
        field(0).performTextInput("media.example/emby")
        chooseProtocol("http")
        field(0).assertTextEquals("media.example/emby")
        field(1).assertTextEquals("8096")
        composeRule.runOnIdle { assertEquals("http://media.example:8096/emby", viewModel.state.value.server) }
        chooseProtocol("https")
        field(1).assertTextEquals("443")
        composeRule.runOnIdle { assertEquals("https://media.example:443/emby", viewModel.state.value.server) }
    }

    @Test
    fun pastedUrlSplitsServerPartsAndSubmitsTheExplicitSelectedServer() {
        val repository = RecordingLoginRepository()
        showLogin(LoginViewModel(repository))
        field(0).performTextInput("http://media.example:8096/emby")
        field(2).performTextInput("viewer")
        field(3).performTextInput("sample-password")
        field(0).assertTextEquals("media.example/emby")
        field(1).assertTextEquals("8096")
        composeRule.onNode(hasText("HTTP") and hasClickAction()).assertIsDisplayed()
        savePreview("login-screen-filled.png")
        loginButton().performSemanticsAction(SemanticsActions.OnClick)
        confirmHttp()
        chooseProtocol("https")
        field(1).assertTextEquals("443")
        loginButton().performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        composeRule.onNode(hasText("使用 HTTP 明文连接？")).assertDoesNotExist()
        composeRule.runOnIdle {
            assertEquals(listOf("http://media.example:8096/emby", "https://media.example:443/emby"), repository.servers)
        }
    }

    @Test
    fun imeNextMovesThroughFieldsAndDoneRequiresHttpConfirmation() {
        val repository = RecordingLoginRepository()
        showLogin(LoginViewModel(repository))
        composeRule.onAllNodes(hasSetTextAction()).assertCountEquals(4)

        field(0).assertIsFocused().performTextInput("http://tv.local:8096")
        field(0).performImeAction()
        field(1).assertIsFocused().assertTextEquals("8096").performImeAction()
        field(2).assertIsFocused().performTextInput("viewer")
        field(2).performImeAction()
        field(3).assertIsFocused().performTextInput("typed-password")
        field(3).performImeAction()

        composeRule.onNode(hasText("使用 HTTP 明文连接？")).assertIsDisplayed()
        composeRule.onNode(hasText("取消") and hasClickAction()).assertIsFocused()
        composeRule.runOnIdle {
            assertTrue("IME Done must not send credentials before confirmation", repository.servers.isEmpty())
        }

        composeRule.onNode(hasText("仍然登录") and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        composeRule.onNode(hasText("使用 HTTP 明文连接？")).assertDoesNotExist()
        composeRule.runOnIdle { assertEquals(listOf("http://tv.local:8096"), repository.servers) }
    }

    @Test
    fun editingServerRequiresNewHttpConfirmationAfterPreviousConsent() {
        val repository = RecordingLoginRepository()
        showLogin(LoginViewModel(repository))
        field(0).performTextInput("http://first.local:8096")
        field(2).performTextInput("viewer")
        field(3).performTextInput("typed-password")

        loginButton().performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNode(hasText("使用 HTTP 明文连接？")).assertIsDisplayed()
        composeRule.runOnIdle { assertTrue(repository.servers.isEmpty()) }
        composeRule.onNode(hasText("仍然登录") and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        composeRule.runOnIdle { assertEquals(1, repository.servers.size) }

        // Consent may be reused for the same address after a failed authentication attempt.
        loginButton().performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        composeRule.onNode(hasText("使用 HTTP 明文连接？")).assertDoesNotExist()
        composeRule.runOnIdle { assertEquals(2, repository.servers.size) }

        field(0).performTextReplacement("http://second.local:8096")
        loginButton().performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNode(hasText("使用 HTTP 明文连接？")).assertIsDisplayed()
        composeRule.runOnIdle {
            assertEquals("Changing the address must not reuse another server's consent", 2, repository.servers.size)
        }
        composeRule.onNode(hasText("仍然登录") and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            assertEquals(
                listOf("http://first.local:8096", "http://first.local:8096", "http://second.local:8096"),
                repository.servers,
            )
        }
    }

    @Test
    fun passwordCommitAndImeDoneInTheSameFrameStillRequireHttpConfirmation() {
        val repository = RecordingLoginRepository()
        val viewModel = LoginViewModel(repository)
        showLogin(viewModel)
        field(0).performTextInput("http://tv.local:8096")
        field(2).performTextInput("viewer")
        val done = requireNotNull(field(3).fetchSemanticsNode().config[SemanticsActions.OnImeAction].action)

        // InputConnection may commit the final text and dispatch Done before another Compose frame.
        composeRule.runOnIdle {
            viewModel.onPasswordChange("typed-password")
            done()
        }

        composeRule.onNode(hasText("使用 HTTP 明文连接？")).assertIsDisplayed()
        composeRule.runOnIdle {
            assertTrue("The latest completed form still needs consent before credentials are sent", repository.servers.isEmpty())
        }
    }

    @Test
    fun serverChangeAndImeDoneInTheSameFrameCannotReusePreviousHttpConsent() {
        val repository = RecordingLoginRepository()
        val viewModel = LoginViewModel(repository)
        showLogin(viewModel)
        field(0).performTextInput("http://first.local:8096")
        field(2).performTextInput("viewer")
        field(3).performTextInput("typed-password")
        field(3).performImeAction()
        composeRule.onNode(hasText("仍然登录") and hasClickAction())
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        composeRule.runOnIdle { assertEquals(listOf("http://first.local:8096"), repository.servers) }
        val done = requireNotNull(field(3).fetchSemanticsNode().config[SemanticsActions.OnImeAction].action)

        composeRule.runOnIdle {
            viewModel.onServerChange("http://second.local:8096")
            done()
        }

        composeRule.onNode(hasText("使用 HTTP 明文连接？")).assertIsDisplayed()
        composeRule.runOnIdle {
            assertEquals("Consent for one server must not authorize another before recomposition", 1, repository.servers.size)
        }
    }

    @Test
    @Config(qualifiers = "w800dp-h400dp-land-mdpi")
    fun dpadTraversesInputsAndEmptySubmitRestoresMissingServer() {
        val viewModel = LoginViewModel(NoopAuthRepository)
        showLogin(viewModel, width = 800, height = 400)
        field(0).assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        field(1).assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        field(2).assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        field(3).assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        rememberSwitch().assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        loginButton().assertIsFocused().assertIsDisplayed().performKeyInput { pressKey(Key.DirectionCenter) }
        field(0).assertIsFocused().assertIsDisplayed()
        composeRule.runOnIdle { assertEquals(LoginUiState.LoginField.Server, viewModel.state.value.missingField) }
    }

    @Test
    fun invalidPortFocusesThePortFieldBeforeRequestingCredentials() {
        val repository = RecordingLoginRepository()
        val viewModel = LoginViewModel(repository)
        showLogin(viewModel)
        field(0).performTextInput("media.example")
        field(1).performTextReplacement("70000")
        loginButton().performSemanticsAction(SemanticsActions.OnClick)
        field(1).assertIsFocused()
        composeRule.onNode(hasText("端口须为 1–65535")).assertExists()
        composeRule.runOnIdle {
            assertEquals(LoginUiState.LoginField.Port, viewModel.state.value.missingField)
            assertTrue(repository.servers.isEmpty())
        }
    }

    @Test
    fun imeInsetsKeepPasswordAndLoginActionAboveTheKeyboard() {
        showLogin(LoginViewModel(NoopAuthRepository))
        field(3).performSemanticsAction(SemanticsActions.RequestFocus)
        val keyboardHeightPx = 280
        dispatchImeInsets(keyboardHeightPx)
        composeRule.runOnIdle {
            assertEquals("The test must deliver real IME insets to Compose", keyboardHeightPx, observedImeBottomPx)
        }

        val keyboardTopPx = 720f - keyboardHeightPx
        field(3).performScrollTo().assertIsDisplayed()
        val passwordBounds = field(3).fetchSemanticsNode().boundsInRoot
        assertTrue("Password remains fully visible above the keyboard", passwordBounds.top >= 0f && passwordBounds.bottom <= keyboardTopPx)
        loginButton().performScrollTo().assertIsDisplayed()
        val buttonBounds = loginButton().fetchSemanticsNode().boundsInRoot
        assertTrue("Login action can scroll fully above the keyboard", buttonBounds.top >= 0f && buttonBounds.bottom <= keyboardTopPx)

        dispatchImeInsets(0)
        composeRule.runOnIdle { assertEquals(0, observedImeBottomPx) }
        field(0).performScrollTo().assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w800dp-h400dp-land-mdpi")
    fun shortViewportScrollsBetweenServerAndTheCompactLoginAction() {
        showLogin(LoginViewModel(NoopAuthRepository), width = 800, height = 400)
        composeRule.onNode(hasText("好故事，\n值得大屏看。")).assertDoesNotExist()
        field(0).assertIsDisplayed()
        loginButton().assertIsNotDisplayed()

        loginButton().performScrollTo().assertIsDisplayed()
        val buttonBounds = loginButton().fetchSemanticsNode().boundsInRoot
        assertTrue("Login action fits the narrow viewport", buttonBounds.left >= 0f && buttonBounds.right <= 800f)
        assertTrue("Login action fits the short viewport", buttonBounds.top >= 0f && buttonBounds.bottom <= 400f)
        assertTrue("Login fits the central form", buttonBounds.width <= 600f)

        field(0).performScrollTo().assertIsDisplayed()
        val addressBounds = field(0).fetchSemanticsNode().boundsInRoot
        val portBounds = field(1).fetchSemanticsNode().boundsInRoot
        assertTrue("Server editor stacks its address above protocol and port", addressBounds.bottom < portBounds.top)
    }

    @Test
    fun doubleFontKeepsProtocolRememberLabelAndLoginActionReadable() {
        showLogin(LoginViewModel(NoopAuthRepository), fontScale = 2f)
        composeRule.onNode(hasText("HTTPS"), useUnmergedTree = true).performScrollTo()
        val protocolLayouts = mutableListOf<TextLayoutResult>()
        composeRule.onNode(hasText("HTTPS"), useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(protocolLayouts) }
        composeRule.runOnIdle { assertFalse("Protocol must grow beyond its old fixed height", protocolLayouts.single().hasVisualOverflow) }

        rememberSwitch().performScrollTo()
        val labelLayouts = mutableListOf<TextLayoutResult>()
        composeRule.onNode(hasText("记住登录状态"), useUnmergedTree = true).assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(labelLayouts) }
        composeRule.runOnIdle { assertFalse("The credential choice must remain readable", labelLayouts.single().hasVisualOverflow) }
        loginButton().performScrollTo().assertIsDisplayed().performSemanticsAction(SemanticsActions.RequestFocus)
        loginButton().assertIsFocused()
    }

    @Test
    @Config(qualifiers = "w800dp-h450dp-land-mdpi")
    fun largestUiScaleKeepsTheProtocolAndLoginControlsWithinTheViewport() {
        showLogin(LoginViewModel(NoopAuthRepository), width = 800, height = 450)
        composeRule.onNode(hasText("HTTPS"), useUnmergedTree = true).assertIsDisplayed()
        loginButton().performScrollTo().assertIsDisplayed()
        rememberSwitch().performScrollTo().assertIsDisplayed()
        loginButton().performScrollTo()
        val bounds = loginButton().fetchSemanticsNode().boundsInRoot
        assertTrue(bounds.left >= 0f && bounds.right <= 800f && bounds.top >= 0f && bounds.bottom <= 450f)
        loginButton().performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
    }

    private fun showLogin(viewModel: LoginViewModel, width: Int = 1280, height: Int = 720, fontScale: Float = 1f) {
        composeRule.activityRule.scenario.onActivity { activity ->
            activity.enableEdgeToEdge()
            WindowCompat.getInsetsController(activity.window, activity.window.decorView)
                .hide(WindowInsetsCompat.Type.systemBars())
        }
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, fontScale = fontScale)) {
                val inputMode = LocalInputModeManager.current
                LaunchedEffect(Unit) { inputMode.requestInputMode(InputMode.Keyboard) }
                val imeBottomPx = WindowInsets.ime.getBottom(LocalDensity.current)
                SideEffect { observedImeBottomPx = imeBottomPx }
                NovumTheme {
                    NovumFocusScrollTuning {
                        Box(Modifier.requiredSize(width.dp, height.dp)) {
                            LoginScreen(onLoggedIn = {}, viewModel = viewModel)
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()
    }

    private fun dispatchImeInsets(bottomPx: Int) {
        composeRule.activityRule.scenario.onActivity { activity ->
            val decorView = activity.window.decorView
            assertEquals("IME assertions use the real 1280px window", 1280, decorView.width)
            assertEquals("IME assertions use the real 720px window", 720, decorView.height)
            ViewCompat.dispatchApplyWindowInsets(
                decorView,
                WindowInsetsCompat.Builder()
                    .setInsets(WindowInsetsCompat.Type.systemBars(), Insets.NONE)
                    .setVisible(WindowInsetsCompat.Type.systemBars(), false)
                    .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, bottomPx))
                    .setVisible(WindowInsetsCompat.Type.ime(), bottomPx > 0)
                    .build(),
            )
        }
        composeRule.waitForIdle()
    }

    private fun chooseProtocol(protocol: String) {
        protocolSelector().performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNode(hasText(protocol.uppercase()) and hasClickAction() and hasAnyAncestor(isDialog()))
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
    }

    private fun confirmHttp() {
        composeRule.onNode(hasText("使用 HTTP 明文连接？")).assertIsDisplayed()
        composeRule.onNode(hasText("仍然登录") and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        composeRule.onNode(hasText("使用 HTTP 明文连接？")).assertDoesNotExist()
    }

    private fun savePreview(filename: String) {
        composeRule.mainClock.advanceTimeBy(800L)
        composeRule.waitForIdle()
        shadowOf(Looper.getMainLooper()).idleFor(32L, TimeUnit.MILLISECONDS)
        val output = RepoPaths.root.resolve("app/build/reports/ui-preview/$filename")
        assertTrue(output.parentFile!!.isDirectory || output.parentFile!!.mkdirs())
        composeRule.activityRule.scenario.onActivity { activity ->
            val view = activity.window.decorView
            assertEquals("Preview uses the real window", 1280, view.width)
            assertEquals("Preview uses the real window", 720, view.height)
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            fun invalidateTree(node: android.view.View) {
                node.invalidate()
                if (node is android.view.ViewGroup) {
                    repeat(node.childCount) { invalidateTree(node.getChildAt(it)) }
                }
            }
            invalidateTree(view)
            view.draw(Canvas(bitmap))
            output.outputStream().use { stream -> assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)) }
            bitmap.recycle()
        }
        assertTrue("Preview contains image data", output.length() > 0L)
        println("UI_PREVIEW ${output.absolutePath}")
    }

    // Labels and placeholders are separate Text nodes; select the editable controls themselves.
    private fun field(index: Int) = composeRule.onAllNodes(hasSetTextAction())[index]

    private fun loginButton() = composeRule.onNode(hasText("登录") and hasClickAction())
    private fun assertSecondaryActionsFullyVisible(methodLabel: String) {
        listOf(methodLabel, "网页授权登录").forEach { label ->
            val bounds = composeRule.onNode(hasText(label) and hasClickAction()).assertIsDisplayed()
                .getUnclippedBoundsInRoot()
            assertTrue("$label fits fully above the safe viewport bottom", bounds.top >= 0.dp && bounds.bottom <= 693.dp)
        }
    }
    private fun rememberSwitch() = composeRule.onNode(hasContentDescription("记住登录状态") and hasClickAction())
    private fun protocolSelector() = composeRule.onNode((hasText("HTTPS") or hasText("HTTP")) and hasClickAction())
}

/** Keep authentication unsuccessful so repeated submissions stay on this screen. */
private class RecordingLoginRepository : AuthRepository by NoopAuthRepository {
    val servers = mutableListOf<String>()

    override suspend fun login(
        rawServer: String,
        username: String,
        password: String,
        remember: Boolean,
    ): NovumResult<Session> {
        servers += rawServer
        return NoopAuthRepository.login(rawServer, username, password, remember)
    }
}
