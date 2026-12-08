package com.novum.tv.ui.screen.login

import androidx.activity.compose.BackHandler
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
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import com.novum.tv.core.designsystem.R
import com.novum.tv.data.session.ServiceKind
import com.novum.tv.data.session.LoginMethod
import com.novum.tv.ui.common.userMessage
import com.novum.tv.ui.component.*
import com.novum.tv.ui.icon.NovumIcons
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumShapes
import com.novum.tv.ui.theme.NovumType
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Protocol, method, server configuration and authentication each own one page. */
@Composable
fun LoginScreen(
    onLoggedIn: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: LoginViewModel = hiltViewModel(),
    reauthenticate: Boolean = false,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val keyboard = LocalSoftwareKeyboardController.current
    var confirmationServer by remember { mutableStateOf<String?>(null) }
    var acknowledgedServer by remember { mutableStateOf<String?>(null) }
    val first = remember(state.step, state.serviceKind, state.loginMethod) { FocusRequester() }
    val passwordFocus = remember { FocusRequester() }
    val rememberFocus = remember { FocusRequester() }
    val submitFocus = remember { FocusRequester() }
    val backFocus = remember { FocusRequester() }
    val editFocus = remember { FocusRequester() }

    val submit = {
        keyboard?.hide()
        val current = viewModel.state.value
        val complete = if (current.serviceKind == ServiceKind.UhdNow && current.uhdUseCode)
            current.loginCode.matches(Regex("[0-9]{8}"))
            else current.username.isNotBlank() && current.password.isNotBlank()
        if (!current.loading && complete && current.server.toHttpUrlOrNull()?.scheme == "http" && acknowledgedServer != current.server)
            confirmationServer = current.server
        else viewModel.submit()
    }
    val goBack = { keyboard?.hide(); confirmationServer = null; viewModel.back() }
    BackHandler(state.step != LoginStep.ChooseProvider) { goBack() }
    LaunchedEffect(reauthenticate) { if (reauthenticate) viewModel.enterReauthentication() }
    DisposableEffect(viewModel) { onDispose { viewModel.leave() } }
    LaunchedEffect(state.success) { if (state.success) onLoggedIn() }
    LaunchedEffect(state.step, state.serviceKind) { acknowledgedServer = null; confirmationServer = null }
    LaunchedEffect(state.missingField, state.networkError) {
        val target = when (state.missingField) {
            LoginUiState.LoginField.Password -> passwordFocus
            LoginUiState.LoginField.Server, LoginUiState.LoginField.Username, LoginUiState.LoginField.Code -> first
            else -> if (state.networkError != null && state.loginMethod == LoginMethod.Code) first else null
        }
        withFrameNanos { }
        target?.let { runCatching { it.requestFocus() } }
    }

    NovumSafeArea(modifier.imePadding()) {
        Column(Modifier.fillMaxSize()) {
            LoginBrand()
            if (!state.prefillComplete) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(stringResource(R.string.login_action_loading), style = NovumType.Body, color = NovumPalette.PaperMuted)
                }
            } else key(state.step, state.serviceKind, state.loginMethod) {
                NovumInitialFocus(first)
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    Column(
                        Modifier.widthIn(max = if (state.step == LoginStep.ChooseProvider || state.step == LoginStep.ChooseMethod) 880.dp else 600.dp)
                            .fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 20.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        if (state.step != LoginStep.ChooseProvider) {
                            LoginLink(stringResource(when (state.step) {
                                LoginStep.ChooseMethod -> R.string.login_flow_back_provider
                                LoginStep.ConfigureServer -> if (state.editingServer) R.string.login_flow_back_login
                                    else if (state.serviceKind == ServiceKind.UhdNow) R.string.login_flow_back_method else R.string.login_flow_back_provider
                                else -> if (state.serviceKind == ServiceKind.UhdNow) R.string.login_flow_back_method else R.string.login_flow_back_provider
                            }), goBack, Modifier.focusRequester(backFocus))
                            Text(if (state.serviceKind == ServiceKind.Emby) "Emby" else "UHDNow",
                                style = NovumType.Caption, color = NovumPalette.PaperMuted)
                        }
                        if (state.reauthentication) Text(stringResource(R.string.login_flow_expired), style = NovumType.Caption, color = NovumPalette.PaperMuted)
                        Text(stringResource(when (state.step) {
                            LoginStep.ChooseProvider -> R.string.login_flow_provider_title
                            LoginStep.ChooseMethod -> R.string.login_flow_method_title
                            LoginStep.ConfigureServer -> if (state.serviceKind == ServiceKind.UhdNow) R.string.login_flow_server_uhd else R.string.login_flow_server_emby
                            LoginStep.Authenticate -> if (state.loginMethod == LoginMethod.Code) R.string.login_flow_code_title else R.string.login_flow_password_title
                        }), style = NovumType.Title, color = NovumPalette.Paper)
                        when (state.step) {
                            LoginStep.ChooseProvider -> {
                                LoginChoiceGrid {
                                    loginProviders.forEach { provider ->
                                        LoginChoiceCard(provider.name,
                                            stringResource(if (provider.kind == ServiceKind.Emby) R.string.login_flow_emby_hint else R.string.login_flow_uhd_hint),
                                            onClick = { viewModel.selectProvider(provider.kind) },
                                            logo = if (provider.kind == ServiceKind.Emby) com.novum.tv.R.drawable.emby_service_logo else com.novum.tv.R.drawable.uhdnow_service_logo,
                                            modifier = Modifier.weight(1f).then(if (state.serviceKind == provider.kind) Modifier.focusRequester(first) else Modifier))
                                    }
                                }
                            }
                            LoginStep.ChooseMethod -> {
                                LoginChoiceGrid {
                                    loginProviders.first { it.kind == state.serviceKind }.methods.forEach { method ->
                                        LoginChoiceCard(stringResource(if (method == LoginMethod.Code) R.string.login_flow_method_code else R.string.login_flow_method_password),
                                            stringResource(if (method == LoginMethod.Code) R.string.login_flow_code_hint else R.string.login_flow_password_hint),
                                            onClick = { viewModel.selectMethod(method) },
                                            modifier = Modifier.weight(1f).then(if (method == state.loginMethod) Modifier.focusRequester(first) else Modifier))
                                    }
                                }
                                if (state.configuredServer.isNullOrBlank()) Text(stringResource(R.string.login_flow_first_server), style = NovumType.Caption, color = NovumPalette.PaperMuted)
                                else LoginServerSummary(state.server, { viewModel.editServer() }, Modifier.focusRequester(editFocus))
                            }
                            LoginStep.ConfigureServer -> {
                                LoginTextField(state.serverDraft, viewModel::onServerDraftChange, stringResource(R.string.login_server),
                                    enabled = !state.loading, keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done,
                                    modifier = Modifier.focusRequester(first).fieldNavigation(up = backFocus, down = submitFocus),
                                    keyboardActions = KeyboardActions(onDone = { keyboard?.hide(); viewModel.saveServer() }))
                                Text(stringResource(R.string.login_flow_server_hint), style = NovumType.Caption, color = NovumPalette.PaperMuted)
                                NovumButton(onClick = { keyboard?.hide(); viewModel.saveServer() }, enabled = !state.loading, centerContent = true,
                                    modifier = Modifier.fillMaxWidth().focusRequester(submitFocus).fieldNavigation(up = first)) {
                                    Text(stringResource(if (state.loading) R.string.login_flow_saving else R.string.login_flow_save_server), style = NovumType.ButtonLg)
                                }
                            }
                            LoginStep.Authenticate -> {
                                if (state.loginMethod == LoginMethod.Code) {
                                    Text(stringResource(R.string.login_flow_code_hint), style = NovumType.Caption, color = NovumPalette.PaperMuted)
                                    UhdLoginCodeField(state.loginCode, viewModel::onLoginCodeChange, submit, enabled = !state.loading,
                                        modifier = Modifier.focusRequester(first).fieldNavigation(up = backFocus, down = rememberFocus))
                                } else {
                                    LoginTextField(state.username, viewModel::onUsernameChange, stringResource(R.string.login_username), enabled = !state.loading,
                                        modifier = Modifier.focusRequester(first).fieldNavigation(up = backFocus, down = passwordFocus),
                                        keyboardActions = KeyboardActions(onNext = { passwordFocus.requestFocus() }))
                                    LoginTextField(state.password, viewModel::onPasswordChange, stringResource(R.string.login_password), enabled = !state.loading,
                                        isPassword = true, keyboardType = KeyboardType.Password, imeAction = ImeAction.Done,
                                        modifier = Modifier.focusRequester(passwordFocus).fieldNavigation(up = first, down = rememberFocus),
                                        keyboardActions = KeyboardActions(onDone = { submit() }))
                                }
                                LoginRemember(stringResource(R.string.login_remember_state), state.remember, viewModel::onRememberChange,
                                    enabled = !state.loading, modifier = Modifier.fillMaxWidth().focusRequester(rememberFocus)
                                        .fieldNavigation(up = if (state.loginMethod == LoginMethod.Code) first else passwordFocus, down = submitFocus))
                                NovumButton(onClick = submit, enabled = !state.loading, centerContent = true,
                                    modifier = Modifier.fillMaxWidth().focusRequester(submitFocus).fieldNavigation(up = rememberFocus, down = editFocus)) {
                                    Text(stringResource(if (state.loading) R.string.login_action_loading else R.string.login_action), style = NovumType.ButtonLg)
                                }
                                LoginServerSummary(state.server, { keyboard?.hide(); viewModel.editServer() }, Modifier.focusRequester(editFocus))
                            }
                        }
                        val errorText = when (state.missingField) {
                            LoginUiState.LoginField.Server -> stringResource(R.string.login_error_server)
                            LoginUiState.LoginField.Port -> stringResource(R.string.login_error_port)
                            LoginUiState.LoginField.Username -> stringResource(R.string.login_error_username)
                            LoginUiState.LoginField.Password -> stringResource(R.string.login_error_password)
                            LoginUiState.LoginField.Code -> stringResource(R.string.login_uhd_code_invalid)
                            LoginUiState.LoginField.WebAddress -> stringResource(R.string.login_browser_invalid_web)
                            null -> state.networkError?.userMessage()
                        }
                        errorText?.let { Text(it, style = NovumType.Caption, color = NovumPalette.Danger,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
                    }
                }
            }
        }
    }
    confirmationServer?.let { pending ->
        NovumConfirmDialog(title = stringResource(R.string.login_cleartext_title), message = stringResource(R.string.login_cleartext_message),
            confirmText = stringResource(R.string.login_cleartext_confirm), cancelText = stringResource(R.string.login_cleartext_cancel),
            onConfirm = {
                confirmationServer = null
                if (viewModel.state.value.server == pending && viewModel.state.value.step == LoginStep.Authenticate) {
                    acknowledgedServer = pending
                    viewModel.submit()
                }
            }, onCancel = { confirmationServer = null })
    }
}

