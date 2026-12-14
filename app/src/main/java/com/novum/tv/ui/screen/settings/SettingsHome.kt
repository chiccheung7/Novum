package com.novum.tv.ui.screen.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.novum.tv.core.designsystem.R
import com.novum.tv.core.state.UiState
import com.novum.tv.data.settings.AppSettings

/** Home recommendations keep the selected library id even when its display name changes. */
@Composable
internal fun HomeRecommendationSettings(settings: AppSettings, viewModel: SettingsViewModel) {
    val sources by viewModel.homeHeroSources.collectAsStateWithLifecycle()
    LaunchedEffect(viewModel) { viewModel.loadHomeHeroSources() }

    val libraries = (sources as? UiState.Success)?.data.orEmpty()
    val sourceId = viewModel.homeHeroSourceId(settings)
    val label = stringResource(R.string.settings_home_source)
    when {
        sources is UiState.Loading -> InfoRow(label, stringResource(R.string.settings_home_sources_loading))
        sources is UiState.Error -> SettingsRow(
            label = label,
            value = stringResource(R.string.settings_home_sources_retry),
            onAction = { viewModel.loadHomeHeroSources(retry = true) },
        )
        libraries.isEmpty() -> InfoRow(label, stringResource(
            if (sourceId.isBlank()) R.string.settings_home_sources_empty else R.string.settings_home_source_unavailable,
        ))
        else -> SettingsChoiceRow(
            label = label,
            options = libraries.map { it.name },
            // No saved ID follows the server's order. Opening settings never pins a library.
            selectedIndex = if (sourceId.isBlank()) 0 else libraries.indexOfFirst { it.id == sourceId },
            fallbackValue = stringResource(R.string.settings_home_source_unavailable),
            onSelect = { index -> viewModel.setHomeHeroSource(libraries[index].id) },
        )
    }
    SettingsSwitchRow(
        text = stringResource(R.string.settings_home_include_watched),
        checked = settings.homeHeroIncludeWatched,
        onCheckedChange = viewModel::setHomeHeroIncludeWatched,
    )
}
