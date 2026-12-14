package com.novum.tv.ui.screen.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.Text
import com.novum.tv.core.designsystem.R
import com.novum.tv.core.error.NovumError
import com.novum.tv.core.result.NovumResult
import com.novum.tv.data.repository.UhdFeaturesRepository
import com.novum.tv.data.repository.UhdLibrarySettings
import com.novum.tv.ui.common.userMessage
import com.novum.tv.ui.component.NovumButton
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
            val byId = source.collections.associateBy { it.id }
            val visible = state.selected.mapNotNull(byId::get)
            val ordered = visible + source.collections.filterNot { it.id in state.selected }
            ordered.forEachIndexed { index, collection ->
                key(collection.id) {
                    CollectionOrderRow(
                        name = collection.name,
                        index = index,
                        visibleCount = visible.size,
                        enabled = !state.loading,
                        onPosition = { viewModel.setPosition(collection.id, it) },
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

@Composable
private fun CollectionOrderRow(
    name: String,
    index: Int,
    visibleCount: Int,
    enabled: Boolean,
    onPosition: (Int?) -> Unit,
) {
    val visible = index < visibleCount
    val canMoveUp = enabled && visible && index > 0
    val canMoveDown = enabled && index < visibleCount - 1
    val up = remember { FocusRequester() }
    val down = remember { FocusRequester() }
    val toggle = remember { FocusRequester() }
    val reveal = remember { BringIntoViewRequester() }
    // The parent keys this row by collection ID. Re-focus the same control after the move,
    // switching direction at an endpoint where the pressed button has become disabled.
    var pendingFocus by remember { mutableStateOf<FocusRequester?>(null) }
    LaunchedEffect(pendingFocus, index) {
        val target = pendingFocus ?: return@LaunchedEffect
        withFrameNanos { }
        if (enabled && target.requestFocus()) reveal.bringIntoView()
        pendingFocus = null
    }

    BoxWithConstraints(
        Modifier.fillMaxWidth().bringIntoViewRequester(reveal).padding(horizontal = 20.dp, vertical = 8.dp),
    ) {
        val stacked = maxWidth < 390.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
        val title: @Composable (Modifier) -> Unit = { modifier ->
            Text(
                name, modifier = modifier, style = NovumType.Body,
                color = if (visible) NovumPalette.Paper else NovumPalette.PaperMuted,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (stacked) title(Modifier.fillMaxWidth())
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
            ) {
                if (!stacked) title(Modifier.weight(1f))
                val moveSize = if (stacked) Modifier.weight(1f) else Modifier.widthIn(min = 76.dp)
                val toggleSize = if (stacked) Modifier.weight(1.3f) else Modifier.widthIn(min = 100.dp)
                CollectionButton(
                    name, stringResource(R.string.uhd_library_move_up), canMoveUp, up, moveSize,
                ) {
                    pendingFocus = if (index == 1) down else up
                    onPosition(index - 1)
                }
                CollectionButton(
                    name, stringResource(R.string.uhd_library_move_down), canMoveDown, down, moveSize,
                    left = up.takeIf { canMoveUp },
                ) {
                    pendingFocus = if (index == visibleCount - 2) up else down
                    onPosition(index + 1)
                }
                CollectionButton(
                    name, stringResource(if (visible) R.string.uhd_library_visible else R.string.uhd_library_hidden),
                    enabled, toggle, toggleSize, left = down.takeIf { canMoveDown } ?: up.takeIf { canMoveUp }, checked = visible,
                ) {
                    pendingFocus = toggle
                    onPosition(if (visible) null else visibleCount)
                }
            }
        }
    }
}

@Composable
private fun CollectionButton(
    name: String,
    text: String,
    enabled: Boolean,
    requester: FocusRequester,
    modifier: Modifier,
    left: FocusRequester? = null,
    checked: Boolean? = null,
    onClick: () -> Unit,
) {
    val description = if (checked == null) stringResource(R.string.uhd_library_move_label, text, name) else name
    NovumButton(
        idle = if (checked == true) NovumPalette.RowSelected else NovumPalette.Glass,
        onClick = onClick,
        enabled = enabled,
        centerContent = true,
        modifier = modifier.width(IntrinsicSize.Max)
            .focusRequester(requester).rememberSettingFocus(enabled).focusProperties { canFocus = enabled }
            // The settings pane handles Left to return to the sidebar. Consume it within this
            // group first so the remote can reach all available actions on the same row.
            .onKeyEvent { event ->
                left != null && event.key == Key.DirectionLeft && event.type == KeyEventType.KeyDown && left.requestFocus()
            }
            .semantics {
                contentDescription = description
                if (checked != null) {
                    role = Role.Switch
                    toggleableState = if (checked) ToggleableState.On else ToggleableState.Off
                    stateDescription = text
                }
            },
        scale = ButtonDefaults.scale(focusedScale = 1f, pressedScale = 1f),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Text(text, style = NovumType.ButtonLg)
    }
}