@Composable
private fun LoginChoiceGrid(content: @Composable RowScope.() -> Unit) {
    // Both choices fit side by side at TV sizes; the scrolling page keeps large text reachable.
    Row(Modifier.fillMaxWidth().focusGroup(), horizontalArrangement = Arrangement.spacedBy(20.dp), content = content)
}

@Composable
private fun LoginChoiceCard(title: String, description: String, onClick: () -> Unit, modifier: Modifier = Modifier, logo: Int? = null) {
    var focused by remember { mutableStateOf(false) }
    Column(modifier.heightIn(min = 168.dp).clip(NovumShapes.Card)
        .background(if (focused) NovumPalette.Paper else NovumPalette.Glass)
        .border(1.dp, if (focused) NovumPalette.Paper else NovumPalette.ControlOutline, NovumShapes.Card)
        .onFocusChanged { focused = it.isFocused }.clickable(onClick = onClick).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        logo?.let { Image(painterResource(it), null, Modifier.size(36.dp), colorFilter = if (focused) ColorFilter.tint(NovumPalette.Ink) else null) }
        Text(title, style = NovumType.Section, color = if (focused) NovumPalette.Ink else NovumPalette.Paper)
        Text(description, style = NovumType.Caption, color = if (focused) NovumPalette.Ink else NovumPalette.PaperMuted)
    }
}

@Composable
private fun LoginServerSummary(server: String, onEdit: () -> Unit, modifier: Modifier = Modifier) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(server, style = NovumType.Caption, color = NovumPalette.PaperMuted, maxLines = 2, overflow = TextOverflow.Ellipsis)
        LoginLink(stringResource(R.string.login_flow_change_server), onEdit, modifier)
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
