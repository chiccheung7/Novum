package com.novum.tv.ui.screen.login

import android.graphics.Bitmap
import androidx.core.graphics.createBitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.tv.material3.Text
import com.google.zxing.BarcodeFormat
import com.google.zxing.MultiFormatWriter
import com.google.zxing.common.BitMatrix
import com.novum.tv.core.designsystem.R
import com.novum.tv.ui.component.NovumInitialFocus
import com.novum.tv.ui.component.asKeyboardActionHandler
import com.novum.tv.ui.component.rememberControlledTextField
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumType

/**
 * A local QR bitmap for the user supplied UHDNow web page. It contains only the URL;
 * no API address, login code, callback or token is embedded.
 */
internal object UhdQrCode {
    fun encode(value: String, size: Int = 224): Bitmap {
        val matrix: BitMatrix = MultiFormatWriter().encode(value, BarcodeFormat.QR_CODE, size, size)
        val pixels = IntArray(matrix.width * matrix.height) { index ->
            if (matrix[index % matrix.width, index / matrix.width]) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
        }
        return createBitmap(matrix.width, matrix.height).also {
            it.setPixels(pixels, 0, matrix.width, 0, 0, matrix.width, matrix.height)
        }
    }
}

/**
 * TV-only helper for getting the one-time code on a phone. It opens no browser and
 * never claims that scanning completes authentication; the user still enters the code.
 */
@Composable
internal fun UhdLoginQrDialog(
    initialWebBase: String,
    onSaveWebBase: (String) -> Boolean,
    onDismiss: () -> Unit,
) {
    var draft by remember(initialWebBase) { mutableStateOf(initialWebBase) }
    var editing by remember(initialWebBase) { mutableStateOf(normalizeLoginWebBase(initialWebBase) == null) }
    var error by remember { mutableStateOf(false) }
    val first = remember { FocusRequester() }
    val generate = remember { FocusRequester() }
    val edit = remember { FocusRequester() }
    val close = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val normalized = normalizeLoginWebBase(draft)
    val qr = remember(normalized, editing) {
        normalized?.takeUnless { editing }?.let { runCatching { UhdQrCode.encode(it) }.getOrNull() }
    }
    val showQr: () -> Unit = {
        keyboard?.hide()
        if (normalized == null || !onSaveWebBase(normalized)) {
            error = true
            first.requestFocus()
        } else {
            editing = false
            error = false
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        NovumInitialFocus(if (editing) first else close)
        Box(
            Modifier.fillMaxSize().background(NovumPalette.Scrim).imePadding().padding(24.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                Modifier.widthIn(max = 560.dp).fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(NovumPalette.LoginSurface)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 28.dp, vertical = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    stringResource(R.string.login_phone_code_title),
                    style = NovumType.LoginChoice,
                    color = NovumPalette.LoginForeground,
                )
                Text(
                    stringResource(R.string.login_phone_code_hint),
                    style = NovumType.LoginCaption,
                    color = NovumPalette.LoginMuted,
                )
                if (editing) {
                    UhdWebBaseField(
                        value = draft,
                        onValueChange = { draft = it; error = false },
                        onDone = showQr,
                        modifier = Modifier.fillMaxWidth().focusRequester(first).fieldNavigationForQr(down = generate),
                    )
                    if (error) {
                        Text(
                            stringResource(R.string.login_phone_code_invalid_web),
                            style = NovumType.LoginCaption,
                            color = NovumPalette.LoginError,
                        )
                    }
                    UhdQrAction(
                        text = stringResource(R.string.login_phone_code_generate),
                        onClick = showQr,
                        modifier = Modifier.fillMaxWidth().focusRequester(generate).fieldNavigationForQr(up = first, down = close),
                    )
                } else if (qr != null) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(20.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Image(
                            bitmap = qr.asImageBitmap(),
                            contentDescription = stringResource(R.string.login_phone_code_qr_description),
                            modifier = Modifier.size(224.dp).background(Color.White),
                        )
                        Column(
                            Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                stringResource(R.string.login_phone_code_scan),
                                style = NovumType.LoginBody,
                                color = NovumPalette.LoginForeground,
                            )
                            Text(
                                requireNotNull(normalized),
                                style = NovumType.LoginCaption,
                                color = NovumPalette.LoginMuted,
                            )
                            Text(
                                stringResource(R.string.login_phone_code_manual),
                                style = NovumType.LoginCaption,
                                color = NovumPalette.LoginMuted,
                            )
                        }
                    }
                    UhdQrAction(
                        text = stringResource(R.string.login_phone_code_edit),
                        onClick = { editing = true },
                        modifier = Modifier.fillMaxWidth().focusRequester(edit).fieldNavigationForQr(down = close),
                    )
                } else {
                    Text(
                        stringResource(R.string.login_phone_code_qr_failed),
                        style = NovumType.LoginCaption,
                        color = NovumPalette.LoginError,
                    )
                    Text(draft, style = NovumType.LoginCaption, color = NovumPalette.LoginMuted)
                    UhdQrAction(
                        text = stringResource(R.string.login_phone_code_edit),
                        onClick = { editing = true },
                        modifier = Modifier.fillMaxWidth().focusRequester(edit).fieldNavigationForQr(down = close),
                    )
                }
                UhdQrAction(
                    text = stringResource(R.string.login_phone_code_done),
                    onClick = onDismiss,
                    modifier = Modifier.fillMaxWidth().focusRequester(close)
                        .fieldNavigationForQr(up = if (editing) generate else edit),
                )
            }
        }
    }
}

