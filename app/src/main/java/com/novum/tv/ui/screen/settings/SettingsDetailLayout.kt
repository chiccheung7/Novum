package com.novum.tv.ui.screen.settings

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** The selected sidebar item is the page heading. Keep both columns top-aligned. */
@Composable
internal fun SettingsDetailLayout(content: @Composable (Modifier) -> Unit) {
    content(Modifier.fillMaxSize().padding(start = 4.dp, end = 8.dp))
}
