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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicSecureTextField
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import com.novum.tv.core.designsystem.R
import com.novum.tv.data.session.LoginMethod
import com.novum.tv.data.session.ServiceKind
import com.novum.tv.ui.common.userMessage
import com.novum.tv.ui.component.*
import com.novum.tv.ui.icon.NovumIcons
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumType
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** One decision per screen, on the same 960 x 540 canvas as the home page. */
@Composable
fun LoginScreen(
    onLoggedIn: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: LoginViewModel = hiltViewModel(),
    reauthenticate: Boolean = false,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val keyboard = LocalSoftwareKeyboardController.current
    val density = LocalDensity.current
    var remoteHintHeight by remember { mutableStateOf(22.dp) }
    var confirmationServer by remember { mutableStateOf<String?>(null) }
    var acknowledgedServer by remember { mutableStateOf<String?>(null) }
    var protocolOpen by remember { mutableStateOf(false) }
    val first = remember(state.step, state.serviceKind, state.loginMethod) { FocusRequester() }
    val protocolFocus = remember { FocusRequester() }
    val portFocus = remember { FocusRequester() }
    val passwordFocus = remember { FocusRequester() }
    val rememberFocus = remember { FocusRequester() }
    val qrFocus = remember { FocusRequester() }
    val submitFocus = remember { FocusRequester() }
    val editFocus = remember { FocusRequester() }
    var restoreEditFocus by remember { mutableStateOf(false) }
    var restoreProtocolFocus by remember { mutableStateOf(false) }
    var restoreSubmitFocus by remember { mutableStateOf(false) }
    var qrOpen by remember { mutableStateOf(false) }
    var restoreQrFocus by remember { mutableStateOf(false) }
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
    val goBack = {
        keyboard?.hide()
        restoreEditFocus = state.step == LoginStep.ConfigureServer && state.editingServer
        viewModel.back()
    }
    BackHandler(state.step != LoginStep.ChooseProvider && !protocolOpen && !qrOpen && confirmationServer == null) { goBack() }
    LaunchedEffect(reauthenticate) { if (reauthenticate) viewModel.enterReauthentication() }
    DisposableEffect(viewModel) { onDispose { viewModel.leave() } }
    LaunchedEffect(state.success) { if (state.success) onLoggedIn() }
    LaunchedEffect(state.step, state.serviceKind, state.loginMethod, state.configuredServer) {
        acknowledgedServer = null
        confirmationServer = null
        protocolOpen = false
        qrOpen = false
    }
    LaunchedEffect(state.missingField, state.networkError) {
        val target = when (state.missingField) {
            LoginUiState.LoginField.Password -> passwordFocus
            LoginUiState.LoginField.Port -> portFocus
            LoginUiState.LoginField.Server, LoginUiState.LoginField.Username, LoginUiState.LoginField.Code -> first
            else -> if (state.networkError != null) {
                if (state.step == LoginStep.Authenticate && state.loginMethod == LoginMethod.Code) first else submitFocus
            } else null
        }
        withFrameNanos { }
        target?.let { runCatching { it.requestFocus() } }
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
    val choosing = state.step == LoginStep.ChooseProvider || state.step == LoginStep.ChooseMethod
    BoxWithConstraints(modifier.fillMaxSize().background(NovumPalette.LoginBackground).imePadding()) {
        val panelTop = when (state.step) {
            LoginStep.ChooseProvider -> 146.dp
            LoginStep.ChooseMethod -> 126.dp
            LoginStep.ConfigureServer -> 88.dp
            LoginStep.Authenticate -> 64.dp
        }.coerceAtMost(maxHeight * .27f)
        Text(stringResource(R.string.login_wordmark), Modifier.padding(start = 58.dp, top = 28.dp),
            style = NovumType.LoginBrand, color = NovumPalette.LoginForeground)
        if (!state.prefillComplete) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.login_action_loading), style = NovumType.LoginBody, color = NovumPalette.LoginMuted)
            }
        } else key(state.step, state.serviceKind, state.loginMethod) {
            val initial = remember { if (restoreEditFocus && state.step != LoginStep.ConfigureServer) editFocus else first }
            NovumInitialFocus(initial)
            LaunchedEffect(initial) { restoreEditFocus = false }
            Box(Modifier.fillMaxSize().padding(top = panelTop, bottom = remoteHintHeight + 32.dp, start = 58.dp, end = 58.dp),
                contentAlignment = Alignment.TopCenter) {
                Column(Modifier.widthIn(max = if (choosing) 630.dp else 430.dp).fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                    horizontalAlignment = if (choosing) Alignment.CenterHorizontally else Alignment.Start) {
                    if (state.step != LoginStep.ChooseProvider) {
                        Text(if (state.serviceKind == ServiceKind.Emby) "Emby" else "UHDNow",
                            style = NovumType.LoginCaption, color = NovumPalette.LoginMuted)
                        Spacer(Modifier.height(4.dp))
                    }
                    Text(stringResource(when (state.step) {
                        LoginStep.ChooseProvider -> R.string.login_flow_provider_title
                        LoginStep.ChooseMethod -> R.string.login_flow_method_title
                        LoginStep.ConfigureServer -> if (state.editingServer) R.string.login_flow_edit_server_title else R.string.login_flow_server_title
                        LoginStep.Authenticate -> if (state.loginMethod == LoginMethod.Code) R.string.login_flow_code_title else R.string.login_flow_password_title
                    }), style = NovumType.LoginTitle, color = NovumPalette.LoginForeground)
                    Spacer(Modifier.height(if (choosing) 10.dp else 4.dp))
                    Text(stringResource(if (state.reauthentication) R.string.login_flow_expired else when (state.step) {
                        LoginStep.ChooseProvider -> R.string.login_flow_provider_intro
                        LoginStep.ChooseMethod -> R.string.login_flow_method_intro
                        LoginStep.ConfigureServer -> R.string.login_flow_server_intro
                        LoginStep.Authenticate -> if (state.loginMethod == LoginMethod.Code) R.string.login_flow_code_hint else R.string.login_flow_account_intro
                    }), style = NovumType.LoginCaption, color = NovumPalette.LoginMuted,
                        textAlign = if (choosing) TextAlign.Center else TextAlign.Start)
                    Spacer(Modifier.height(if (choosing) 30.dp else 14.dp))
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
                            Text(stringResource(R.string.login_flow_first_server), Modifier.padding(top = 23.dp),
                                style = NovumType.LoginCaption, color = NovumPalette.LoginMuted)
                        }
                        LoginStep.ChooseMethod -> {
                            LoginChoiceGrid {
                                loginProviders.first { it.kind == state.serviceKind }.methods.forEach { method ->
                                    LoginChoiceCard(stringResource(if (method == LoginMethod.Code) R.string.login_flow_method_code else R.string.login_flow_method_password),
                                        stringResource(if (method == LoginMethod.Code) R.string.login_flow_code_choice_hint else R.string.login_flow_password_hint),
                                        icon = if (method == LoginMethod.Code) NovumIcons.Key else NovumIcons.Person,
                                        onClick = { viewModel.selectMethod(method) },
                                        modifier = Modifier.weight(1f).then(if (method == state.loginMethod) Modifier.focusRequester(first) else Modifier))
                                }
                            }
                            Spacer(Modifier.height(22.dp))
                            if (state.configuredServer.isNullOrBlank()) Text(stringResource(R.string.login_flow_first_server), style = NovumType.LoginCaption, color = NovumPalette.LoginMuted)
                            else LoginServerSummary(state.server, { viewModel.editServer() }, Modifier.widthIn(max = 430.dp).focusRequester(editFocus))
                        }
                        LoginStep.ConfigureServer -> {
                            LoginProtocolField(state.serverInput.protocol, { keyboard?.hide(); protocolOpen = true },
                                Modifier.focusRequester(protocolFocus).fieldNavigation(down = first), enabled = !state.loading)
                            Spacer(Modifier.height(12.dp))
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                                LoginTextField(state.serverInput.address, viewModel::onServerChange, stringResource(R.string.login_server),
                                    enabled = !state.loading, keyboardType = KeyboardType.Uri,
                                    modifier = Modifier.weight(1f).focusRequester(first).fieldNavigation(up = protocolFocus, down = portFocus),
                                    keyboardActions = KeyboardActions(onNext = { viewModel.commitServerInput(); portFocus.requestFocus() }))
                                LoginTextField(state.serverInput.port, viewModel::onPortChange, stringResource(R.string.login_flow_port),
                                    enabled = !state.loading, keyboardType = KeyboardType.Number, imeAction = ImeAction.Done,
                                    modifier = Modifier.weight(.45f).focusRequester(portFocus).fieldNavigation(up = first, down = submitFocus),
                                    keyboardActions = KeyboardActions(onDone = { keyboard?.hide(); viewModel.saveServer() }))
                            }
                            LoginError(errorText)
                            Spacer(Modifier.height(8.dp))
                            LoginPrimaryButton(stringResource(if (state.loading) R.string.login_flow_saving else R.string.login_flow_save_server),
                                { keyboard?.hide(); viewModel.saveServer() }, Modifier.fillMaxWidth().focusRequester(submitFocus).fieldNavigation(up = portFocus), !state.loading)
                        }
                        LoginStep.Authenticate -> {
                            if (state.loginMethod == LoginMethod.Code) {
                                UhdLoginCodeField(state.loginCode, viewModel::onLoginCodeChange, submit, enabled = !state.loading,
                                    modifier = Modifier.focusRequester(first).fieldNavigation(down = qrFocus))
                                Spacer(Modifier.height(8.dp))
                                LoginPrimaryButton(
                                    stringResource(R.string.login_phone_code_entry),
                                    { keyboard?.hide(); qrOpen = true },
                                    Modifier.fillMaxWidth().focusRequester(qrFocus)
                                        .fieldNavigation(up = first, down = rememberFocus),
                                    enabled = !state.loading,
                                    secondary = true,
                                )
                            } else {
                                LoginTextField(state.username, viewModel::onUsernameChange, stringResource(R.string.login_username), enabled = !state.loading,
                                    modifier = Modifier.focusRequester(first).fieldNavigation(down = passwordFocus),
                                    keyboardActions = KeyboardActions(onNext = { passwordFocus.requestFocus() }))
                                Spacer(Modifier.height(8.dp))
                                LoginTextField(state.password, viewModel::onPasswordChange, stringResource(R.string.login_password), enabled = !state.loading,
                                    isPassword = true, keyboardType = KeyboardType.Password, imeAction = ImeAction.Done,
                                    modifier = Modifier.focusRequester(passwordFocus).fieldNavigation(up = first, down = rememberFocus),
                                    keyboardActions = KeyboardActions(onDone = { submit() }))
                            }
                            LoginError(errorText)
                            LoginRemember(stringResource(R.string.login_remember_state), state.remember, viewModel::onRememberChange,
                                enabled = !state.loading, modifier = Modifier.focusRequester(rememberFocus)
                                    .fieldNavigation(up = if (state.loginMethod == LoginMethod.Code) qrFocus else passwordFocus, down = submitFocus))
                            Spacer(Modifier.height(8.dp))
                            LoginPrimaryButton(stringResource(if (state.loading) R.string.login_action_loading else R.string.login_action), submit,
                                Modifier.fillMaxWidth().focusRequester(submitFocus).fieldNavigation(up = rememberFocus, down = editFocus), !state.loading)
                            Spacer(Modifier.height(8.dp))
                            LoginServerSummary(state.server, { keyboard?.hide(); viewModel.editServer() },
                                Modifier.focusRequester(editFocus).fieldNavigation(up = submitFocus), !state.loading)
                        }
                    }
                }
            }
        }
        Text(stringResource(R.string.login_flow_remote_hint),
            Modifier.align(Alignment.BottomStart).padding(start = 58.dp, end = 58.dp, bottom = 22.dp)
                .onSizeChanged { remoteHintHeight = with(density) { it.height.toDp() } },
            style = NovumType.LoginCaption, color = NovumPalette.LoginMuted)
    }
    if (protocolOpen) LoginProtocolDialog(state.serverInput.protocol,
        onSelect = { value -> viewModel.onProtocolChange(value); protocolOpen = false; restoreProtocolFocus = true },
        onDismiss = { protocolOpen = false; restoreProtocolFocus = true })
    LaunchedEffect(protocolOpen, restoreProtocolFocus) {
        if (!protocolOpen && restoreProtocolFocus) {
            withFrameNanos { }
            runCatching { protocolFocus.requestFocus() }
            restoreProtocolFocus = false
        }
    }
    if (qrOpen && state.step == LoginStep.Authenticate && state.loginMethod == LoginMethod.Code) {
        UhdLoginQrDialog(
            initialWebBase = state.webBase,
            onSaveWebBase = viewModel::saveWebBase,
            onDismiss = { qrOpen = false; restoreQrFocus = true },
        )
    }
    LaunchedEffect(qrOpen, restoreQrFocus) {
        if (!qrOpen && restoreQrFocus) {
            withFrameNanos { }
            runCatching { qrFocus.requestFocus() }
            restoreQrFocus = false
        }
    }
    LaunchedEffect(confirmationServer, restoreSubmitFocus) {
        if (confirmationServer == null && restoreSubmitFocus) {
            withFrameNanos { }
            runCatching { submitFocus.requestFocus() }
            restoreSubmitFocus = false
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
            }, onCancel = { confirmationServer = null; restoreSubmitFocus = true })
    }
}

