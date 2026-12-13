package com.novum.tv.ui.screen.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Border
import androidx.tv.material3.ListItem
import androidx.tv.material3.ListItemDefaults
import androidx.tv.material3.Text
import androidx.tv.material3.Switch
import androidx.tv.material3.SwitchDefaults
import com.novum.tv.core.designsystem.R
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumShapes
import com.novum.tv.ui.theme.NovumType
import kotlinx.coroutines.launch

/** Down on the final action reveals the footer without making each read-only row a focus stop. */
@Composable
internal fun Modifier.revealFooterOnDown(footer: BringIntoViewRequester): Modifier {
    val scope = rememberCoroutineScope()
    return onPreviewKeyEvent { event ->
        if (event.key != Key.DirectionDown) return@onPreviewKeyEvent false
        if (event.type == KeyEventType.KeyDown) scope.launch { footer.bringIntoView() }
        true
    }
}

/** Every preference is one full row in the same vertical remote-control path. */
@Composable
internal fun SettingsRow(
    label: String,
    value: String,
    onAction: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    trailingContent: (@Composable () -> Unit)? = null,
) {
    ListItem(
        selected = false,
        enabled = enabled,
        onClick = onAction,
        modifier = modifier.fillMaxWidth().heightIn(min = 64.dp).focusProperties { canFocus = enabled },
        shape = ListItemDefaults.shape(shape = NovumShapes.Card),
        scale = ListItemDefaults.scale(focusedScale = 1f),
        colors = ListItemDefaults.colors(
            containerColor = NovumPalette.InkElevated,
            contentColor = NovumPalette.Paper,
            focusedContainerColor = NovumPalette.SurfaceHigh,
            focusedContentColor = NovumPalette.Paper,
            pressedContainerColor = NovumPalette.Surface,
            pressedContentColor = NovumPalette.Paper,
        ),
        border = ListItemDefaults.border(
            focusedBorder = Border(BorderStroke(2.dp, NovumPalette.Paper), shape = NovumShapes.Card),
        ),
        headlineContent = {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text(label, modifier = Modifier.weight(1f), style = NovumType.Body, color = NovumPalette.Paper)
                if (trailingContent != null) trailingContent() else if (value.isNotEmpty()) {
                    Text(value, modifier = Modifier.weight(1f), textAlign = TextAlign.End,
                        style = NovumType.Caption, color = NovumPalette.Paper)
                }
            }
        },
    )
}

/** OK toggles; Left always means off and Right always means on. */
@Composable
internal fun SettingsSwitchRow(
    text: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val stateText = stringResource(if (checked) R.string.settings_state_on else R.string.settings_state_off)
    SettingsRow(
        label = text,
        value = stateText,
        onAction = { onCheckedChange(!checked) },
        modifier = modifier.onPreviewKeyEvent { event ->
            if (event.type != KeyEventType.KeyDown) false else when (event.key) {
                Key.DirectionLeft -> { if (checked) onCheckedChange(false); true }
                Key.DirectionRight -> { if (!checked) onCheckedChange(true); true }
                else -> false
            }
        }.semantics {
            contentDescription = text
            stateDescription = stateText
            role = Role.Switch
            toggleableState = if (checked) ToggleableState.On else ToggleableState.Off
        },
        trailingContent = {
            // Match JetStream's ListItem trailing Switch. The row is the
            // single remote target; this indicator has no separate click/focus.
            Switch(
                checked = checked,
                onCheckedChange = null,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = NovumPalette.Ink,
                    checkedTrackColor = NovumPalette.Paper,
                    uncheckedThumbColor = NovumPalette.PaperMuted,
                    uncheckedTrackColor = NovumPalette.Border,
                ),
            )
        },
    )
}

/** The full row stays focused while Left/Right adjusts and OK cycles the value. */
@Composable
internal fun SettingsStepperRow(
    label: String,
    value: String,
    level: Int,
    levelCount: Int,
    onLevelChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
    focusRequester: FocusRequester? = null,
) {
    val safeCount = levelCount.coerceAtLeast(2)
    val current = level.coerceIn(0, safeCount - 1)
    var pending by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(current, safeCount) { if (current == pending) pending = null }
    fun latest() = (pending ?: current).coerceIn(0, safeCount - 1)
    fun emit(next: Int) {
        val clamped = next.coerceIn(0, safeCount - 1)
        pending = clamped
        onLevelChange(clamped)
    }
    SettingsRow(
        label = label,
        value = value,
        onAction = { emit((latest() + 1) % safeCount) },
        modifier = modifier
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) false else when (event.key) {
                    Key.DirectionLeft -> { emit(latest() - 1); true }
                    Key.DirectionRight -> { emit(latest() + 1); true }
                    else -> false
                }
            }
            .semantics { contentDescription = label; stateDescription = value },
    )
}
