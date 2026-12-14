package com.novum.tv.ui.screen.login

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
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
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import androidx.tv.material3.Border
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.LocalContentColor
import com.novum.tv.core.designsystem.R
import com.novum.tv.data.session.LoginMethod
import com.novum.tv.data.session.ServiceKind
import com.novum.tv.ui.common.userMessage
import com.novum.tv.ui.component.*
import com.novum.tv.ui.icon.NovumIcons
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumFocusTokens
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
    var confirmationServer by remember { mutableStateOf<String?>(null) }
    var acknowledgedServer by remember { mutableStateOf<String?>(null) }
    var protocolOpen by remember { mutableStateOf(false) }
    val first = remember(state.step, state.serviceKind, state.loginMethod) { FocusRequester() }
    val protocolFocus = remember { FocusRequester() }
    val portFocus = remember { FocusRequester() }
    val passwordFocus = remember { FocusRequester() }
    val rememberFocus = remember { FocusRequester() }
    val submitFocus = remember { FocusRequester() }
    val editFocus = remember { FocusRequester() }
    var restoreEditFocus by remember { mutableStateOf(false) }
    var restoreProtocolFocus by remember { mutableStateOf(false) }
    var restoreSubmitFocus by remember { mutableStateOf(false) }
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
    BackHandler(state.step != LoginStep.ChooseProvider && !protocolOpen && confirmationServer == null) { goBack() }
    LaunchedEffect(reauthenticate) { if (reauthenticate) viewModel.enterReauthentication() }
    DisposableEffect(viewModel) { onDispose { viewModel.leave() } }
    LaunchedEffect(state.success) { if (state.success) onLoggedIn() }
    LaunchedEffect(state.step, state.serviceKind, state.loginMethod, state.configuredServer) {
        acknowledgedServer = null
        confirmationServer = null
        protocolOpen = false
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
        val codeLogin = state.step == LoginStep.Authenticate && state.loginMethod == LoginMethod.Code
        val panelTop = when (state.step) {
            LoginStep.ChooseProvider -> 146.dp
            LoginStep.ChooseMethod -> 126.dp
            LoginStep.ConfigureServer -> 88.dp
            // Align both methods' remember, submit and server controls on the TV canvas.
            LoginStep.Authenticate -> if (codeLogin) 144.dp else 64.dp
        }.coerceAtMost(maxHeight * .27f)
        Box(Modifier.fillMaxWidth().padding(horizontal = 58.dp).padding(top = 28.dp)) {
            NovumBrandLockup(height = 28.dp)
        }
        if (!state.prefillComplete) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.login_action_loading), style = NovumType.LoginBody, color = NovumPalette.LoginMuted)
            }
        } else key(state.step, state.serviceKind, state.loginMethod) {
            val initial = remember { if (restoreEditFocus && state.step != LoginStep.ConfigureServer) editFocus else first }
            NovumInitialFocus(initial)
            LaunchedEffect(initial) { restoreEditFocus = false }
            Box(Modifier.fillMaxSize().padding(top = panelTop, bottom = 32.dp, start = 58.dp, end = 58.dp),
                contentAlignment = Alignment.TopCenter) {
                // 留出整行按钮放大时的绘制空间，表单本身仍为 430dp。
                val focusInset = if (choosing) 0.dp else 8.dp
                Column(Modifier.widthIn(max = when (state.step) {
                    LoginStep.ChooseProvider -> 800.dp
                    LoginStep.ChooseMethod -> 630.dp
                    else -> 430.dp + focusInset * 2
                }).fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(start = focusInset, end = focusInset, bottom = 4.dp),
                    horizontalAlignment = if (choosing) Alignment.CenterHorizontally else Alignment.Start) {
                    Text(stringResource(when (state.step) {
                        LoginStep.ChooseProvider -> R.string.login_flow_provider_title
                        LoginStep.ChooseMethod -> R.string.login_flow_method_title
                        LoginStep.ConfigureServer -> if (state.editingServer) R.string.login_flow_edit_server_title else R.string.login_flow_server_title
                        LoginStep.Authenticate -> if (state.loginMethod == LoginMethod.Code) R.string.login_flow_code_title else R.string.login_flow_password_title
                    }), style = NovumType.LoginTitle, color = NovumPalette.LoginForeground)
                    if (state.reauthentication) {
                        Spacer(Modifier.height(4.dp))
                        Text(stringResource(R.string.login_flow_expired),
                            style = NovumType.LoginCaption, color = NovumPalette.LoginMuted)
                    }
                    Spacer(Modifier.height(when {
                        choosing -> 30.dp
                        codeLogin -> 22.dp
                        else -> 14.dp
                    }))
                    when (state.step) {
                        LoginStep.ChooseProvider -> {
                            LoginChoiceGrid {
                                loginProviders.forEach { provider ->
                                    LoginChoiceCard(provider.name,
                                        onClick = { viewModel.selectProvider(provider.kind) },
                                        logo = when (provider.kind) {
                                            ServiceKind.Emby -> com.novum.tv.R.drawable.emby_service_logo
                                            ServiceKind.Jellyfin -> com.novum.tv.R.drawable.jellyfin_service_logo
                                            ServiceKind.UhdNow -> com.novum.tv.R.drawable.uhdnow_service_logo
                                        },
                                        modifier = Modifier.weight(1f).then(if (state.serviceKind == provider.kind) Modifier.focusRequester(first) else Modifier))
                                }
                            }
                        }
                        LoginStep.ChooseMethod -> {
                            LoginChoiceGrid {
                                loginProviders.first { it.kind == state.serviceKind }.methods.forEach { method ->
                                    LoginChoiceCard(stringResource(if (method == LoginMethod.Code) R.string.login_flow_method_code else R.string.login_flow_method_password),
                                        icon = if (method == LoginMethod.Code) NovumIcons.Key else NovumIcons.Person,
                                        onClick = { viewModel.selectMethod(method) },
                                        modifier = Modifier.weight(1f).then(if (method == state.loginMethod) Modifier.focusRequester(first) else Modifier))
                                }
                            }
                            if (!state.configuredServer.isNullOrBlank()) {
                                Spacer(Modifier.height(22.dp))
                                LoginServerSummary(state.server, { viewModel.editServer() }, Modifier.widthIn(max = 430.dp).focusRequester(editFocus))
                            }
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
                                { keyboard?.hide(); viewModel.saveServer() }, Modifier.fillMaxWidth().focusRequester(submitFocus).fieldNavigation(up = portFocus),
                                enabled = !state.loading, focusedScale = NovumFocusTokens.WideButtonScale)
                        }
                        LoginStep.Authenticate -> {
                            if (state.loginMethod == LoginMethod.Code) {
                                UhdLoginCodeField(state.loginCode, viewModel::onLoginCodeChange, submit, enabled = !state.loading,
                                    modifier = Modifier.focusRequester(first).fieldNavigation(down = editFocus))
                            } else {
                                LoginTextField(state.username, viewModel::onUsernameChange, stringResource(R.string.login_username), enabled = !state.loading,
                                    modifier = Modifier.focusRequester(first).fieldNavigation(down = passwordFocus),
                                    keyboardActions = KeyboardActions(onNext = { passwordFocus.requestFocus() }))
                                Spacer(Modifier.height(8.dp))
                                LoginTextField(state.password, viewModel::onPasswordChange, stringResource(R.string.login_password), enabled = !state.loading,
                                    isPassword = true, keyboardType = KeyboardType.Password, imeAction = ImeAction.Done,
                                    modifier = Modifier.focusRequester(passwordFocus).fieldNavigation(up = first, down = editFocus),
                                    keyboardActions = KeyboardActions(onDone = { submit() }))
                            }
                            LoginError(errorText)
                            Spacer(Modifier.height(8.dp))
                            LoginServerSummary(state.server, { keyboard?.hide(); viewModel.editServer() },
                                Modifier.focusRequester(editFocus).fieldNavigation(
                                    up = if (state.loginMethod == LoginMethod.Code) first else passwordFocus,
                                    down = rememberFocus,
                                ), !state.loading)
                            Spacer(Modifier.height(8.dp))
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                LoginRemember(stringResource(R.string.login_remember_state), state.remember, viewModel::onRememberChange,
                                    enabled = !state.loading, modifier = Modifier.weight(1f).focusRequester(rememberFocus)
                                        .fieldNavigation(up = editFocus)
                                        .focusProperties { right = submitFocus })
                                LoginPrimaryButton(stringResource(if (state.loading) R.string.login_action_loading else R.string.login_action), submit,
                                    Modifier.width(216.dp).heightIn(min = 48.dp).focusRequester(submitFocus)
                                        .fieldNavigation(up = editFocus).focusProperties { left = rememberFocus }, !state.loading)
                            }
                        }
                    }
                }
            }
        }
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
    val density = LocalDensity.current
    var cardHeight by remember { mutableStateOf(120.dp) }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // verticalScroll clips the cross axis too. Keep the scaled cards and
        // their border inside its viewport, including the first and last card.
        val focusPadding = NovumFocusTokens.bleed(
            maxOf(maxWidth / 2, cardHeight),
        )
        Row(
            Modifier.fillMaxWidth().padding(focusPadding)
                .onSizeChanged { cardHeight = with(density) { it.height.toDp() } }
                .focusGroup(),
            horizontalArrangement = Arrangement.spacedBy(24.dp),
            content = content,
        )
    }
}