@Composable
private fun LoginError(text: String?) {
    Box(Modifier.fillMaxWidth().heightIn(min = 22.dp), contentAlignment = Alignment.CenterStart) {
        if (text != null) Text(text, style = NovumType.LoginCaption, color = NovumPalette.LoginError,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    }
}

@Composable
private fun LoginChoiceGrid(content: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth().focusGroup(), horizontalArrangement = Arrangement.spacedBy(24.dp), content = content)
}

@Composable
private fun LoginChoiceCard(title: String, description: String, onClick: () -> Unit,
    modifier: Modifier = Modifier, logo: Int? = null, icon: ImageVector? = null) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(12.dp)
    Column(modifier.heightIn(min = 137.dp).clip(shape)
        .background(if (focused) NovumPalette.LoginFocus else NovumPalette.LoginSurface)
        .border(if (focused) 2.dp else 1.dp, if (focused) NovumPalette.LoginFocus else NovumPalette.LoginOutline, shape)
        .onFocusChanged { focused = it.isFocused }.clickable(role = Role.Button, onClick = onClick).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        val foreground = if (focused) NovumPalette.LoginBackground else NovumPalette.LoginForeground
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(13.dp)) {
            logo?.let { Image(painterResource(it), null, Modifier.size(28.dp), colorFilter = ColorFilter.tint(foreground)) }
            icon?.let { Icon(it, null, Modifier.size(28.dp), tint = foreground) }
            Text(title, style = NovumType.LoginChoice, color = foreground)
        }
        Text(description, style = NovumType.LoginCaption, color = if (focused) NovumPalette.LoginBackground else NovumPalette.LoginMuted)
    }
}

