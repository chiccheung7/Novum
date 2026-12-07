package com.novum.tv.ui.screen.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.tv.material3.Text
import com.novum.tv.core.designsystem.R
import com.novum.tv.core.error.NovumError
import com.novum.tv.core.result.NovumResult
import com.novum.tv.data.repository.uhd.UhdSpeedTestProgress
import com.novum.tv.data.repository.uhd.UhdSpeedTestRepository
import com.novum.tv.data.repository.uhd.UhdSpeedTestResult
import com.novum.tv.ui.common.userMessage
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumType
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal data class UhdSpeedTestState(
    val running: Boolean = false, val progress: UhdSpeedTestProgress? = null,
    val result: UhdSpeedTestResult? = null, val error: NovumError? = null,
)

@HiltViewModel
class UhdSpeedTestViewModel @Inject constructor(private val repository: UhdSpeedTestRepository) : ViewModel() {
    private val mutable = MutableStateFlow(UhdSpeedTestState(result = repository.latest()))
    internal val state = mutable.asStateFlow()
    private var job: Job? = null
    private val generation = AtomicInteger()

    fun toggle() {
        if (mutable.value.running) { cancel(); return }
        val request = generation.incrementAndGet()
        mutable.value = UhdSpeedTestState(running = true)
        job = viewModelScope.launch {
            try {
                when (val measured = repository.measure { progress ->
                    viewModelScope.launch {
                        if (generation.get() == request) mutable.value = mutable.value.copy(progress = progress)
                    }
                }) {
                    is NovumResult.Success -> if (generation.get() == request) mutable.value = UhdSpeedTestState(result = measured.value)
                    is NovumResult.Failure -> if (generation.get() == request) mutable.value = UhdSpeedTestState(error = measured.error)
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            finally { if (generation.get() == request) mutable.value = mutable.value.copy(running = false, progress = null) }
        }
    }

    fun cancel() {
        generation.incrementAndGet()
        job?.cancel()
        job = null
        mutable.value = mutable.value.copy(running = false, progress = null)
    }
}

@Composable
internal fun UhdSpeedTestSettings(viewModel: UhdSpeedTestViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(viewModel, lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) viewModel.cancel() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); viewModel.cancel() }
    }
    UhdSpeedTestContent(state, viewModel::toggle)
}

@Composable
internal fun UhdSpeedTestContent(state: UhdSpeedTestState, onToggle: () -> Unit) {
    val progress = state.progress
    val sample = progress?.sample
    val result = state.result
    val summary = when {
        state.running && progress?.reporting == true -> stringResource(R.string.uhd_speed_reporting)
        state.running && sample != null -> stringResource(R.string.uhd_speed_progress,
            sample.downloadedBytes / (1024 * 1024), rate(sample.averageMbps))
        state.running -> stringResource(R.string.uhd_speed_preparing)
        result != null -> stringResource(R.string.uhd_speed_result, rate(result.measurement.averageMbps), rate(result.measurement.peakMbps))
        else -> stringResource(R.string.uhd_speed_start)
    }
    Column(Modifier.fillMaxWidth()) {
        SettingRow(label = stringResource(if (state.running) R.string.uhd_speed_cancel else R.string.uhd_speed_title),
            value = summary, onAction = onToggle)
        Text(
            text = when {
                state.error != null -> state.error.userMessage()
                result != null -> listOfNotNull(result.lineName.takeIf { it.isNotBlank() },
                    result.location.takeIf { it.isNotBlank() },
                    if (!result.reportSubmitted) stringResource(R.string.uhd_speed_report_failed) else null).joinToString(" · ")
                else -> stringResource(R.string.uhd_speed_hint)
            },
            style = NovumType.Caption, color = NovumPalette.Paper,
            modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 12.dp),
        )
    }
}

private fun rate(value: Double): String = String.format(Locale.ROOT, "%.1f", value)
