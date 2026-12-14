package com.novum.tv.ui.screen.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Text
import com.novum.tv.core.designsystem.R
import com.novum.tv.core.error.NovumError
import com.novum.tv.core.result.NovumResult
import com.novum.tv.data.repository.UhdFeaturesRepository
import com.novum.tv.data.repository.UhdLibrarySettings
import com.novum.tv.ui.common.userMessage
import com.novum.tv.ui.component.NovumConfirmDialog
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumType
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class UhdLibraryUiState(
    val source: UhdLibrarySettings? = null, val selected: List<String> = emptyList(),
    val loading: Boolean = false, val error: NovumError? = null, val saved: Boolean = false,
    val collectionsChangeVersion: Long = 0L,
) {
    val changed: Boolean get() = source?.let { selected != it.displayedIds } == true
}

@HiltViewModel
class UhdLibraryViewModel @Inject constructor(private val repository: UhdFeaturesRepository) : ViewModel() {
    private val mutable = MutableStateFlow(UhdLibraryUiState())
    private var consumedCollectionsChangeVersion = 0L
    val state = mutable.asStateFlow()

    // The saved notice outlives a section composition. Claim notifications in the
    // ViewModel so a remounted section cannot replay an already handled save.
    internal fun consumeCollectionsChange(): Boolean {
        if (consumedCollectionsChangeVersion >= mutable.value.collectionsChangeVersion) return false
        consumedCollectionsChangeVersion++
        return true
    }

    fun load() {
        if (mutable.value.loading) return
        mutable.value = mutable.value.copy(loading = true, error = null, saved = false)
        viewModelScope.launch {
            mutable.value = when (val result = repository.librarySettings()) {
                is NovumResult.Success -> mutable.value.copy(
                    source = result.value, selected = result.value.displayedIds, loading = false,
                    error = null, saved = false,
                )
                is NovumResult.Failure -> mutable.value.copy(loading = false, error = result.error)
            }
        }
    }
    /** A null position hides this collection. Other choices are zero-based visible positions. */
    fun setPosition(id: String, position: Int?) {
        val state = mutable.value
        if (state.loading || state.source?.collections?.none { it.id == id } != false) return
        val ids = state.selected.toMutableList()
        ids.remove(id)
        if (position != null) {
            if (position !in 0..ids.size) return
            ids.add(position, id)
        }
        if (ids != state.selected) mutable.value = state.copy(selected = ids, saved = false)
    }

    fun save() {
        val state = mutable.value
        val source = state.source ?: return
        if (state.loading || !state.changed) return
        mutable.value = state.copy(loading = true, error = null, saved = false)
        viewModelScope.launch {
            mutable.value = when (val result = repository.saveLibrarySettings(source, state.selected)) {
                is NovumResult.Success -> mutable.value.copy(
                    source = result.value, selected = result.value.displayedIds, loading = false,
                    error = null, saved = true,
                    collectionsChangeVersion = mutable.value.collectionsChangeVersion + 1L,
                )
                is NovumResult.Failure -> mutable.value.copy(loading = false, error = result.error)
            }
        }
    }
}

@Composable
internal fun UhdCollectionSettings(
    viewModel: UhdLibraryViewModel = hiltViewModel(),
    onCollectionsChanged: () -> Unit = {},
) {
    var open by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val collectionsChanged by rememberUpdatedState(onCollectionsChanged)
    LaunchedEffect(viewModel, state.collectionsChangeVersion) {
        while (viewModel.consumeCollectionsChange()) collectionsChanged()
    }
    SettingsRow(
        label = stringResource(R.string.uhd_library_title),
        value = stringResource(if (open) R.string.uhd_library_collapse else R.string.uhd_library_sync_action),
        onAction = {
            open = !open
            if (open && state.source == null) viewModel.load()
        },
    )
    if (!open) return
    val footer = remember { BringIntoViewRequester() }
    val refresh = remember { FocusRequester() }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val source = state.source
        if (source != null) {
            val ordered = state.selected.mapNotNull { id -> source.collections.firstOrNull { it.id == id } } +
                source.collections.filterNot { it.id in state.selected }
            val hidden = stringResource(R.string.uhd_library_hidden)
            val positions = (1..state.selected.size).map { stringResource(R.string.uhd_library_position, it) }
            val visibleOptions = positions + hidden
            val hiddenOptions = positions + stringResource(R.string.uhd_library_position, positions.size + 1) + hidden
            ordered.forEach { collection ->
                key(collection.id) {
                    val index = state.selected.indexOf(collection.id)
                    // A hidden collection can also be placed after the last visible collection.
                    val choices = if (index < 0) hiddenOptions else visibleOptions
                    SettingsChoiceRow(
                        label = collection.name,
                        options = choices,
                        selectedIndex = if (index >= 0) index else choices.lastIndex,
                        onSelect = { position -> viewModel.setPosition(collection.id, position.takeUnless { it == choices.lastIndex }) },
                        enabled = !state.loading,
                    )
                }
            }
            if (state.changed && !state.loading) SettingsAction(
                text = stringResource(R.string.uhd_library_save),
                onAction = { confirm = true },
            )
        }
        SettingsAction(
            text = stringResource(if (state.changed) R.string.uhd_library_discard_refresh else R.string.uhd_library_refresh),
            onAction = viewModel::load,
            modifier = Modifier.focusRequester(refresh).revealFooterOnDown(footer),
        )
        Column(
            Modifier.fillMaxWidth().bringIntoViewRequester(footer).padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (state.loading) Text(stringResource(R.string.uhd_processing), style = NovumType.Body, color = NovumPalette.Paper)
            state.error?.let { Text(it.userMessage(), style = NovumType.Caption, color = NovumPalette.Danger) }
            if (state.saved) Text(stringResource(R.string.uhd_library_saved), style = NovumType.Caption, color = NovumPalette.Paper)
            if (source?.collections?.isEmpty() == true) {
                Text(stringResource(R.string.uhd_library_empty), style = NovumType.Body, color = NovumPalette.PaperMuted)
            }
        }
    }
    if (confirm) NovumConfirmDialog(
        title = stringResource(R.string.uhd_library_sync_title),
        message = stringResource(
            if (state.selected.isEmpty()) R.string.uhd_library_sync_empty_confirmation else R.string.uhd_library_sync_confirmation,
        ),
        confirmText = stringResource(R.string.uhd_save),
        cancelText = stringResource(R.string.uhd_cancel),
        onConfirm = {
            confirm = false
            refresh.requestFocus()
            viewModel.save()
        },
        onCancel = { confirm = false },
    )
}