/** One focus target groups the active address and its edit affordance. */
@Composable
private fun LoginServerSummary(server: String, onEdit: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(9.dp)
    val foreground = if (focused) NovumPalette.LoginBackground else NovumPalette.LoginMuted
    Row(modifier.fillMaxWidth().heightIn(min = 44.dp).clip(shape)
        .background(if (focused) NovumPalette.LoginFocus else NovumPalette.LoginSurface)
        .onFocusChanged { focused = it.isFocused }.clickable(enabled = enabled, role = Role.Button, onClick = onEdit)
        .padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(NovumIcons.Server, null, Modifier.size(20.dp), tint = foreground)
        Text(server, Modifier.weight(1f), style = NovumType.LoginCaption, color = foreground,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(stringResource(R.string.login_flow_change_server), style = NovumType.LoginCaption, color = foreground)
        Icon(NovumIcons.Edit, null, Modifier.size(18.dp), tint = foreground)
    }
}

@Composable
private fun LoginProtocolField(protocol: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean) {
    Column(Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.login_flow_protocol), style = NovumType.LoginCaption, color = NovumPalette.LoginMuted)
        Spacer(Modifier.height(6.dp))
        var focused by remember { mutableStateOf(false) }
        val shape = RoundedCornerShape(9.dp)
        Row(modifier.fillMaxWidth().heightIn(min = 44.dp).clip(shape)
            .background(NovumPalette.LoginSurface)
            .border(if (focused) 2.dp else 1.dp, if (focused) NovumPalette.LoginFocus else NovumPalette.LoginOutline, shape)
            .onFocusChanged { focused = it.isFocused }.clickable(enabled = enabled, role = Role.DropdownList, onClick = onClick)
            .padding(horizontal = 15.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(protocol.uppercase(), Modifier.weight(1f), style = NovumType.LoginBody, color = NovumPalette.LoginForeground)
            Icon(NovumIcons.ChevronDown, null, Modifier.size(20.dp), tint = NovumPalette.LoginMuted)
        }
    }
}

