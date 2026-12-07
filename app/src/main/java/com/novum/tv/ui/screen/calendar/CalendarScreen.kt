package com.novum.tv.ui.screen.calendar

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.focusGroup
import androidx.compose.runtime.*
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Text
import com.novum.tv.core.designsystem.R
import com.novum.tv.core.state.UiState
import com.novum.tv.ui.component.*
import com.novum.tv.ui.theme.*

/** A separate calendar page; dates and estimates are server schedules, never availability promises. */
@Composable
fun CalendarScreen(
    onOpenDetail: (String) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: CalendarViewModel = hiltViewModel(),
) {
    val selected by viewModel.selected.collectAsStateWithLifecycle()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val firstDayFocus = remember { FocusRequester() }
    NovumContentScaffold(modifier, contentHorizontalPadding = 0.dp, bottomPadding = 0.dp) {
        Column(Modifier.fillMaxSize()) {
            Text(stringResource(R.string.calendar_title), style = NovumType.Title, color = NovumPalette.Paper,
                modifier = Modifier.padding(horizontal = NovumDimens.SafeHorizontal))
            if (!viewModel.available) {
                Text(stringResource(R.string.calendar_native_required), style = NovumType.Body,
                    color = NovumPalette.PaperMuted, modifier = Modifier.padding(NovumDimens.SafeHorizontal))
                NovumButton(onClick = onBack) { Text(stringResource(R.string.calendar_back)) }
            } else {
                val counts = (state as? UiState.Success)?.data?.counts.orEmpty()
                // Keep the initial TV focus on the same tab row while the calendar
                // request is loading, succeeds, or fails. This prevents the loading
                // placeholder from stealing focus when the grid is replaced.
                NovumInitialFocus(firstDayFocus, key = "calendar-day-tabs")
                Row(Modifier.fillMaxWidth().focusGroup().padding(horizontal = NovumDimens.SafeHorizontal, vertical = 18.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    listOf(stringResource(R.string.calendar_monday), stringResource(R.string.calendar_tuesday), stringResource(R.string.calendar_wednesday), stringResource(R.string.calendar_thursday), stringResource(R.string.calendar_friday), stringResource(R.string.calendar_saturday), stringResource(R.string.calendar_sunday)).forEachIndexed { index, label ->
                        NovumChip(
                            label = label + (counts[index + 1]?.let { " · $it" } ?: ""),
                            selected = selected == index + 1,
                            onClick = { viewModel.select(index + 1) },
                            modifier = Modifier.weight(1f),
                            focusRequester = firstDayFocus.takeIf { index == 0 },
                        )
                    }
                }
                when (val current = state) {
                    UiState.Loading -> NovumSkeletonPosterGrid(
                        modifier = Modifier.weight(1f),
                        rows = 2,
                    )
                    is UiState.Success -> {
                        if (current.data.entries.isEmpty()) Text(stringResource(R.string.calendar_empty), style = NovumType.Body,
                            color = NovumPalette.PaperMuted, modifier = Modifier.padding(NovumDimens.SafeHorizontal))
                        else PosterGrid(
                            items = current.data.entries.map { it.media },
                            onOpenDetail = onOpenDetail,
                            onLoadMore = {},
                            modifier = Modifier.weight(1f),
                            focusOnEnter = false,
                            onBack = onBack,
                        )
                    }
                    is UiState.Empty -> Text(stringResource(R.string.calendar_empty), style = NovumType.Body,
                        color = NovumPalette.PaperMuted, modifier = Modifier.padding(NovumDimens.SafeHorizontal))
                    is UiState.Error -> NovumStateView(state, viewModel::reload, onReturn = onBack)
                }
            }
        }
    }
}
