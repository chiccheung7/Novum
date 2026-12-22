package com.novum.tv.ui.screen.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.focusGroup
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ListItem
import androidx.tv.material3.Icon
import androidx.tv.material3.ListItemDefaults
import androidx.tv.material3.Text
import com.novum.tv.ui.component.NovumFocusScrollScope
import com.novum.tv.ui.component.NovumInitialFocus
import com.novum.tv.ui.component.novumListItemBorder
import com.novum.tv.ui.component.novumListItemColors
import com.novum.tv.ui.icon.NovumIcons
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
    val sections = SettingsSection.entries.filter {
        nativeFeaturesAvailable || (it != SettingsSection.Team && it != SettingsSection.Network)
    }
    val focusManager = LocalFocusManager.current
    val scrollState = rememberScrollState()
    // This pane scrolls independently below the persistent navigation row.
    // Binding its offset to the browse header would move the tabs with the sidebar.
    val entrySection = remember { selectedSection }
    NovumInitialFocus(sectionFocusers.getValue(entrySection))

    NovumFocusScrollScope(focusMargin = 8.dp, deadZone = 0.dp) {
        Column(
            modifier.fillMaxHeight().verticalScroll(scrollState).padding(vertical = 8.dp).focusGroup(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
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
                        // Keep the label and icon in one centered row. The TV ListItem
                        // slots use different baseline containers, which leaves the
                        // trailing icon visibly high or low on some font scales.
                        Row(
                            modifier = Modifier.fillMaxWidth().height(60.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                stringResource(section.labelRes),
                                style = NovumType.BodyStrong,
                                modifier = Modifier.weight(1f),
                            )
                            Icon(
                                section.icon(),
                                contentDescription = null,
                                modifier = Modifier
                                    .size(20.dp)
                                    .testTag("settings-section-icon-${section.name}"),
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 60.dp)
                        .focusRequester(sectionFocusers.getValue(section))
                        .focusProperties { right = contentFocus }
                        .onFocusChanged { if (it.isFocused) onSectionFocused(section) },
                    shape = ListItemDefaults.shape(shape = NovumShapes.Card),
                    scale = ListItemDefaults.scale(focusedScale = 1f),
                    colors = novumListItemColors(),
                    border = novumListItemBorder(),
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