@Composable
private fun LoginProtocolDialog(protocol: String, onSelect: (String) -> Unit, onDismiss: () -> Unit) {
    val first = remember { FocusRequester() }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        NovumInitialFocus(first)
        Box(Modifier.fillMaxSize().background(NovumPalette.Scrim), contentAlignment = Alignment.Center) {
            Column(Modifier.widthIn(max = 340.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp))
                .background(NovumPalette.LoginSurface).padding(24.dp).selectableGroup(),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.login_flow_protocol), Modifier.padding(bottom = 8.dp),
                    style = NovumType.LoginChoice, color = NovumPalette.LoginForeground)
                listOf("https", "http").forEach { item ->
                    var focused by remember { mutableStateOf(false) }
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .then(if (item == protocol) Modifier.focusRequester(first) else Modifier)
                        .clip(RoundedCornerShape(8.dp)).background(if (focused) NovumPalette.LoginFocus else Color.Transparent)
                        .onFocusChanged { focused = it.isFocused }
                        .selectable(item == protocol, role = Role.RadioButton, onClick = { onSelect(item) })
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text(item.uppercase(), style = NovumType.LoginBody, color = if (focused) NovumPalette.LoginBackground else NovumPalette.LoginForeground)
                        if (item == protocol) Icon(NovumIcons.Check, null, Modifier.size(20.dp), tint = if (focused) NovumPalette.LoginBackground else NovumPalette.LoginFocus)
                    }
                }
            }
        }
    }
}

