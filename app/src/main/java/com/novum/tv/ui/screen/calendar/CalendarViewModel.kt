package com.novum.tv.ui.screen.calendar

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.novum.tv.core.result.NovumResult
import com.novum.tv.core.state.UiState
import com.novum.tv.data.repository.UhdCalendar
import com.novum.tv.data.repository.UhdFeaturesRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal fun shanghaiToday(clock: Clock = Clock.systemUTC()): LocalDate =
    LocalDate.now(clock.withZone(ZoneId.of("Asia/Shanghai")))

@HiltViewModel
class CalendarViewModel @Inject constructor(
    private val repository: UhdFeaturesRepository,
    private val savedState: SavedStateHandle,
) : ViewModel() {
    val available: Boolean = repository.available
    val selected = savedState.getStateFlow("weekday", shanghaiToday().dayOfWeek.value)
    private val mutable = MutableStateFlow<UiState<UhdCalendar>>(UiState.Loading)
    val state = mutable.asStateFlow()
    private var job: Job? = null
    init { if (available) reload() }
    fun select(day: Int) {
        if (day !in 1..7 || selected.value == day) return
        savedState["weekday"] = day
        reload()
    }
    fun reload() {
        if (!available) return
        job?.cancel()
        val day = selected.value
        job = viewModelScope.launch {
            mutable.value = UiState.Loading
            val response = repository.calendar(day)
            currentCoroutineContext().ensureActive()
            mutable.value = when (response) {
                is NovumResult.Success -> UiState.Success(response.value)
                is NovumResult.Failure -> UiState.Error(response.error)
            }
        }
    }
}