@Composable
private fun UhdWebBaseField(value: String, onValueChange: (String) -> Unit, onDone: () -> Unit, modifier: Modifier = Modifier) {
    var focused by remember { mutableStateOf(false) }
    val field = rememberControlledTextField(value, onValueChange)
    val label = stringResource(R.string.login_phone_code_web_label)
    val keyboardHandler = KeyboardActions(onDone = { onDone() }).asKeyboardActionHandler(ImeAction.Done)
    Column(modifier) {
        Text(
            label,
            style = NovumType.LoginCaption,
            color = NovumPalette.LoginMuted,
        )
        Spacer(Modifier.size(6.dp))
        androidx.compose.foundation.text.BasicTextField(
            state = field.state,
            enabled = true,
            inputTransformation = field.inputTransformation,
            lineLimits = TextFieldLineLimits.SingleLine,
            onKeyboardAction = keyboardHandler,
            modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp)
                .clip(RoundedCornerShape(9.dp)).background(NovumPalette.LoginBackground)
                .border(
                    if (focused) 2.dp else 1.dp,
                    if (focused) NovumPalette.LoginFocus else NovumPalette.LoginOutline,
                    RoundedCornerShape(9.dp),
                )
                .onFocusChanged { focused = it.isFocused }
                .semantics { contentDescription = label }
                .padding(horizontal = 14.dp, vertical = 9.dp),
            textStyle = NovumType.LoginBody.copy(color = NovumPalette.LoginForeground),
            cursorBrush = SolidColor(NovumPalette.LoginFocus),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
        )
    }
}

@Composable
private fun UhdQrAction(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    var focused by remember { mutableStateOf(false) }
    Row(
        modifier.heightIn(min = 44.dp).clip(RoundedCornerShape(22.dp))
            .background(if (focused) NovumPalette.LoginFocus else Color.Transparent)
            .border(1.dp, if (focused) NovumPalette.LoginFocus else NovumPalette.LoginOutline, RoundedCornerShape(22.dp))
            .onFocusChanged { focused = it.isFocused }
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, style = NovumType.LoginBody, color = if (focused) NovumPalette.LoginBackground else NovumPalette.LoginForeground)
    }
}

private fun Modifier.fieldNavigationForQr(up: FocusRequester? = null, down: FocusRequester? = null): Modifier =
    onPreviewKeyEvent { event ->
        if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
        val target = when (event.key) {
            Key.DirectionUp -> up
            Key.DirectionDown -> down
            else -> null
        }
        target?.requestFocus() == true
    }
