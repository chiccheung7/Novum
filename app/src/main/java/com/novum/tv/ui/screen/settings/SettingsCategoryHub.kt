package com.novum.tv.ui.screen.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ListItem
import androidx.tv.material3.Icon
import androidx.tv.material3.ListItemDefaults
import androidx.tv.material3.Text
import com.novum.tv.core.designsystem.R
import com.novum.tv.ui.component.NovumInitialFocus
import com.novum.tv.ui.component.NovumNoScrollDeadZone
import com.novum.tv.ui.component.NovumTabScrollBinding
import com.novum.tv.ui.icon.NovumIcons
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumShapes
import com.novum.tv.ui.theme.NovumType

/** Persistent JetStream-style profile navigation beside the selected settings page. */
@Composable
internal fun SettingsCategoryHub(
    nativeFeaturesAvailable: Boolean,
    selectedSection: SettingsSection,
    sectionFocusers: Map<SettingsSection, FocusRequester>,
    onSectionFocused: (SettingsSection) -> Unit,
    contentFocus: FocusRequester,
    modifier: Modifier = Modifier,
) {
    val sections = SettingsSection.entries.filter { it != SettingsSection.Team || nativeFeaturesAvailable }
    val focusManager = LocalFocusManager.current
    val scrollState = rememberScrollState()
    NovumTabScrollBinding(scrollState)
    val entrySection = remember { selectedSection }
    NovumInitialFocus(sectionFocusers.getValue(entrySection))

    Column(
        modifier.fillMaxHeight(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier.fillMaxWidth().height(64.dp).padding(start = 16.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            Text(
                stringResource(R.string.top_nav_settings),
                style = NovumType.Section,
                color = NovumPalette.Paper,
            )
        }
        Column(
            // Each category has an explicit requester. A focusRestorer here
            // would replace a requested category with the last focused one
            // whenever focus returns from the right pane.
            Modifier.weight(1f).fillMaxWidth().verticalScroll(scrollState).focusGroup(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            sections.forEach { section ->
                ListItem(
                    selected = selectedSection == section,
                    onClick = {
                        if (!runCatching { contentFocus.requestFocus() }.getOrDefault(false)) {
                            focusManager.moveFocus(FocusDirection.Right)
                        }
                    },
                    headlineContent = {
                        Text(
                            stringResource(section.labelRes),
                            style = NovumType.BodyStrong,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    },
                    trailingContent = {
                        Icon(section.icon(), contentDescription = null, modifier = Modifier.size(20.dp))
                    },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
                        .focusRequester(sectionFocusers.getValue(section))
                        .focusProperties { right = contentFocus }
                        .onFocusChanged { if (it.isFocused) onSectionFocused(section) },
                    shape = ListItemDefaults.shape(shape = NovumShapes.Card),
                    scale = ListItemDefaults.scale(focusedScale = 1f),
                    colors = ListItemDefaults.colors(
                        containerColor = NovumPalette.InkElevated,
                        contentColor = NovumPalette.Paper,
                        selectedContainerColor = NovumPalette.SurfaceHigh,
                        selectedContentColor = NovumPalette.Paper,
                        focusedContainerColor = NovumPalette.Paper,
                        focusedContentColor = NovumPalette.Ink,
                        pressedContainerColor = NovumPalette.PaperPressed,
                        pressedContentColor = NovumPalette.Ink,
                    ),
                )
            }
        }
    }
}

internal fun SettingsSection.icon(): ImageVector = when (this) {
    SettingsSection.Account -> NovumIcons.Person
    SettingsSection.Appearance -> NovumIcons.Home
    SettingsSection.Playback -> NovumIcons.Play
    SettingsSection.Subtitle -> NovumIcons.Subtitle
    SettingsSection.Network -> NovumIcons.Speed
    SettingsSection.Team -> NovumIcons.WatchParty
    SettingsSection.About -> NovumIcons.Info
}

internal fun SettingsSection.descriptionRes(): Int = when (this) {
    SettingsSection.Account -> R.string.settings_category_account_description
    SettingsSection.Appearance -> R.string.settings_category_appearance_description
    SettingsSection.Playback -> R.string.settings_category_playback_description
    SettingsSection.Subtitle -> R.string.settings_category_subtitle_description
    SettingsSection.Network -> R.string.settings_category_network_description
    SettingsSection.Team -> R.string.settings_category_team_description
    SettingsSection.About -> R.string.settings_category_about_description
}