@Composable
private fun LoginPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    secondary: Boolean = false,
) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(26.dp)
    Box(modifier.heightIn(min = 44.dp).clip(shape)
        .background(if (enabled && !secondary) NovumPalette.LoginFocus else NovumPalette.LoginSurface)
        .border(if (focused) 2.dp else 0.dp, if (focused) NovumPalette.LoginForeground else Color.Transparent, shape)
        .onFocusChanged { focused = it.isFocused }.clickable(enabled = enabled, role = Role.Button, onClick = onClick)
        .padding(horizontal = 24.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
        Text(
            text,
            style = NovumType.LoginBody,
            color = if (enabled && !secondary) NovumPalette.LoginBackground else NovumPalette.LoginForeground,
        )
    }
}

@Composable
private fun LoginRemember(text: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(4.dp)
    Row(modifier.heightIn(min = 28.dp).clip(shape)
        .background(if (focused) NovumPalette.LoginSurface else Color.Transparent)
        .border(if (focused) 1.dp else 0.dp, if (focused) NovumPalette.LoginFocus else Color.Transparent, shape)
        .onFocusChanged { focused = it.isFocused }.semantics { contentDescription = text }
        .onPreviewKeyEvent {
            when {
                !enabled || it.type != KeyEventType.KeyDown -> false
                it.key == Key.DirectionLeft -> { if (checked) onCheckedChange(false); true }
                it.key == Key.DirectionRight -> { if (!checked) onCheckedChange(true); true }
                else -> false
            }
        }.toggleable(checked, enabled = enabled, role = Role.Checkbox, onValueChange = onCheckedChange)
        .padding(horizontal = 6.dp, vertical = 3.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(19.dp).clip(shape)
            .background(if (checked) NovumPalette.LoginFocus else Color.Transparent)
            .border(1.dp, NovumPalette.LoginMuted, shape), contentAlignment = Alignment.Center) {
            if (checked) Icon(NovumIcons.Check, null, Modifier.size(15.dp), tint = NovumPalette.LoginBackground)
        }
        Text(text, style = NovumType.LoginCaption, color = NovumPalette.LoginForeground)
    }
}

