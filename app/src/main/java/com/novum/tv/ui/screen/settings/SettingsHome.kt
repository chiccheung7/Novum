package com.novum.tv.ui.screen.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.novum.tv.core.designsystem.R
import com.novum.tv.core.state.UiState
import com.novum.tv.data.settings.AppSettings
import com.novum.tv.ui.component.NovumOptionListDialog
import com.novum.tv.ui.component.NovumSwitchRow

/** Home recommendations keep the selected library id even when its display name changes. */
@Composable
internal fun HomeRecommendationSettings(settings: AppSettings, viewModel: SettingsViewModel) {
    val sources by viewModel.homeHeroSources.collectAsStateWithLifecycle()
    var pickerOpen by remember { mutableStateOf(false) }
    LaunchedEffect(viewModel) { viewModel.loadHomeHeroSources() }

    val libraries = (sources as? UiState.Success)?.data.orEmpty()
    val sourceId = viewModel.homeHeroSourceId(settings)
    val defaultLabel = stringResource(R.string.settings_home_source_default)
    val sourceLabel = when {
        sourceId.isEmpty() -> defaultLabel
        sources is UiState.Loading -> stringResource(R.string.settings_home_sources_loading)
        else -> libraries.firstOrNull { it.id == sourceId }?.name
            ?: stringResource(R.string.settings_home_source_unavailable)
    }
    SettingRow(
        label = stringResource(R.string.settings_home_source),
        value = sourceLabel,
        onAction = { pickerOpen = true },
    )
    NovumSwitchRow(
        text = stringResource(R.string.settings_home_include_watched),
        checked = settings.homeHeroIncludeWatched,
        onCheckedChange = viewModel::setHomeHeroIncludeWatched,
    )
    if (sources is UiState.Error) {
        SettingRow(
            label = stringResource(R.string.settings_home_sources_failed),
            value = stringResource(R.string.state_retry),
            onAction = { viewModel.loadHomeHeroSources(retry = true) },
        )
    }
    if (pickerOpen) {
        val defaultLibrary = libraries.firstOrNull { it.name.contains(defaultLabel) }
        val choices = libraries.filterNot { it.id == defaultLibrary?.id }
        val ids = listOf(defaultLibrary?.id ?: "") + choices.map { it.id }
        NovumOptionListDialog(
            title = stringResource(R.string.settings_home_source),
            options = listOf(defaultLabel) + choices.map { it.name },
            selectedIndex = if (sourceId.isEmpty()) 0 else ids.indexOf(sourceId).takeIf { it >= 0 },
            onSelect = { index ->
                viewModel.setHomeHeroSource(ids[index])
                pickerOpen = false
            },
            onDismiss = { pickerOpen = false },
        )
    }
}
