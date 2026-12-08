package com.novum.tv.ui.screen.login

import android.content.Intent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.BasicSecureTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import com.novum.tv.core.designsystem.R
import com.novum.tv.data.session.ServiceKind
import com.novum.tv.ui.common.userMessage
import com.novum.tv.ui.component.*
import com.novum.tv.ui.icon.NovumIcons
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumShapes
import com.novum.tv.ui.theme.NovumType
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** One compact form. Optional server editing and browser authorization expand in place. */
@Composable
fun LoginScreen(
    onLoggedIn: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: LoginViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val addressFocus = remember { FocusRequester() }
    val portFocus = remember { FocusRequester() }
    val protocolFocus = remember { FocusRequester() }
    val serverFocus = remember { FocusRequester() }
    val usernameFocus = remember { FocusRequester() }
    val passwordFocus = remember { FocusRequester() }
    val rememberFocus = remember { FocusRequester() }
    val loginFocus = remember { FocusRequester() }
    val methodFocus = remember { FocusRequester() }
    val browserFocus = remember { FocusRequester() }
    val webFocus = remember { FocusRequester() }
    val embyFocus = remember { FocusRequester() }
    val uhdFocus = remember { FocusRequester() }
    val serviceFocus = if (state.serviceKind == ServiceKind.Emby) embyFocus else uhdFocus
    val codeLogin = state.serviceKind == ServiceKind.UhdNow && state.uhdUseCode
    val lastInput = if (codeLogin) usernameFocus else passwordFocus
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current
    val context = LocalContext.current
    val formScroll = rememberScrollState()
    var serverExpanded by rememberSaveable { mutableStateOf(state.serverInput.address.isBlank()) }
    var serverEditorTouched by rememberSaveable { mutableStateOf(false) }
    var webExpanded by rememberSaveable { mutableStateOf(false) }
    var showProtocols by remember { mutableStateOf(false) }
    var acknowledgedServer by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmationServer by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmBrowser by rememberSaveable { mutableStateOf(false) }
    var addressWasFocused by remember { mutableStateOf(false) }

    fun launchBrowser() {
        val url = viewModel.beginBrowserLogin() ?: return
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri()).addCategory(Intent.CATEGORY_BROWSABLE))
        } catch (_: android.content.ActivityNotFoundException) {
            viewModel.browserUnavailable()
        } catch (_: SecurityException) {
            viewModel.browserUnavailable()
        }
    }

    val submit = {
        keyboard?.hide()
        viewModel.commitServerInput()
        val current = viewModel.state.value
        val url = current.server.toHttpUrlOrNull()
        val complete = url != null && url.username.isEmpty() && url.password.isEmpty() &&
            (if (current.serviceKind == ServiceKind.UhdNow && current.uhdUseCode)
                current.loginCode.matches(Regex("[0-9]{8}"))
             else current.username.isNotBlank() && current.password.isNotBlank()) &&
            current.serverInput.port.toIntOrNull() in 1..65535
        if (!current.loading && complete && url.scheme == "http" && acknowledgedServer != current.server) {
            confirmBrowser = false
            confirmationServer = current.server
        } else viewModel.submit()
    }

    LaunchedEffect(state.prefillComplete) {
        if (!state.prefillComplete) return@LaunchedEffect
        if (!serverEditorTouched) serverExpanded = state.serverInput.address.isBlank()
        withFrameNanos { }
        if (state.serverInput.address.isBlank()) addressFocus.requestFocus() else usernameFocus.requestFocus()
    }
    LaunchedEffect(state.success) { if (state.success) onLoggedIn() }
    LaunchedEffect(state.missingField) {
        val target = when (state.missingField) {
            LoginUiState.LoginField.Server -> { serverExpanded = true; addressFocus }
            LoginUiState.LoginField.Port -> { serverExpanded = true; portFocus }
            LoginUiState.LoginField.Username, LoginUiState.LoginField.Code -> usernameFocus
            LoginUiState.LoginField.Password -> passwordFocus
            LoginUiState.LoginField.WebAddress -> { webExpanded = true; webFocus }
            null -> null
        }
        withFrameNanos { }
        target?.requestFocus()
    }

    NovumSafeArea(modifier.imePadding()) {
        Column(Modifier.fillMaxSize()) {
            LoginBrand()
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                Column(
                    Modifier.widthIn(max = 600.dp).fillMaxWidth().verticalScroll(formScroll)
                        .padding(horizontal = 12.dp, vertical = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Text(stringResource(R.string.login_minimal_welcome), style = NovumType.Title, color = NovumPalette.Paper)
                    ServiceTabs(state.serviceKind, !state.loading, {
                        keyboard?.hide()
                        viewModel.onServiceKindChange(it)
                        webExpanded = false
                        serverExpanded = viewModel.state.value.serverInput.address.isBlank()
                    }, embyFocus, uhdFocus, if (serverExpanded) addressFocus else serverFocus)
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(stringResource(R.string.login_server), style = NovumType.Caption, color = NovumPalette.PaperMuted)
                                if (!serverExpanded) Text(
                                    state.server.takeIf { it.isNotBlank() } ?: stringResource(R.string.login_server_empty),
                                    style = NovumType.Caption, color = NovumPalette.Paper,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                            }
                            LoginLink(
                                stringResource(if (serverExpanded) R.string.login_collapse_server else R.string.login_edit_server),
                                enabled = !state.loading, onClick = {
                                    keyboard?.hide()
                                    viewModel.commitServerInput()
                                    serverEditorTouched = true
                                    serverExpanded = !serverExpanded
                                    scope.launch { withFrameNanos { }; if (serverExpanded) addressFocus.requestFocus() else serverFocus.requestFocus() }
                                },
                                modifier = Modifier.focusRequester(serverFocus)
                                    .fieldNavigation(up = serviceFocus, down = if (serverExpanded) addressFocus else usernameFocus),
                            )
                        }
                        if (serverExpanded) {
                            LoginTextField(
                                state.serverInput.address, { serverEditorTouched = true; acknowledgedServer = null; viewModel.onServerChange(it) },
                                stringResource(R.string.login_server), enabled = !state.loading, showLabel = false, keyboardType = KeyboardType.Uri,
                                modifier = Modifier.focusRequester(addressFocus).onFocusChanged {
                                    if (addressWasFocused && !it.hasFocus) viewModel.commitServerInput()
                                    addressWasFocused = it.hasFocus
                                }.fieldNavigation(up = serviceFocus, down = portFocus),
                                keyboardActions = KeyboardActions(onNext = { viewModel.commitServerInput(); portFocus.requestFocus() }),
                            )
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                ProtocolSelector(state.serverInput.protocol, { keyboard?.hide(); showProtocols = true }, enabled = !state.loading, modifier =
                                    Modifier.weight(1f).focusRequester(protocolFocus)
                                        .fieldNavigation(up = addressFocus, down = usernameFocus, right = portFocus))
                                LoginTextField(state.serverInput.port, { acknowledgedServer = null; viewModel.onPortChange(it) },
                                    stringResource(R.string.login_port), enabled = !state.loading, showLabel = false, keyboardType = KeyboardType.Number,
                                    modifier = Modifier.weight(1f).focusRequester(portFocus)
                                        .fieldNavigation(up = addressFocus, down = usernameFocus, left = protocolFocus),
                                    keyboardActions = KeyboardActions(onNext = { usernameFocus.requestFocus() }))
                            }
                        }
                    }
                    if (codeLogin) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(stringResource(R.string.login_uhd_code_description), style = NovumType.Caption, color = NovumPalette.PaperMuted)
                            UhdLoginCodeField(state.loginCode, viewModel::onLoginCodeChange, submit, enabled = !state.loading,
                                modifier = Modifier.focusRequester(usernameFocus).fieldNavigation(up = serverFocus, down = rememberFocus))
                            Text(stringResource(R.string.login_uhd_code_hint), style = NovumType.Caption, color = NovumPalette.PaperFaint)
                        }
                    } else {
                        LoginTextField(state.username, viewModel::onUsernameChange, stringResource(R.string.login_username), enabled = !state.loading,
                            modifier = Modifier.focusRequester(usernameFocus).fieldNavigation(up = serverFocus, down = passwordFocus),
                            keyboardActions = KeyboardActions(onNext = { passwordFocus.requestFocus() }))
                        LoginTextField(state.password, viewModel::onPasswordChange, stringResource(R.string.login_password), enabled = !state.loading,
                            isPassword = true, keyboardType = KeyboardType.Password, imeAction = ImeAction.Done,
                            modifier = Modifier.focusRequester(passwordFocus).fieldNavigation(up = usernameFocus, down = rememberFocus),
                            keyboardActions = KeyboardActions(onDone = { submit() }))
                    }
                    val errorText = when (state.missingField) {
                        LoginUiState.LoginField.Server -> stringResource(R.string.login_error_server)
                        LoginUiState.LoginField.Port -> stringResource(R.string.login_error_port)
                        LoginUiState.LoginField.Username -> stringResource(R.string.login_error_username)
                        LoginUiState.LoginField.Password -> stringResource(R.string.login_error_password)
                        LoginUiState.LoginField.Code -> stringResource(R.string.login_uhd_code_invalid)
                        LoginUiState.LoginField.WebAddress -> stringResource(R.string.login_browser_invalid_web)
                        null -> state.networkError?.userMessage()
                    } ?: if (state.browserUnavailable) stringResource(R.string.login_browser_unavailable) else null
                    if (errorText != null) Text(errorText, style = NovumType.Caption, color = NovumPalette.Danger,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    LoginRemember(
                        text = stringResource(R.string.login_remember_state), checked = state.remember,
                        onCheckedChange = viewModel::onRememberChange, enabled = !state.loading,
                        modifier = Modifier.fillMaxWidth().focusRequester(rememberFocus).fieldNavigation(up = lastInput, down = loginFocus),
                    )
                    NovumButton(onClick = submit, enabled = !state.loading, centerContent = true,
                        modifier = Modifier.fillMaxWidth().focusRequester(loginFocus)
                            .fieldNavigation(up = rememberFocus, down = if (state.serviceKind == ServiceKind.UhdNow) methodFocus else null)) {
                        Text(stringResource(if (state.loading) R.string.login_action_loading else R.string.login_action), style = NovumType.ButtonLg)
                    }
                    if (state.serviceKind == ServiceKind.UhdNow) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            LoginLink(stringResource(if (state.uhdUseCode) R.string.login_use_password else R.string.login_use_code),
                                enabled = !state.loading, onClick = {
                                    keyboard?.hide()
                                    methodFocus.requestFocus()
                                    viewModel.onUhdMethodChange(!state.uhdUseCode)
                                    scope.launch { withFrameNanos { }; usernameFocus.requestFocus() }
                                }, modifier = Modifier.weight(1f).focusRequester(methodFocus)
                                    .fieldNavigation(up = loginFocus, right = browserFocus, down = if (webExpanded) webFocus else null))
                            LoginLink(stringResource(R.string.login_browser_authorize), enabled = !state.loading, onClick = {
                                webExpanded = !webExpanded
                                scope.launch { withFrameNanos { }; if (webExpanded) webFocus.requestFocus() }
                            }, modifier = Modifier.weight(1f).focusRequester(browserFocus)
                                .fieldNavigation(up = loginFocus, left = methodFocus, down = if (webExpanded) webFocus else null))
                        }
                        if (webExpanded) {
                            LoginTextField(state.webBase, viewModel::onWebBaseChange, stringResource(R.string.login_browser_web_address), enabled = !state.loading,
                                keyboardType = KeyboardType.Uri, modifier = Modifier.focusRequester(webFocus))
                            Text(stringResource(R.string.login_browser_web_hint), style = NovumType.Caption, color = NovumPalette.PaperMuted)
                            if (state.browserWaiting) {
                                Text(stringResource(R.string.login_browser_waiting), style = NovumType.Caption, color = NovumPalette.Paper)
                                LoginLink(stringResource(R.string.login_browser_cancel), viewModel::cancelBrowserLogin)
                            } else NovumButton(onClick = {
                                keyboard?.hide()
                                viewModel.commitServerInput()
                                val current = viewModel.state.value
                                if (current.server.toHttpUrlOrNull()?.scheme == "http" && acknowledgedServer != current.server) {
                                    confirmBrowser = true
                                    confirmationServer = current.server
                                } else launchBrowser()
                            }, enabled = !state.loading) { Text(stringResource(R.string.login_browser_continue), style = NovumType.ButtonLg) }
                            Text(stringResource(R.string.login_browser_fallback), style = NovumType.Caption, color = NovumPalette.PaperFaint)
                        }
                    }
                }
            }
        }
    }
    if (showProtocols) NovumOptionListDialog(
        title = stringResource(R.string.login_protocol), selectedIndex = if (state.serverInput.protocol == "https") 0 else 1,
        options = listOf("HTTPS", "HTTP"),
        onSelect = { acknowledgedServer = null; viewModel.onProtocolChange(if (it == 0) "https" else "http"); showProtocols = false },
        onDismiss = { showProtocols = false },
    )
    confirmationServer?.let { pending ->
        NovumConfirmDialog(title = stringResource(R.string.login_cleartext_title), message = stringResource(R.string.login_cleartext_message),
            confirmText = stringResource(R.string.login_cleartext_confirm), cancelText = stringResource(R.string.login_cleartext_cancel),
            onConfirm = {
                confirmationServer = null
                if (viewModel.state.value.server == pending) {
                    acknowledgedServer = pending
                    if (confirmBrowser) launchBrowser() else viewModel.submit()
                }
            }, onCancel = { confirmationServer = null })
    }
}

