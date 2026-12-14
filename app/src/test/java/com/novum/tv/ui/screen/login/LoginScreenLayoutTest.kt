package com.novum.tv.ui.screen.login

import android.app.Application
import com.novum.tv.data.session.ServiceKind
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.novum.tv.core.result.NovumResult
import com.novum.tv.data.repository.AuthRepository
import com.novum.tv.data.repository.LoginIntent
import com.novum.tv.data.session.Session
import com.novum.tv.testing.NoopAuthRepository
import com.novum.tv.testing.RepoPaths
import com.novum.tv.ui.preview.saveCurrentPagePreview
import com.novum.tv.ui.component.NovumFocusScrollTuning
import com.novum.tv.ui.theme.NovumTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Native step-flow acceptance: real TV focus, controlled editors and IME insets. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w960dp-h540dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LoginScreenLayoutTest {
    @get:Rule val composeRule = createAndroidComposeRule<ComponentActivity>()
    private var observedImeBottomPx = 0

    @Test
    fun providerPageHasOnlyAvailableProvidersAndRestoresTheSelectedCardOnBack() {
        showLogin(LoginViewModel(NoopAuthRepository))
        composeRule.onNode(hasText("选择媒体服务")).assertIsDisplayed()
        composeRule.onNode(hasText("开启手机投屏")).assertDoesNotExist()
        composeRule.onAllNodes(hasSetTextAction()).assertCountEquals(0)
        action("Emby").assertIsFocused().assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        action("Jellyfin").assertIsDisplayed()
        listOf("连接已有的 Emby 或 UHDNow 服务", "连接自己的媒体库", "使用 UHDNow 账号登录", "首次登录需设置服务器",
            "方向键选择　　OK 确认　　遥控器返回上一步").forEach { text ->
            composeRule.onNode(hasText(text)).assertDoesNotExist()
        }
        savePreview("login-providers.png")
        assertFocusedChoiceHasVisibleEdges("Emby")

        action("Emby").performKeyInput { pressKey(Key.DirectionRight) }
        action("Jellyfin").assertIsFocused()
        action("Jellyfin").performKeyInput { pressKey(Key.DirectionRight) }
        action("UHDNow").assertIsFocused()
        composeRule.mainClock.advanceTimeBy(300)
        assertFocusedChoiceHasVisibleEdges("UHDNow")
        val label = mutableListOf<TextLayoutResult>()
        composeRule.onNode(hasText("UHDNow"), useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(label) }
        assertEquals("Keep the service name on one line", 1, label.single().lineCount)
        assertFalse(label.single().hasVisualOverflow)
        savePreview("login-provider-uhd-focused.png")
        action("UHDNow").performKeyInput { pressKey(Key.DirectionCenter) }
        composeRule.onNode(hasText("选择登录方式")).assertIsDisplayed()
        composeRule.onAllNodes(hasSetTextAction()).assertCountEquals(0)
        action("登录码").assertIsFocused()
        listOf("选择一种方式继续", "在其他设备获取八位数字码", "使用 UHDNow 账号登录").forEach { text ->
            composeRule.onNode(hasText(text)).assertDoesNotExist()
        }
        composeRule.onNode(hasText("浏览器授权") and hasClickAction()).assertDoesNotExist()
        composeRule.onNode(hasText("网页授权登录") and hasClickAction()).assertDoesNotExist()
        savePreview("login-methods.png")
        pressBack()
        action("UHDNow").assertIsFocused()
        assertNoBackAction()
    }

    @Test
    fun firstCodeLoginConfiguresSplitServerFieldsThenShowsOnlyTheCodeAndClearsItAfterFailure() {
        val repository = RecordingLoginRepository()
        val viewModel = LoginViewModel(repository)
        showLogin(viewModel)
        chooseUhdMethod("登录码")
        composeRule.onNode(hasText("设置服务器地址")).assertIsDisplayed()
        composeRule.onAllNodes(hasSetTextAction()).assertCountEquals(2)
        input("端口").assertTextEquals("443")
        input("服务器地址").assertIsFocused().performTextInput("https://api.example/base")
        savePreview("login-server-setup.png")
        click("保存并继续")
        composeRule.onNode(hasText("输入登录码")).assertIsDisplayed()
        composeRule.onAllNodes(hasSetTextAction()).assertCountEquals(1)
        input("8 位登录码").assertIsFocused().performTextInput("00123456")
        composeRule.runOnIdle { assertTrue("An eighth digit never automatically exchanges a one-time code", repository.codes.isEmpty()) }
        savePreview("login-code.png")
        click("登录")
        composeRule.runOnIdle {
            assertEquals(listOf("00123456"), repository.codes)
            assertEquals(listOf("https://api.example/base"), repository.servers)
            assertEquals("", viewModel.state.value.loginCode)
        }
        input("8 位登录码").assertIsFocused()
        composeRule.onNode(hasText("输入登录码")).assertIsDisplayed()
        composeRule.runOnIdle { assertEquals(1, repository.codes.size) }
    }

    @Test
    fun methodBackRestoresThePasswordCardAndTheConfiguredServerIsReused() {
        val viewModel = LoginViewModel(NoopAuthRepository)
        showLogin(viewModel)
        chooseUhdMethod("账号密码")
        configureServer("https://api.example/base")
        composeRule.onNode(hasText("账号密码登录")).assertIsDisplayed()
        composeRule.onAllNodes(hasSetTextAction()).assertCountEquals(2)
        input("用户名").performTextInput("viewer")
        input("密码").performTextInput("private-password")
        val passwordBounds = input("密码").fetchSemanticsNode().boundsInRoot
        val serverBounds = action("更换服务器").fetchSemanticsNode().boundsInRoot
        val rememberBounds = rememberSwitch().fetchSemanticsNode().boundsInRoot
        val loginBounds = action("登录").fetchSemanticsNode().boundsInRoot
        assertTrue("Move the configured server below the password row", serverBounds.top >= passwordBounds.bottom)
        assertTrue("Keep remember and login aligned as one TV control row", abs(rememberBounds.top - loginBounds.top) <= 8f)
        assertTrue("Leave room for the login action in the row", loginBounds.left > rememberBounds.right - 8f)
        composeRule.onNode(hasContentDescription("8 位登录码")).assertDoesNotExist()
        savePreview("login-password.png")

        pressBack()
        action("账号密码").assertIsFocused()
        click("账号密码")
        composeRule.onNode(hasText("账号密码登录")).assertIsDisplayed()
        composeRule.onNode(hasText("设置服务器地址")).assertDoesNotExist()
        composeRule.runOnIdle {
            assertEquals("https://api.example/base", viewModel.state.value.server)
            assertEquals("", viewModel.state.value.password)
        }
    }

    @Test
    fun cancellingServerEditDiscardsTheDraftAndSavingANewServerDropsCredentials() {
        val viewModel = LoginViewModel(NoopAuthRepository)
        showLogin(viewModel)
        click("Emby")
        configureServer("https://emby.example/emby")
        input("用户名").performTextInput("viewer")
        input("密码").performTextInput("private-password")
        click("更换服务器")
        input("服务器地址").assertTextEquals("emby.example/emby")
            .performTextReplacement("https://unsaved.example/emby")
        pressBack()
        composeRule.onNode(hasText("账号密码登录")).assertIsDisplayed()
        action("更换服务器").assertIsFocused()
        composeRule.runOnIdle { assertEquals("https://emby.example:443/emby", viewModel.state.value.server) }
        click("更换服务器")
        input("服务器地址").assertTextEquals("emby.example/emby")
            .performTextReplacement("https://new.example/emby")
        click("保存并继续")
        composeRule.runOnIdle {
            assertEquals("https://new.example:443/emby", viewModel.state.value.server)
            assertEquals("", viewModel.state.value.password)
            assertEquals("", viewModel.state.value.loginCode)
        }
    }

    @Test
    fun codeEditingKeepsLeadingZerosSelectionAndSingleEditorSemantics() {
        val repository = RecordingLoginRepository()
        val viewModel = LoginViewModel(repository)
        showLogin(viewModel)
        chooseUhdMethod("登录码")
        configureServer("https://api.example")
        val code = input("8 位登录码")
        code.performTextInput("00 12x3456")
        composeRule.runOnIdle { assertEquals("00123456", viewModel.state.value.loginCode) }
        code.performTextInputSelection(TextRange(2, 4))
        code.performTextInput("9 ")
        composeRule.runOnIdle { assertEquals("0093456", viewModel.state.value.loginCode) }
        assertEquals(TextRange(3), code.fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange])
        code.performTextInput("8")
        composeRule.runOnIdle {
            assertEquals("00983456", viewModel.state.value.loginCode)
            assertTrue(repository.codes.isEmpty())
        }
        composeRule.onAllNodes(hasSetTextAction()).assertCountEquals(1)
        pressBack()
        action("登录码").assertIsFocused()
        click("账号密码")
        composeRule.runOnIdle { assertEquals("", viewModel.state.value.loginCode) }
    }

    @Test
    fun passwordStaysFullyHiddenAndImeNextMovesToItsEditor() {
        val viewModel = LoginViewModel(NoopAuthRepository)
        showLogin(viewModel)
        click("Emby")
        configureServer("https://emby.example")
        input("用户名").assertIsFocused().performTextInput("viewer")
        input("用户名").performImeAction()
        val password = input("密码").assertIsFocused()
        password.performTextInput("secret")
        password.assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password))
        val layouts = mutableListOf<TextLayoutResult>()
        password.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertTrue(layouts.isNotEmpty())
        assertFalse("The password editor never reveals the last character", layouts.single().layoutInput.text.text.any { it in "secret" })
        password.performTextInputSelection(TextRange(2, 4))
        password.performTextInput("xy")
        composeRule.runOnIdle { assertEquals("sexyet", viewModel.state.value.password) }
        assertEquals(TextRange(4), password.fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange])
    }

    @Test
    fun imeDoneRequiresHttpConfirmationAndChangedServerRequiresFreshConsent() {
        val repository = RecordingLoginRepository()
        showLogin(LoginViewModel(repository))
        click("Emby")
        configureServer("http://first.local:8096/emby")
        input("用户名").performTextInput("viewer")
        input("用户名").performImeAction()
        input("密码").assertIsFocused().performTextInput("typed-password")
        input("密码").performImeAction()
        composeRule.onNode(hasText("使用 HTTP 明文连接？")).assertIsDisplayed()
        action("取消").assertIsFocused()
        composeRule.runOnIdle { assertTrue(repository.servers.isEmpty()) }
        action("仍然登录").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.runOnIdle { assertEquals(listOf("http://first.local:8096/emby"), repository.servers) }

        click("登录")
        composeRule.onNode(hasText("使用 HTTP 明文连接？")).assertDoesNotExist()
        composeRule.runOnIdle { assertEquals(2, repository.servers.size) }
        click("更换服务器")
        input("服务器地址").performTextReplacement("http://second.local:8096/emby")
        click("保存并继续")
        input("用户名").performTextReplacement("viewer")
        input("密码").performTextInput("new-password")
        click("登录")
        composeRule.onNode(hasText("使用 HTTP 明文连接？")).assertIsDisplayed()
        composeRule.runOnIdle { assertEquals(2, repository.servers.size) }
        action("仍然登录").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.runOnIdle { assertEquals("http://second.local:8096/emby", repository.servers.last()) }
    }

    @Test
    fun finalPasswordCommitAndImeDoneInOneFrameStillRequireHttpConsent() {
        val repository = RecordingLoginRepository()
        val viewModel = LoginViewModel(repository)
        showLogin(viewModel)
        click("Emby")
        configureServer("http://tv.local:8096")
        input("用户名").performTextInput("viewer")
        val done = requireNotNull(input("密码").fetchSemanticsNode().config[SemanticsActions.OnImeAction].action)
        composeRule.runOnIdle {
            viewModel.onPasswordChange("typed-password")
            done()
        }
        composeRule.onNode(hasText("使用 HTTP 明文连接？")).assertIsDisplayed()
        composeRule.runOnIdle { assertTrue(repository.servers.isEmpty()) }
    }

    @Test
    @Config(qualifiers = "w800dp-h400dp-land-mdpi")
    fun remoteTraversesAccountFieldsAndInvalidSubmitRestoresUsername() {
        val viewModel = LoginViewModel(NoopAuthRepository)
        showLogin(viewModel, width = 800, height = 400)
        click("Emby")
        configureServer("https://emby.example")
        input("用户名").assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        input("密码").assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        action("更换服务器").assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        rememberSwitch().assertIsFocused().performKeyInput { pressKey(Key.DirectionRight) }
        action("登录").assertIsFocused().assertIsDisplayed().performKeyInput { pressKey(Key.DirectionCenter) }
        input("用户名").assertIsFocused().assertIsDisplayed()
        composeRule.runOnIdle { assertEquals(LoginUiState.LoginField.Username, viewModel.state.value.missingField) }
    }

    @Test
    fun imeInsetsKeepPasswordAndLoginAboveTheKeyboard() {
        showLogin(LoginViewModel(NoopAuthRepository))
        click("Emby")
        configureServer("https://emby.example")
        input("密码").performSemanticsAction(SemanticsActions.RequestFocus)
        dispatchImeInsets(220)
        composeRule.runOnIdle { assertEquals(220, observedImeBottomPx) }
        val keyboardTopPx = 320f
        input("密码").performScrollTo().assertIsDisplayed()
        val passwordBounds = input("密码").fetchSemanticsNode().boundsInRoot
        assertTrue(passwordBounds.top >= 0f && passwordBounds.bottom <= keyboardTopPx)
        action("登录").performScrollTo().assertIsDisplayed()
        val actionBounds = action("登录").fetchSemanticsNode().boundsInRoot
        assertTrue(actionBounds.top >= 0f && actionBounds.bottom <= keyboardTopPx)
        dispatchImeInsets(0)
        composeRule.runOnIdle { assertEquals(0, observedImeBottomPx) }
    }

    @Test
    @Config(qualifiers = "w800dp-h450dp-land-mdpi")
    fun narrowDoubleFontRetainsSinglePurposeSetupAndReachableAccountActions() {
        showLogin(LoginViewModel(NoopAuthRepository), width = 800, height = 450, fontScale = 2f)
        listOf("Emby", "Jellyfin", "UHDNow").forEach { name ->
            val label = mutableListOf<TextLayoutResult>()
            composeRule.onNode(hasText(name), useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(label) }
            assertEquals(1, label.single().lineCount)
            assertFalse("$name must fit at 2x font", label.single().hasVisualOverflow)
        }
        action("Emby").performScrollTo().assertIsDisplayed()
        click("Emby")
        input("服务器地址").performScrollTo().assertIsDisplayed().performTextInput("https://emby.example")
        action("保存并继续").performScrollTo().assertIsDisplayed()
        click("保存并继续")
        listOf("用户名", "密码").forEach { input(it).performScrollTo().assertIsDisplayed() }
        rememberSwitch().performScrollTo().assertIsDisplayed()
        action("登录").performScrollTo().assertIsDisplayed().performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
        listOf("账号密码登录", "记住登录状态", "登录", "更换服务器").forEach { text ->
            val layouts = mutableListOf<TextLayoutResult>()
            composeRule.onNode(hasText(text), useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            composeRule.runOnIdle { assertFalse("$text must remain readable at 2x font", layouts.single().hasVisualOverflow) }
        }
        val bounds = action("登录").fetchSemanticsNode().boundsInRoot
        assertTrue(bounds.left >= 0f && bounds.right <= 800f && bounds.top >= 0f && bounds.bottom <= 450f)
    }

    @Test
    fun protocolListUpdatesDefaultPortAndReturnsFocusToItsTrigger() {
        val viewModel = LoginViewModel(NoopAuthRepository)
        showLogin(viewModel)
        click("Emby")
        input("服务器地址").assertIsFocused()
        input("端口").assertTextEquals("443")
        input("服务器地址").performKeyInput { pressKey(Key.DirectionUp) }
        assertFocusedChoiceHasVisibleEdges("HTTPS")
        action("HTTPS").performKeyInput { pressKey(Key.DirectionCenter) }
        protocolOption("HTTPS").assertIsFocused().assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .performKeyInput { pressKey(Key.DirectionDown) }
        protocolOption("HTTP").assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        action("HTTP").assertIsFocused()
        input("端口").assertTextEquals("80")
        click("HTTP")
        protocolOption("HTTP").assertIsFocused().performKeyInput { pressKey(Key.DirectionUp) }
        protocolOption("HTTPS").assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        action("HTTPS").assertIsFocused()
        input("端口").assertTextEquals("443")
        assertNoBackAction()
    }

    @Test
    fun serverEditorsKeepHorizontalCaretMovementAndInvalidPortRestoresItsFocus() {
        val viewModel = LoginViewModel(NoopAuthRepository)
        showLogin(viewModel)
        click("Emby")
        val address = input("服务器地址")
        address.performTextInput("media.example/proxy")
        address.performTextInputSelection(TextRange(5))
        address.performKeyInput { pressKey(Key.DirectionRight) }
        address.assertIsFocused()
        assertEquals(TextRange(6), address.fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange])
        address.performImeAction()
        input("端口").assertIsFocused().performTextReplacement("70000")
        input("端口").performKeyInput { pressKey(Key.DirectionDown) }
        assertFocusedChoiceHasVisibleEdges("保存并继续")
        action("保存并继续").performKeyInput { pressKey(Key.DirectionCenter) }
        input("端口").assertIsFocused()
        composeRule.onNode(hasText("端口须为 1–65535")).assertIsDisplayed()
        composeRule.runOnIdle {
            assertEquals(LoginStep.ConfigureServer, viewModel.state.value.step)
            assertEquals(LoginUiState.LoginField.Port, viewModel.state.value.missingField)
        }
        input("端口").performTextReplacement("9443")
        input("端口").performImeAction()
        composeRule.runOnIdle { assertEquals("https://media.example:9443/proxy", viewModel.state.value.server) }
        assertNoBackAction()
    }

    @Test
    fun cancellingHttpConfirmationReturnsToTheLoginActionWithoutSubmitting() {
        val repository = RecordingLoginRepository()
        showLogin(LoginViewModel(repository))
        click("Emby")
        configureServer("http://tv.local:8096")
        input("用户名").performTextInput("viewer")
        input("密码").performTextInput("typed-password")
        click("登录")
        action("取消").assertIsFocused().performSemanticsAction(SemanticsActions.OnClick)
        action("登录").assertIsFocused()
        composeRule.runOnIdle { assertTrue(repository.servers.isEmpty()) }
    }

    @Test
    fun codePageHasNoPhoneHelperAndDownMovesThroughServerToRemember() {
        val repository = RecordingLoginRepository()
        val viewModel = LoginViewModel(repository)
        showLogin(viewModel)
        chooseUhdMethod("登录码")
        configureServer("https://api.example")
        composeRule.onNode(hasText("手机获取登录码")).assertDoesNotExist()
        composeRule.onNode(hasText("显示二维码")).assertDoesNotExist()
        composeRule.onNode(hasContentDescription("服务网页地址")).assertDoesNotExist()
        composeRule.onNode(hasContentDescription("UHDNow 登录网页二维码")).assertDoesNotExist()
        composeRule.onAllNodes(hasSetTextAction()).assertCountEquals(1)
        input("8 位登录码").assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        action("更换服务器").assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        rememberSwitch().assertIsFocused().assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
            .performKeyInput { pressKey(Key.DirectionUp) }
        action("更换服务器").assertIsFocused().performKeyInput { pressKey(Key.DirectionUp) }
        input("8 位登录码").assertIsFocused()
        composeRule.runOnIdle {
            assertEquals(LoginStep.Authenticate, viewModel.state.value.step)
            assertTrue(repository.codes.isEmpty())
            assertTrue(repository.servers.isEmpty())
        }
        assertNoBackAction()
    }

    @Test
    fun authenticationMethodsShareServerAndSideBySideActions() {
        val viewModel = LoginViewModel(NoopAuthRepository)
        showLogin(viewModel)
        chooseUhdMethod("登录码")
        configureServer("https://api.example")
        fun checkActions(editor: String) {
            val submit = action("登录").fetchSemanticsNode().boundsInRoot
            val server = action("更换服务器").fetchSemanticsNode().boundsInRoot
            val remember = rememberSwitch().fetchSemanticsNode().boundsInRoot
            assertTrue(server.top >= input(editor).fetchSemanticsNode().boundsInRoot.bottom)
            assertEquals(server.right, submit.right, 1f)
            assertEquals(server.left, remember.left, 1f)
            assertEquals(remember.center.y, submit.center.y, 1f)
            assertTrue(remember.right < submit.left && server.bottom < submit.top)
            val checked = viewModel.state.value.remember
            input(editor).assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
            assertFocusedChoiceHasVisibleEdges("更换服务器")
            action("更换服务器").performKeyInput { pressKey(Key.DirectionDown) }
            rememberSwitch().assertIsFocused().performKeyInput { pressKey(Key.DirectionRight) }
            action("登录").assertIsFocused().performKeyInput { pressKey(Key.DirectionLeft) }
            rememberSwitch().assertIsFocused()
            composeRule.runOnIdle { assertEquals(checked, viewModel.state.value.remember) }
            rememberSwitch().performKeyInput { pressKey(Key.DirectionCenter) }
            composeRule.runOnIdle { assertEquals(!checked, viewModel.state.value.remember) }
            rememberSwitch().performKeyInput { pressKey(Key.DirectionRight) }
            action("登录").assertIsFocused().performKeyInput { pressKey(Key.DirectionUp) }
            action("更换服务器").assertIsFocused().performKeyInput { pressKey(Key.DirectionUp) }
            input(editor).assertIsFocused()
        }
        checkActions("8 位登录码")
        pressBack()
        click("账号密码")
        input("用户名").assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        checkActions("密码")
    }

    private fun assertNoBackAction() {
        listOf("返回", "返回选择服务", "返回选择方式", "返回登录").forEach { text ->
            composeRule.onNode(hasText(text) and hasClickAction()).assertDoesNotExist()
        }
    }

    private fun showLogin(viewModel: LoginViewModel, width: Int = 960, height: Int = 540, fontScale: Float = 1f) {
        composeRule.activityRule.scenario.onActivity { activity ->
            activity.enableEdgeToEdge()
            WindowCompat.getInsetsController(activity.window, activity.window.decorView)
                .hide(WindowInsetsCompat.Type.systemBars())
        }
        composeRule.setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(1f, fontScale = fontScale),
                com.novum.tv.cast.LocalCastReceiver provides com.novum.tv.cast.CastReceiverOption(false) {},
            ) {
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
            assertEquals("IME assertions use the real 960px window", 960, decorView.width)
            assertEquals("IME assertions use the real 540px window", 540, decorView.height)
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

    private fun savePreview(filename: String) {
        val output = RepoPaths.root.resolve("app/build/reports/ui-preview/$filename")
        composeRule.saveCurrentPagePreview(composeRule.activity, output, expectedWidth = 960, expectedHeight = 540)
    }

    private fun action(text: String) = composeRule.onNode(hasText(text) and hasClickAction())

    private fun assertFocusedChoiceHasVisibleEdges(text: String) {
        composeRule.waitForIdle()
        val viewport = composeRule.onNode(hasScrollAction() and hasAnyDescendant(hasText(text) and hasClickAction()))
            .fetchSemanticsNode().boundsInRoot
        val card = action(text).assertIsFocused().fetchSemanticsNode().boundsInRoot
        assertTrue("$text 的左边框必须在滚动视口内", card.left > viewport.left + 1f)
        assertTrue("$text 的右边框必须在滚动视口内", card.right < viewport.right - 1f)
        assertTrue("$text 的上边框必须在滚动视口内", card.top > viewport.top + 1f)
        assertTrue("$text 的下边框必须在滚动视口内", card.bottom < viewport.bottom - 1f)
    }
    private fun protocolOption(text: String) = composeRule.onNode(hasText(text) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected))
    private fun input(description: String) = composeRule.onNode(hasContentDescription(description) and hasSetTextAction())
    private fun rememberSwitch() = composeRule.onNode(hasContentDescription("记住登录状态") and hasClickAction())

    private fun click(text: String) {
        action(text).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
    }

    private fun chooseUhdMethod(text: String) {
        click("UHDNow")
        composeRule.onNode(hasText("选择登录方式")).assertIsDisplayed()
        click(text)
    }

    private fun configureServer(server: String) {
        input("服务器地址").performTextInput(server)
        click("保存并继续")
    }

    private fun pressBack() {
        composeRule.runOnIdle { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
        composeRule.waitForIdle()
    }
}

/** Keep auth unsuccessful so a deliberate retry and its HTTP consent can be checked. */
private class RecordingLoginRepository : AuthRepository by NoopAuthRepository {
    val servers = mutableListOf<String>()
    val codes = mutableListOf<String?>()

    override suspend fun loginProviderForIntent(
        intent: LoginIntent, rawServer: String, username: String, password: String, serviceKind: ServiceKind, remember: Boolean,
    ): NovumResult<Session> = login(rawServer, username, password, remember)

    override suspend fun loginUhdForIntent(
        intent: LoginIntent, rawServer: String, username: String, password: String, code: String?, remember: Boolean,
    ): NovumResult<Session> = loginUhd(rawServer, username, password, code, remember)

    override suspend fun login(rawServer: String, username: String, password: String, remember: Boolean): NovumResult<Session> {
        servers += rawServer
        return NoopAuthRepository.login(rawServer, username, password, remember)
    }

    override suspend fun loginUhd(rawServer: String, username: String, password: String, code: String?, remember: Boolean): NovumResult<Session> {
        servers += rawServer
        codes += code
        return NoopAuthRepository.login(rawServer, username, password, remember)
    }
}