@Composable
private fun LoginTextField(value: String, onValueChange: (String) -> Unit, label: String, modifier: Modifier = Modifier, enabled: Boolean = true,
    isPassword: Boolean = false, keyboardType: KeyboardType = KeyboardType.Text, imeAction: ImeAction = ImeAction.Next,
    keyboardActions: KeyboardActions = KeyboardActions.Default) {
    var focused by remember { mutableStateOf(false) }
    val keyboard = LocalSoftwareKeyboardController.current
    val field = rememberControlledTextField(value, onValueChange)
    val keyboardHandler = keyboardActions.asKeyboardActionHandler(imeAction)
    Column(modifier) {
        Text(label, Modifier.padding(bottom = 6.dp), style = NovumType.LoginCaption, color = NovumPalette.LoginMuted)
        val shape = RoundedCornerShape(9.dp)
        val fieldModifier = Modifier.fillMaxWidth().heightIn(min = 44.dp).semantics { contentDescription = label }
            .clip(shape).background(NovumPalette.LoginSurface)
            .border(if (focused) 2.dp else 1.dp, if (focused) NovumPalette.LoginFocus else NovumPalette.LoginOutline, shape)
            .onFocusChanged { focused = it.isFocused }
            .onPreviewKeyEvent { if (it.type == KeyEventType.KeyDown && it.key == Key.DirectionCenter) keyboard?.show(); false }
            .padding(horizontal = 15.dp, vertical = 9.dp)
        val style = NovumType.LoginBody.copy(color = NovumPalette.LoginForeground)
        val options = KeyboardOptions(imeAction = imeAction, keyboardType = if (isPassword) KeyboardType.Password else keyboardType)
        if (isPassword) BasicSecureTextField(state = field.state, inputTransformation = field.inputTransformation, enabled = enabled,
            modifier = fieldModifier, textStyle = style, cursorBrush = SolidColor(NovumPalette.LoginFocus),
            textObfuscationMode = TextObfuscationMode.Hidden, keyboardOptions = options, onKeyboardAction = keyboardHandler)
        else BasicTextField(state = field.state, inputTransformation = field.inputTransformation, enabled = enabled,
            modifier = fieldModifier, textStyle = style, cursorBrush = SolidColor(NovumPalette.LoginFocus),
            lineLimits = TextFieldLineLimits.SingleLine, keyboardOptions = options, onKeyboardAction = keyboardHandler)
    }
}

/** Eight cells backed by one editor: leading zeroes, paste, selection and IME are preserved. */
@Composable
private fun UhdLoginCodeField(value: String, onValueChange: (String) -> Unit, onDone: () -> Unit,
    modifier: Modifier = Modifier, enabled: Boolean = true) {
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
    BasicTextField(state = field.state, enabled = enabled, inputTransformation = field.inputTransformation,
        lineLimits = TextFieldLineLimits.SingleLine, textStyle = NovumType.LoginBody.copy(color = Color.Transparent),
        cursorBrush = SolidColor(Color.Transparent), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
        onKeyboardAction = KeyboardActionHandler { onDone() },
        modifier = modifier.fillMaxWidth().heightIn(min = 56.dp).onFocusChanged { focused = it.isFocused }
            .semantics { contentDescription = codeDescription; stateDescription = progressDescription },
        decorator = { innerTextField ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                repeat(8) { index ->
                    if (index == 4) Spacer(Modifier.width(8.dp))
                    Box(Modifier.weight(1f).heightIn(min = 52.dp)
                        .border(width = if (focused && index == activeCell) 2.dp else 1.dp,
                            color = if (focused && index == activeCell) NovumPalette.LoginFocus else NovumPalette.LoginOutline,
                            shape = RoundedCornerShape(6.dp)), contentAlignment = Alignment.Center) {
                        Text(value.getOrNull(index)?.toString() ?: "–", style = NovumType.LoginChoice, color = NovumPalette.LoginForeground)
                    }
                }
                Box(Modifier.size(1.dp)) { innerTextField() }
            }
        })
}

/** Explicit vertical targets leave horizontal caret movement available inside editors. */
private fun Modifier.fieldNavigation(up: FocusRequester? = null, down: FocusRequester? = null): Modifier = onPreviewKeyEvent { event ->
    if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
    val target = when (event.key) {
        Key.DirectionUp -> up
        Key.DirectionDown -> down
        else -> null
    }
    if (target != null) { target.requestFocus(); true } else false
}
