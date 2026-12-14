package com.novum.tv.ui.screen.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.Text
import com.novum.tv.core.designsystem.R
import com.novum.tv.ui.component.NovumButton
import com.novum.tv.ui.component.NovumInitialFocus
import com.novum.tv.ui.component.novumGlassPanel
import com.novum.tv.ui.theme.NovumDimens
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumType

/** Settings-only logout confirmation using a wide, bottom-anchored TV overlay. */
@Composable
internal fun SettingsLogoutOverlay(
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
) {
    val cancelRequester = remember { FocusRequester() }
    val confirmRequester = remember { FocusRequester() }

    Dialog(
        onDismissRequest = onCancel,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        NovumInitialFocus(cancelRequester)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(NovumPalette.Scrim.copy(alpha = 0.45f)),
            contentAlignment = Alignment.BottomCenter,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .novumGlassPanel(
                        RoundedCornerShape(
                            topStart = 20.dp,
                            topEnd = 20.dp,
                        ),
                    )
                    .testTag(SETTINGS_LOGOUT_OVERLAY_TAG)
                    .padding(horizontal = NovumDimens.SafeHorizontal, vertical = 28.dp)
                    .focusGroup(),
                horizontalArrangement = Arrangement.spacedBy(36.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(R.string.settings_logout_confirm_title),
                        style = NovumType.DialogTitle,
                        color = NovumPalette.Paper,
                    )
                    Text(
                        text = stringResource(R.string.settings_logout_confirm_message),
                        style = NovumType.Body,
                        color = NovumPalette.PaperMuted,
                    )
                }

                Row(
                    modifier = Modifier.widthIn(max = 440.dp),
                    horizontalArrangement = Arrangement.spacedBy(20.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    NovumButton(
                        onClick = onCancel,
                        modifier = Modifier
                            .weight(1f)
                            .focusRequester(cancelRequester)
                            .focusProperties { end = confirmRequester },
                        centerContent = true,
                    ) {
                        Text(
                            text = stringResource(R.string.action_cancel),
                            style = NovumType.ButtonLg,
                            textAlign = TextAlign.Center,
                        )
                    }
                    NovumButton(
                        onClick = onConfirm,
                        modifier = Modifier
                            .weight(1f)
                            .focusRequester(confirmRequester)
                            .focusProperties { start = cancelRequester },
                        centerContent = true,
                        primary = true,
                    ) {
                        Text(
                            text = stringResource(R.string.settings_logout_confirm),
                            style = NovumType.ButtonLg,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        }
    }
}

internal const val SETTINGS_LOGOUT_OVERLAY_TAG = "settings_logout_bottom_overlay"
