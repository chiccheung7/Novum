package com.novum.tv.ui.screen.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import com.novum.tv.core.designsystem.R
import com.novum.tv.ui.component.NovumInitialFocus
import com.novum.tv.ui.component.NovumNoScrollDeadZone
import com.novum.tv.ui.component.NovumTabScrollBinding
import com.novum.tv.ui.component.novumTabScrollBottomInset
import com.novum.tv.ui.icon.NovumIcons
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumShapes
import com.novum.tv.ui.theme.NovumType

/** Small, fully composed grid keeps D-pad targets and return focus stable. */
@Composable
internal fun SettingsCategoryHub(
    nativeFeaturesAvailable: Boolean,
    lastSection: String,
    onOpenSection: (SettingsSection) -> Unit,
) {
    val sections = SettingsSection.entries.filter { it != SettingsSection.Team || nativeFeaturesAvailable }
    val returnSection = sections.firstOrNull { it.name == lastSection } ?: sections.first()
    val returnFocus = remember { FocusRequester() }
    val scrollState = rememberScrollState()
    NovumTabScrollBinding(scrollState)
    NovumInitialFocus(returnFocus)
    NovumNoScrollDeadZone {
        Column(
            Modifier.fillMaxWidth().verticalScroll(scrollState).padding(bottom = novumTabScrollBottomInset()),
            verticalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            Text(stringResource(R.string.top_nav_settings), style = NovumType.Title, color = NovumPalette.Paper)
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val fontScale = LocalDensity.current.fontScale
                val count = when {
                    maxWidth >= 1000.dp && fontScale <= 1.3f -> 4
                    maxWidth >= 760.dp && fontScale <= 1.3f -> 3
                    maxWidth >= 560.dp && fontScale <= 1.5f -> 2
                    else -> 1
                }
                Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
                    sections.chunked(count).forEach { group ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                            group.forEach { section ->
                                SettingsCategoryCard(section, { onOpenSection(section) },
                                    Modifier.weight(1f), returnFocus.takeIf { section == returnSection })
                            }
                            repeat(count - group.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsCategoryCard(section: SettingsSection, onClick: () -> Unit, modifier: Modifier, focus: FocusRequester?) {
    var focused by remember { mutableStateOf(false) }
    val color = if (focused) NovumPalette.Ink else NovumPalette.Paper
    Column(
        modifier.heightIn(min = 180.dp)
            .then(if (focus != null) Modifier.focusRequester(focus) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .clip(NovumShapes.Large)
            .background(if (focused) NovumPalette.Paper else NovumPalette.Glass)
            .border(1.dp, if (focused) NovumPalette.Paper else NovumPalette.Border, NovumShapes.Large)
            .clickable(onClick = onClick)
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(section.icon(), contentDescription = null, tint = color, modifier = Modifier.size(28.dp))
        Text(stringResource(section.labelRes), style = NovumType.Section, color = color)
        Text(stringResource(section.descriptionRes()), style = NovumType.Caption, color = color)
    }
}

private fun SettingsSection.icon(): ImageVector = when (this) {
    SettingsSection.Account -> NovumIcons.Person
    SettingsSection.Appearance -> NovumIcons.Home
    SettingsSection.Playback -> NovumIcons.Play
    SettingsSection.Subtitle -> NovumIcons.Subtitle
    SettingsSection.Network -> NovumIcons.Speed
    SettingsSection.Team -> NovumIcons.WatchParty
    SettingsSection.About -> NovumIcons.Info
}

private fun SettingsSection.descriptionRes(): Int = when (this) {
    SettingsSection.Account -> R.string.settings_category_account_description
    SettingsSection.Appearance -> R.string.settings_category_appearance_description
    SettingsSection.Playback -> R.string.settings_category_playback_description
    SettingsSection.Subtitle -> R.string.settings_category_subtitle_description
    SettingsSection.Network -> R.string.settings_category_network_description
    SettingsSection.Team -> R.string.settings_category_team_description
    SettingsSection.About -> R.string.settings_category_about_description
}