@Composable
private fun LoginChoiceCard(title: String, onClick: () -> Unit,
    modifier: Modifier = Modifier, logo: Int? = null, icon: ImageVector? = null) {
    val shape = RoundedCornerShape(12.dp)
    Card(
        onClick = onClick,
        modifier = modifier.legacyCardGlow(shape).semantics { role = Role.Button },
        shape = CardDefaults.shape(shape),
        scale = CardDefaults.scale(focusedScale = NovumFocusTokens.CardScale),
        colors = CardDefaults.colors(
            containerColor = NovumPalette.LoginSurface,
            contentColor = NovumPalette.LoginForeground,
            focusedContainerColor = NovumPalette.Paper,
            focusedContentColor = NovumPalette.Ink,
            pressedContainerColor = NovumPalette.PaperPressed,
            pressedContentColor = NovumPalette.Ink,
        ),
        border = novumCardBorder(idle = Border(BorderStroke(1.dp, NovumPalette.LoginOutline))),
        glow = novumCardGlow,
    ) {
        Row(Modifier.fillMaxWidth().heightIn(min = 132.dp).padding(horizontal = 8.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
            logo?.let { Image(painterResource(it), null, Modifier.size(32.dp)) }
            icon?.let { Icon(it, null, Modifier.size(28.dp)) }
            BasicText(
                title, maxLines = 1, softWrap = false,
                style = NovumType.Section.copy(color = LocalContentColor.current),
                autoSize = TextAutoSize.StepBased(
                    minFontSize = NovumType.Caption.fontSize / LocalDensity.current.fontScale.coerceAtLeast(1f),
                    maxFontSize = NovumType.Section.fontSize,
                ),
            )
        }
    }
}

/** One focus target groups the active address and its edit affordance. */
@Composable
private fun LoginServerSummary(server: String, onEdit: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val shape = RoundedCornerShape(9.dp)
    Button(
        onClick = onEdit,
        enabled = enabled,
        modifier = modifier.fillMaxWidth().heightIn(min = 44.dp).focusProperties { canFocus = enabled },
        shape = ButtonDefaults.shape(shape),
        scale = ButtonDefaults.scale(focusedScale = NovumFocusTokens.WideButtonScale),
        colors = novumButtonColors(idle = NovumPalette.LoginSurface),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(NovumIcons.Server, null, Modifier.size(20.dp))
            Text(server, Modifier.weight(1f), style = NovumType.LoginCaption, color = LocalContentColor.current,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(stringResource(R.string.login_flow_change_server), style = NovumType.LoginCaption, color = LocalContentColor.current)
            Icon(NovumIcons.Edit, null, Modifier.size(18.dp))
        }
    }
}

@Composable
private fun LoginProtocolField(protocol: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean) {
    Column(Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.login_flow_protocol), style = NovumType.LoginCaption, color = NovumPalette.LoginMuted)
        Spacer(Modifier.height(6.dp))
        val shape = RoundedCornerShape(9.dp)
        Button(
            onClick = onClick,
            enabled = enabled,
            modifier = modifier.fillMaxWidth().heightIn(min = 44.dp).focusProperties { canFocus = enabled },
            shape = ButtonDefaults.shape(shape),
            scale = ButtonDefaults.scale(focusedScale = NovumFocusTokens.WideButtonScale),
            colors = novumButtonColors(idle = NovumPalette.LoginSurface),
            border = ButtonDefaults.border(
                border = Border(BorderStroke(1.dp, NovumPalette.LoginOutline)),
                focusedBorder = Border.None,
                disabledBorder = Border.None,
                focusedDisabledBorder = Border.None,
            ),
            contentPadding = PaddingValues(horizontal = 15.dp, vertical = 8.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(protocol.uppercase(), Modifier.weight(1f), style = NovumType.LoginBody, color = LocalContentColor.current)
                Icon(NovumIcons.ChevronDown, null, Modifier.size(20.dp))
            }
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
                    val selected = item == protocol
                    val interactions = remember { MutableInteractionSource() }
                    val focused by interactions.collectIsFocusedAsState()
                    val pressed by interactions.collectIsPressedAsState()
                    val content = if (pressed || focused) NovumPalette.LoginBackground else NovumPalette.LoginForeground
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .then(if (selected) Modifier.focusRequester(first) else Modifier)
                        .tvFocusScale(NovumFocusTokens.WideButtonScale)
                        .clip(RoundedCornerShape(8.dp)).background(when {
                            pressed -> NovumPalette.PaperPressed
                            focused -> NovumPalette.LoginFocus
                            selected -> NovumPalette.RowSelected
                            else -> Color.Transparent
                        })
                        .selectable(selected, interactionSource = interactions, indication = null,
                            role = Role.RadioButton, onClick = { onSelect(item) })
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text(item.uppercase(), style = NovumType.LoginBody, color = content)
                        if (selected) Icon(NovumIcons.Check, null, Modifier.size(20.dp), tint = content)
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
    focusedScale: Float = NovumFocusTokens.CompactButtonScale,
) {
    NovumButton(
        onClick = onClick,
        modifier = modifier.fillMaxWidth().focusProperties { canFocus = enabled },
        enabled = enabled,
        centerContent = true,
        scale = ButtonDefaults.scale(focusedScale = focusedScale, pressedScale = 1f),
        idle = NovumPalette.LoginSurface,
    ) {
        Text(text, style = NovumType.ButtonLg)
    }
}

@Composable
private fun LoginRemember(text: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val interactions = remember { MutableInteractionSource() }
    val focused by interactions.collectIsFocusedAsState()
    val pressed by interactions.collectIsPressedAsState()
    val content = when {
        !enabled -> NovumPalette.PaperFaint
        focused || pressed -> NovumPalette.LoginBackground
        else -> NovumPalette.LoginForeground
    }
    val shape = RoundedCornerShape(4.dp)
    Row(modifier.heightIn(min = 48.dp)
        .tvFocusScale(NovumFocusTokens.WideButtonScale)
        .clip(com.novum.tv.ui.theme.NovumShapes.Pill).background(when {
            !enabled -> NovumPalette.GlassDisabled
            pressed -> NovumPalette.PaperPressed
            focused -> NovumPalette.LoginFocus
            else -> Color.Transparent
        })
        .semantics { contentDescription = text }
        .toggleable(checked, interactionSource = interactions, indication = null,
            enabled = enabled, role = Role.Checkbox, onValueChange = onCheckedChange)
        .padding(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(19.dp).clip(shape)
            .background(if (checked) content else Color.Transparent)
            .border(1.dp, content, shape), contentAlignment = Alignment.Center) {
            if (checked) Icon(NovumIcons.Check, null, Modifier.size(15.dp),
                tint = if (enabled && (focused || pressed)) NovumPalette.LoginForeground else NovumPalette.LoginBackground)
        }
        Text(text, style = NovumType.LoginCaption, color = content)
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
            Box(Modifier.fillMaxWidth()) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    repeat(8) { index ->
                        if (index == 4) Spacer(Modifier.width(14.dp))
                        Box(Modifier.weight(1f).heightIn(min = 60.dp)
                            .border(width = if (focused && index == activeCell) 2.dp else 1.dp,
                                color = if (focused && index == activeCell) NovumPalette.LoginFocus else NovumPalette.LoginOutline,
                                shape = RoundedCornerShape(6.dp)), contentAlignment = Alignment.Center) {
                            Text(value.getOrNull(index)?.toString() ?: "–", style = NovumType.LoginChoice, color = NovumPalette.LoginForeground)
                        }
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
