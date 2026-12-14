package com.novum.tv.ui.screen.calendar

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Icon
import androidx.tv.material3.ListItem
import androidx.tv.material3.ListItemDefaults
import androidx.tv.material3.Text
import com.novum.tv.core.designsystem.R
import com.novum.tv.core.state.UiState
import com.novum.tv.data.repository.UhdCalendar
import com.novum.tv.ui.component.NovumButton
import com.novum.tv.ui.component.NovumContentScaffold
import com.novum.tv.ui.component.NovumInitialFocus
import com.novum.tv.ui.component.NovumSkeletonPosterGrid
import com.novum.tv.ui.component.NovumStateView
import com.novum.tv.ui.component.PosterGrid
import com.novum.tv.ui.icon.NovumIcons
import com.novum.tv.ui.theme.NovumDimens
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumShapes
import com.novum.tv.ui.theme.NovumType

/** Weekdays form a vertical list, leaving the horizontal navigation to the root tabs. */
@Composable
fun CalendarScreen(
    onOpenDetail: (String) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: CalendarViewModel = hiltViewModel(),
) {
    val selected by viewModel.selected.collectAsStateWithLifecycle()
    val state by viewModel.state.collectAsStateWithLifecycle()
    CalendarContent(
        selected = selected,
        state = state,
        available = viewModel.available,
        onSelectDay = viewModel::select,
        onRetry = viewModel::reload,
        onOpenDetail = onOpenDetail,
        onBack = onBack,
        modifier = modifier,
    )
}

@Composable
internal fun CalendarContent(
    selected: Int,
    state: UiState<UhdCalendar>,
    available: Boolean,
    onSelectDay: (Int) -> Unit,
    onRetry: () -> Unit,
    onOpenDetail: (String) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val days = listOf(
        stringResource(R.string.calendar_monday), stringResource(R.string.calendar_tuesday),
        stringResource(R.string.calendar_wednesday), stringResource(R.string.calendar_thursday),
        stringResource(R.string.calendar_friday), stringResource(R.string.calendar_saturday),
        stringResource(R.string.calendar_sunday),
    )
    val dayFocus = remember { List(7) { FocusRequester() } }
    // Keep the entry requester stable and attach it to the selected row. Loading
    // cannot steal focus, and returning from the root tab enters the current day.
    val entryFocus = remember { FocusRequester() }
    NovumContentScaffold(modifier, contentHorizontalPadding = 0.dp, bottomPadding = 0.dp) {
        if (!available) {
            Column(Modifier.padding(horizontal = NovumDimens.SafeHorizontal), verticalArrangement = Arrangement.spacedBy(20.dp)) {
                Text(stringResource(R.string.calendar_native_required), style = NovumType.Body, color = NovumPalette.PaperMuted)
                NovumButton(onClick = onBack) { Text(stringResource(R.string.calendar_back)) }
            }
        } else {
            NovumInitialFocus(entryFocus)
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val fontScale = LocalDensity.current.fontScale
                val sidebarWidth = if (maxWidth < 700.dp) 116.dp else 140.dp
                Row(Modifier.fillMaxSize()) {
                    Column(
                        Modifier.padding(start = NovumDimens.SafeHorizontal, end = 12.dp)
                            .width(sidebarWidth).fillMaxHeight()
                            .verticalScroll(rememberScrollState()).focusGroup()
                            .padding(bottom = NovumDimens.SafeVertical)
                            .testTag("calendar-weekdays"),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        days.forEachIndexed { index, label ->
                            val isSelected = selected == index + 1
                            ListItem(
                                selected = isSelected,
                                onClick = { onSelectDay(index + 1) },
                                modifier = Modifier.fillMaxWidth()
                                    .heightIn(min = if (fontScale > 1.3f) 48.dp else 44.dp)
                                    .focusRequester(dayFocus[index])
                                    .then(if (isSelected) Modifier.focusRequester(entryFocus) else Modifier)
                                    .testTag("calendar-day-${index + 1}"),
                                headlineContent = { Text(label, style = NovumType.BodyStrong, maxLines = 1) },
                                trailingContent = if (isSelected) ({ Icon(NovumIcons.CheckFilled, null, Modifier.size(18.dp)) }) else null,
                                shape = ListItemDefaults.shape(NovumShapes.Card),
                                scale = ListItemDefaults.scale(focusedScale = 1f),
                                colors = ListItemDefaults.colors(
                                    containerColor = Color.Transparent, contentColor = NovumPalette.PaperMuted,
                                    focusedContainerColor = NovumPalette.Paper, focusedContentColor = NovumPalette.Ink,
                                    pressedContainerColor = NovumPalette.PaperPressed, pressedContentColor = NovumPalette.Ink,
                                    selectedContainerColor = NovumPalette.RowSelected, selectedContentColor = NovumPalette.Paper,
                                ),
                            )
                        }
                    }
                    Box(
                        Modifier.weight(1f).fillMaxHeight()
                            .focusProperties {
                                onExit = {
                                    if (requestedFocusDirection == FocusDirection.Left) {
                                        dayFocus[selected.coerceIn(1, 7) - 1].requestFocus()
                                    }
                                }
                            }.focusGroup(),
                    ) {
                        when (val current = state) {
                            UiState.Loading -> NovumSkeletonPosterGrid(rows = 2, contentHorizontalPadding = 24.dp)
                            is UiState.Success -> if (current.data.entries.isEmpty()) {
                                CalendarEmptyState()
                            } else {
                                PosterGrid(
                                    items = current.data.entries.map { it.media },
                                    onOpenDetail = onOpenDetail,
                                    onLoadMore = {},
                                    modifier = Modifier.fillMaxSize(),
                                    focusOnEnter = false,
                                    onBack = onBack,
                                    contentHorizontalPadding = 24.dp,
                                )
                            }
                            is UiState.Empty -> CalendarEmptyState()
                            is UiState.Error -> NovumStateView(state, onRetry, onReturn = onBack)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CalendarEmptyState() {
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Text(stringResource(R.string.calendar_empty), style = NovumType.Body, color = NovumPalette.PaperMuted)
    }
}
