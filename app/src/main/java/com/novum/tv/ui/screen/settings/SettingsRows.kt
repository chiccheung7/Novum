package com.novum.tv.ui.screen.settings

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.focusProperties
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
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import com.novum.tv.core.designsystem.R
import com.novum.tv.ui.component.NovumButton
import com.novum.tv.ui.component.NovumOptionListDialog
import com.novum.tv.ui.icon.NovumIcons
import com.novum.tv.ui.theme.NovumPalette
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

/** Let Up reveal the read-only details above the first action before leaving the page. */
@Composable
internal fun Modifier.revealHeaderOnUp(scroll: ScrollState): Modifier {
    val scope = rememberCoroutineScope()
    return onPreviewKeyEvent { event ->
        if (event.key != Key.DirectionUp || event.type != KeyEventType.KeyDown || !scroll.canScrollBackward) {
            return@onPreviewKeyEvent false
        }
        scope.launch { scroll.scrollTo(0) }
        true
    }
}

/** Right/OK from the sidebar re-enters the last live control of the current section. */
internal val LocalSettingsFocus = staticCompositionLocalOf<MutableState<FocusRequester?>?> { null }

@Composable
internal fun Modifier.rememberSettingFocus(enabled: Boolean): Modifier {
    val last = LocalSettingsFocus.current ?: return this
    if (!enabled) return this
    val target = remember { FocusRequester() }
    DisposableEffect(last, target) {
        onDispose { if (last.value === target) last.value = null }
    }
    return focusRequester(target).onFocusChanged { if (it.isFocused) last.value = target }
}

/** Only the trailing control owns focus, click handling and the setting's accessible name. */
@Composable
internal fun SettingsRow(
    label: String,
    value: String,
    onAction: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    opensList: Boolean = false,
    selected: Boolean = false,
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.End),
    ) {
        if (label.isNotEmpty()) {
            Text(label, modifier = Modifier.weight(1f), style = NovumType.Body, color = NovumPalette.Paper)
        }
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
            NovumButton(
                onClick = onAction,
                idle = if (selected) NovumPalette.RowSelected else NovumPalette.Glass,
                enabled = enabled,
                centerContent = true,
                modifier = modifier.widthIn(min = 120.dp).width(IntrinsicSize.Max)
                    .rememberSettingFocus(enabled).focusProperties { canFocus = enabled }
                    .semantics {
                        if (label.isNotEmpty()) {
                            contentDescription = label
                            stateDescription = value
                        }
                    },
                scale = ButtonDefaults.scale(focusedScale = 1f, pressedScale = 1f),
            ) {
                Text(
                    value, modifier = Modifier.weight(1f, fill = false), textAlign = TextAlign.Center,
                    style = NovumType.ButtonLg,
                )
                if (opensList) {
                    Icon(NovumIcons.ChevronDown, contentDescription = null, modifier = Modifier.padding(start = 8.dp).size(16.dp))
                }
            }
        }
    }
}

/** Standalone actions already describe what OK does. */
@Composable
internal fun SettingsAction(
    text: String,
    onAction: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    SettingsRow(label = "", value = text, onAction = onAction, modifier = modifier, enabled = enabled)
}

@Composable
internal fun SettingsSwitchRow(
    text: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    SettingsRow(
        label = text,
        value = stringResource(if (checked) R.string.settings_state_on else R.string.settings_state_off),
        onAction = { onCheckedChange(!checked) },
        selected = checked,
        modifier = modifier.semantics {
            role = Role.Switch
            toggleableState = if (checked) ToggleableState.On else ToggleableState.Off
        },
    )
}

/** Selecting an option is the only action that writes a multi-value preference. */
@Composable
internal fun SettingsChoiceRow(
    label: String,
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    fallbackValue: String? = null,
) {
    var open by remember(enabled) { mutableStateOf(false) }
    SettingsRow(
        label = label,
        value = options.getOrNull(selectedIndex) ?: fallbackValue ?: stringResource(R.string.settings_option_default),
        onAction = { open = true },
        modifier = modifier,
        enabled = enabled && options.isNotEmpty(),
        opensList = true,
    )
    if (open && options.isNotEmpty()) {
        NovumOptionListDialog(
            title = label,
            options = options,
            selectedIndex = selectedIndex.takeIf { it in options.indices },
            onSelect = { index ->
                open = false
                onSelect(index)
            },
            onDismiss = { open = false },
        )
    }
}