@Composable
private fun LoginBrand() {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Image(painterResource(com.novum.tv.R.drawable.ic_launcher_foreground), null, Modifier.size(40.dp))
        Text(stringResource(R.string.login_wordmark), style = NovumType.Section, color = NovumPalette.Paper)
    }
}

@Composable
private fun ServiceTabs(service: ServiceKind, enabled: Boolean, onSelect: (ServiceKind) -> Unit,
                        embyFocus: FocusRequester, uhdFocus: FocusRequester, down: FocusRequester) {
    Row(Modifier.fillMaxWidth().clip(NovumShapes.Card).background(NovumPalette.Surface).padding(4.dp)
        .selectableGroup().focusGroup(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        ServiceKind.entries.forEach { item ->
            var focused by remember { mutableStateOf(false) }
            val selected = service == item
            val focus = if (item == ServiceKind.Emby) embyFocus else uhdFocus
            Row(Modifier.weight(1f).heightIn(min = 52.dp).focusRequester(focus).fieldNavigation(down = down)
                .onFocusChanged { focused = it.isFocused; if (it.isFocused && enabled && !selected) onSelect(item) }
                .clip(NovumShapes.Card).background(when { focused -> NovumPalette.Paper; selected -> NovumPalette.RowSelected; else -> Color.Transparent })
                .selectable(selected, enabled = enabled, role = Role.Tab, onClick = { focus.requestFocus(); onSelect(item) })
                .padding(horizontal = 18.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
                Image(painterResource(if (item == ServiceKind.Emby) com.novum.tv.R.drawable.emby_service_logo else com.novum.tv.R.drawable.uhdnow_service_logo),
                    null, Modifier.size(24.dp), colorFilter = if (focused) ColorFilter.tint(NovumPalette.Ink) else null)
                Text(if (item == ServiceKind.Emby) "Emby" else "UHDNow", style = NovumType.BodyStrong,
                    color = if (focused) NovumPalette.Ink else if (selected) NovumPalette.Paper else NovumPalette.PaperMuted)
            }
        }
    }
}

@Composable
private fun LoginLink(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    var focused by remember { mutableStateOf(false) }
    Box(modifier.heightIn(min = 44.dp).clip(NovumShapes.Card)
        .background(if (focused) NovumPalette.Paper else Color.Transparent)
        .onFocusChanged { focused = it.isFocused }.clickable(enabled = enabled, onClick = onClick).padding(horizontal = 12.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center) {
        Text(text, style = NovumType.Caption, color = if (focused) NovumPalette.Ink else NovumPalette.PaperMuted)
    }
}

@Composable
private fun LoginRemember(text: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    var focused by remember { mutableStateOf(false) }
    Row(modifier.heightIn(min = 48.dp).clip(NovumShapes.Card)
        .background(if (focused) NovumPalette.Paper else Color.Transparent)
        .onFocusChanged { focused = it.isFocused }
        .semantics { contentDescription = text }
        .onPreviewKeyEvent {
            when {
                !enabled || it.type != KeyEventType.KeyDown -> false
                it.key == Key.DirectionLeft && checked -> { onCheckedChange(false); true }
                it.key == Key.DirectionRight && !checked -> { onCheckedChange(true); true }
                else -> false
            }
        }.toggleable(checked, enabled = enabled, role = Role.Checkbox, onValueChange = onCheckedChange)
        .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(22.dp).clip(NovumShapes.Card)
            .border(1.dp, if (focused) NovumPalette.Ink else NovumPalette.PaperMuted, NovumShapes.Card), contentAlignment = Alignment.Center) {
            if (checked) Icon(NovumIcons.Check, null, Modifier.size(18.dp), tint = if (focused) NovumPalette.Ink else NovumPalette.Paper)
        }
        Text(text, style = NovumType.Caption, color = if (focused) NovumPalette.Ink else NovumPalette.Paper)
    }
}

@Composable
private fun ProtocolSelector(protocol: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    var focused by remember { mutableStateOf(false) }
    Row(modifier.heightIn(min = 58.dp).clip(NovumShapes.Card)
        .background(if (focused) NovumPalette.Paper else NovumPalette.Surface)
        .border(1.dp, NovumPalette.ControlOutline, NovumShapes.Card).onFocusChanged { focused = it.isFocused }
        .clickable(enabled = enabled, onClick = onClick).padding(horizontal = 20.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        Text(protocol.uppercase(), Modifier.weight(1f), style = NovumType.Body, color = if (focused) NovumPalette.Ink else NovumPalette.Paper)
        Icon(NovumIcons.ChevronDown, null, Modifier.size(18.dp), tint = if (focused) NovumPalette.Ink else NovumPalette.PaperMuted)
    }
}

@Composable
private fun LoginTextField(value: String, onValueChange: (String) -> Unit, label: String, modifier: Modifier = Modifier, enabled: Boolean = true,
                           showLabel: Boolean = true, isPassword: Boolean = false,
                           keyboardType: KeyboardType = KeyboardType.Text, imeAction: ImeAction = ImeAction.Next,
                           keyboardActions: KeyboardActions = KeyboardActions.Default) {
    var focused by remember { mutableStateOf(false) }
    val keyboard = LocalSoftwareKeyboardController.current
    val field = rememberControlledTextField(value, onValueChange)
    val keyboardHandler = keyboardActions.asKeyboardActionHandler(imeAction)
    Column(modifier.fillMaxWidth()) {
        if (showLabel) Text(label, Modifier.padding(bottom = 6.dp), style = NovumType.Caption, color = NovumPalette.PaperMuted)
        val fieldModifier = Modifier.fillMaxWidth().semantics { contentDescription = label }.clip(NovumShapes.Card)
                .background(if (focused) NovumPalette.Paper else NovumPalette.Surface)
                .border(1.dp, NovumPalette.ControlOutline, NovumShapes.Card).onFocusChanged { focused = it.isFocused }
                .onPreviewKeyEvent { if (it.type == KeyEventType.KeyDown && it.key == Key.DirectionCenter) keyboard?.show(); false }
                .padding(horizontal = 20.dp, vertical = 16.dp)
        val style = NovumType.Body.copy(color = if (focused) NovumPalette.Ink else NovumPalette.Paper)
        val cursor = SolidColor(if (focused) NovumPalette.Ink else NovumPalette.Paper)
        val options = KeyboardOptions(imeAction = imeAction,
            keyboardType = if (isPassword && keyboardType == KeyboardType.Text) KeyboardType.Password else keyboardType)
        if (isPassword) {
            BasicSecureTextField(
                state = field.state, inputTransformation = field.inputTransformation,
                enabled = enabled, modifier = fieldModifier, textStyle = style, cursorBrush = cursor,
                textObfuscationMode = TextObfuscationMode.Hidden,
                keyboardOptions = options, onKeyboardAction = keyboardHandler,
            )
        } else {
            BasicTextField(
                state = field.state, inputTransformation = field.inputTransformation,
                enabled = enabled, modifier = fieldModifier, textStyle = style, cursorBrush = cursor,
                lineLimits = TextFieldLineLimits.SingleLine,
                keyboardOptions = options, onKeyboardAction = keyboardHandler,
            )
        }
    }
}

/** Eight visible cells backed by one editor, so paste, IME and remote backspace stay intact. */
@Composable
private fun UhdLoginCodeField(
    value: String,
    onValueChange: (String) -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    var focused by remember { mutableStateOf(false) }
    val field = rememberControlledTextField(value, onValueChange, InputTransformation {
        val input = asCharSequence().toString()
        val digits = input.filter { it in '0'..'9' }.take(8)
        if (digits != input) {
            val cursor = selection
            fun digitOffset(offset: Int) = input.take(offset).count { it in '0'..'9' }.coerceAtMost(digits.length)
            replace(0, length, digits)
            selection = TextRange(digitOffset(cursor.start), digitOffset(cursor.end))
        }
    })
    val activeCell = field.state.selection.end.coerceAtMost(7)
    val codeDescription = stringResource(R.string.login_uhd_code_description)
    val progressDescription = stringResource(R.string.login_uhd_code_progress, value.length)
    BasicTextField(
        state = field.state,
        enabled = enabled,
        inputTransformation = field.inputTransformation,
        lineLimits = TextFieldLineLimits.SingleLine,
        textStyle = androidx.compose.ui.text.TextStyle(color = Color.Transparent),
        cursorBrush = SolidColor(Color.Transparent),
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.NumberPassword,
            imeAction = ImeAction.Done,
        ),
        onKeyboardAction = KeyboardActionHandler { onDone() },
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .onFocusChanged { focused = it.isFocused }
            .semantics {
                contentDescription = codeDescription
                stateDescription = progressDescription
            },
        decorator = { innerTextField ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                repeat(8) { index ->
                    if (index == 4) Spacer(Modifier.width(8.dp))
                    val filled = index < value.length
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 64.dp)
                            .clip(NovumShapes.Card)
                            .background(if (focused && index == activeCell) NovumPalette.Paper else if (filled) NovumPalette.RowSelected else NovumPalette.Glass)
                            .border(
                                width = if (focused && index == activeCell) 2.dp else 1.dp,
                                color = if (focused && index == activeCell) {
                                    NovumPalette.Paper
                                } else NovumPalette.ControlOutline,
                                shape = NovumShapes.Card,
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = value.getOrNull(index)?.toString() ?: "–",
                            style = NovumType.Section,
                            color = if (focused && index == activeCell) NovumPalette.Ink else NovumPalette.Paper,
                        )
                    }
                }
                // Keep the actual editor in the tree for IME, clipboard and accessibility.
                Box(Modifier.size(1.dp)) { innerTextField() }
            }
        },
    )
}

/** TV arrow navigation takes precedence over the text editor's cursor movement. */
private fun Modifier.fieldNavigation(
    up: FocusRequester? = null,
    down: FocusRequester? = null,
    left: FocusRequester? = null,
    right: FocusRequester? = null,
): Modifier = onPreviewKeyEvent { event ->
    if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
    val target = when (event.key) {
        Key.DirectionUp -> up
        Key.DirectionDown -> down
        Key.DirectionLeft -> left
        Key.DirectionRight -> right
        else -> null
    }
    if (target != null) { target.requestFocus(); true } else false
}
