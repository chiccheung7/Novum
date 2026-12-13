package com.novum.tv.ui.screen.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumType

/** JetStream profile detail: a page title above its own scrollable preference list. */
@Composable
internal fun SettingsDetailLayout(
    section: SettingsSection,
    content: @Composable (Modifier) -> Unit,
) {
    Column(Modifier.fillMaxSize().padding(start = 4.dp, end = 8.dp)) {
        Column(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(stringResource(section.labelRes), style = NovumType.Title, color = NovumPalette.Paper)
            Text(stringResource(section.descriptionRes()), style = NovumType.Caption, color = NovumPalette.PaperMuted)
        }
        content(Modifier.weight(1f).fillMaxWidth())
    }
}
