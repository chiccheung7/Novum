package com.novum.tv.ui.screen.settings

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.tv.material3.Text
import com.novum.tv.core.designsystem.R
import com.novum.tv.core.error.NovumError
import com.novum.tv.core.result.NovumResult
import com.novum.tv.data.remote.uhd.UhdSpeedTestClient
import com.novum.tv.data.remote.uhd.UhdSpeedTransferException
import com.novum.tv.data.repository.uhd.UhdSpeedTestPhase
import com.novum.tv.data.repository.uhd.UhdSpeedTestProgress
import com.novum.tv.data.repository.uhd.UhdSpeedTestRepository
import com.novum.tv.data.repository.uhd.UhdSpeedTestResult
import com.novum.tv.ui.LinePickerState
import com.novum.tv.ui.LinePickerViewModel
import com.novum.tv.ui.common.userMessage
import com.novum.tv.ui.component.LineOption
import com.novum.tv.ui.component.NovumLinePickerDialog
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumType
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal data class UhdSpeedTestState(
    val running: Boolean = false, val progress: UhdSpeedTestProgress? = null,
    val result: UhdSpeedTestResult? = null, val error: NovumError? = null,
    val selectedSizeMiB: Int = UhdSpeedTestClient.SIZE_MIB,
    val cancelled: Boolean = false,
    val testLine: LineOption? = null,
) {
    fun withLine(line: LineOption?): UhdSpeedTestState = when {
        running || line?.cleartextNeedsConfirmation == true -> this
        testLine?.baseUrl == line?.baseUrl -> copy(testLine = line)
        else -> UhdSpeedTestState(selectedSizeMiB = selectedSizeMiB, testLine = line)
    }
}

@HiltViewModel
class UhdSpeedTestViewModel @Inject constructor(private val repository: UhdSpeedTestRepository) : ViewModel() {
    private var playbackLineUrl: String? = null
    private val restored = repository.latestForRoute(null)
    private val mutable = MutableStateFlow(UhdSpeedTestState(
        result = restored, selectedSizeMiB = restored?.sizeMiB ?: UhdSpeedTestClient.SIZE_MIB,
    ))
    internal val state = mutable.asStateFlow()
    private var job: Job? = null
    private val generation = AtomicInteger()

    internal fun onPlaybackLineChanged(url: String?) {
        if (playbackLineUrl == url) return
        playbackLineUrl = url
        mutable.update { current ->
            if (current.running || current.testLine != null) current
            else {
                val cached = repository.latestForRoute(url)
                UhdSpeedTestState(result = cached, selectedSizeMiB = cached?.sizeMiB ?: current.selectedSizeMiB)
            }
        }
    }

    internal fun selectLine(line: LineOption?) = mutable.update { it.withLine(line) }

    fun selectSize(sizeMiB: Int) {
        if (sizeMiB !in UhdSpeedTestClient.SUPPORTED_SIZES_MIB) return
        mutable.update { current ->
            if (current.running || current.selectedSizeMiB == sizeMiB) current
            else UhdSpeedTestState(selectedSizeMiB = sizeMiB, testLine = current.testLine)
        }
    }

    fun toggle() {
        if (mutable.value.running) { cancel(); return }
        val sizeMiB = mutable.value.selectedSizeMiB
        val line = mutable.value.testLine
        val request = generation.incrementAndGet()
        mutable.value = UhdSpeedTestState(running = true, selectedSizeMiB = sizeMiB, testLine = line)
        job = viewModelScope.launch {
            try {
                when (val measured = repository.measure(sizeMiB, testLineUrl = line?.baseUrl) { progress ->
                    // Samples arrive on OkHttp's worker. Update atomically so a queued
                    // sample cannot restore the running state after cancel or completion.
                    mutable.update { current ->
                        if (generation.get() == request && current.running) current.copy(progress = progress)
                        else current
                    }
                }) {
                    is NovumResult.Success -> mutable.update { current ->
                        if (generation.get() == request && current.running)
                            current.copy(running = false, progress = null, result = measured.value)
                        else current
                    }
                    is NovumResult.Failure -> mutable.update { current ->
                        if (generation.get() == request && current.running)
                            current.copy(running = false, progress = null, error = measured.error)
                        else current
                    }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            finally {
                if (generation.get() == request) {
                    mutable.update { it.copy(running = false, progress = null) }
                    job = null
                }
            }
        }
    }

    fun cancel() {
        if (!mutable.value.running) return
        val completed = if (mutable.value.progress?.reporting == true) repository.latest() else null
        generation.incrementAndGet()
        job?.cancel()
        job = null
        mutable.update { it.copy(running = false, progress = null, result = completed, cancelled = completed == null) }
    }
}

@Composable
internal fun UhdSpeedTestSettings(
    viewModel: UhdSpeedTestViewModel = hiltViewModel(),
    linePicker: LinePickerViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val pickerState by linePicker.pickerState.collectAsStateWithLifecycle()
    val playbackLine by linePicker.pinned.collectAsStateWithLifecycle()
    LaunchedEffect(playbackLine.url) { viewModel.onPlaybackLineChanged(playbackLine.url.ifBlank { null }) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(viewModel, lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) viewModel.cancel() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); viewModel.cancel() }
    }
    UhdSpeedTestContent(
        state, viewModel::toggle, viewModel::selectSize,
        pickerState = pickerState,
        playbackLineName = playbackLine.displayLabel,
        onLoadLines = linePicker::ensureLoaded,
        onSelectLine = viewModel::selectLine,
    )
}

@Composable
internal fun UhdSpeedTestContent(
    state: UhdSpeedTestState,
    onToggle: () -> Unit,
    onSelectSize: (Int) -> Unit = {},
    pickerState: LinePickerState = LinePickerState(),
    playbackLineName: String = "",
    onLoadLines: () -> Unit = {},
    onSelectLine: (LineOption?) -> Unit = {},
) {
    val footer = remember { BringIntoViewRequester() }
    val sizes = UhdSpeedTestClient.SUPPORTED_SIZES_MIB
    var linePickerOpen by remember(state.running) { mutableStateOf(false) }
    val follow = stringResource(R.string.uhd_speed_follow_playback)
    if (linePickerOpen) {
        // Only the playback picker can grant permission for a new cleartext origin.
        NovumLinePickerDialog(
            lines = pickerState.lines?.filterNot { it.cleartextNeedsConfirmation },
            pinnedUrl = state.testLine?.baseUrl,
            followLabel = follow,
            onSelectLine = { option -> linePickerOpen = false; onSelectLine(option) },
            loading = pickerState.lines == null && !pickerState.failed,
            failed = pickerState.failed,
            onRetry = onLoadLines,
            onDismiss = { linePickerOpen = false },
        )
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SettingsRow(
            label = stringResource(R.string.uhd_speed_line),
            value = state.testLine?.displayName?.takeIf { it.isNotBlank() }
                ?: state.progress?.lineName?.takeIf { it.isNotBlank() }
                ?: state.result?.lineName?.takeIf { it.isNotBlank() }
                ?: playbackLineName.ifBlank { follow },
            onAction = { onLoadLines(); linePickerOpen = true },
            enabled = !state.running,
            opensList = true,
            modifier = Modifier.testTag("uhd-speed-line"),
        )
        SettingsChoiceRow(
            label = stringResource(R.string.uhd_speed_size),
            options = sizes.map { stringResource(R.string.uhd_speed_size_value, it) },
            selectedIndex = sizes.indexOf(state.selectedSizeMiB),
            onSelect = { onSelectSize(sizes[it]) },
            enabled = !state.running,
            modifier = Modifier.testTag("uhd-speed-size"),
        )
        // Keep one button mounted while the test starts, stops or finishes.
        SettingsRow(
            label = stringResource(R.string.settings_speed_test),
            value = stringResource(when {
                state.running -> R.string.uhd_speed_cancel
                state.result != null || state.error != null || state.cancelled -> R.string.uhd_speed_retest
                else -> R.string.uhd_speed_start
            }),
            onAction = onToggle,
            modifier = Modifier.testTag("uhd-speed-action").revealFooterOnDown(footer),
        )
        SpeedTestReadings(state, footer)
    }
}

@Composable
private fun SpeedTestReadings(state: UhdSpeedTestState, footer: BringIntoViewRequester) {
    val sample = state.progress?.sample
    val result = state.result
    val measuredSize = if (state.running) state.progress?.sizeMiB ?: state.selectedSizeMiB
        else result?.sizeMiB ?: state.selectedSizeMiB
    val averaged = state.progress?.reporting == true || (!state.running && result != null)
    val speed = when {
        !state.running -> result?.measurement?.averageMbps
        averaged -> sample?.averageMbps
        else -> sample?.instantMbps
    }
    val peak = if (state.running) sample?.peakMbps else result?.measurement?.peakMbps
    val downloaded = if (state.running) sample?.downloadedBytes ?: 0L else result?.measurement?.downloadedBytes ?: 0L
    val totalBytes = UhdSpeedTestClient.totalBytes(measuredSize)
    val fraction = (downloaded.toDouble() / totalBytes).toFloat().coerceIn(0f, 1f)
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        speedStatus(state)?.let { status ->
            Text(status, style = NovumType.BodyStrong,
                color = if (state.error != null) NovumPalette.Danger else NovumPalette.Paper,
                modifier = Modifier.testTag("uhd-speed-status"))
        }
        if (!state.running && result == null) {
            Text(stringResource(R.string.uhd_speed_hint, state.selectedSizeMiB),
                modifier = Modifier.bringIntoViewRequester(footer),
                style = NovumType.Caption, color = NovumPalette.PaperMuted)
            return@Column
        }

        SpeedGauge(speed, peak, averaged = averaged,
            modifier = Modifier.align(Alignment.CenterHorizontally))
        SpeedStatistics(peak)
        Canvas(Modifier.fillMaxWidth().height(5.dp).testTag("uhd-speed-progress")
            .semantics { progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f) }) {
            drawLine(NovumPalette.SurfaceHigh, Offset(0f, size.height / 2),
                Offset(size.width, size.height / 2), size.height, StrokeCap.Round)
            if (fraction > 0f) drawLine(NovumPalette.Paper, Offset(0f, size.height / 2),
                Offset(size.width * fraction, size.height / 2), size.height, StrokeCap.Round)
        }
        Text(stringResource(R.string.uhd_speed_hint, state.selectedSizeMiB),
            modifier = Modifier.bringIntoViewRequester(footer),
            style = NovumType.Caption, color = NovumPalette.PaperMuted)
    }
}

@Composable
private fun speedStatus(state: UhdSpeedTestState): String? = when {
    state.running -> stringResource(when (state.progress?.phase ?: UhdSpeedTestPhase.Route) {
        UhdSpeedTestPhase.Route -> R.string.uhd_speed_selecting_line
        UhdSpeedTestPhase.Resolve -> R.string.uhd_speed_preparing
        UhdSpeedTestPhase.Session -> R.string.uhd_speed_preparing_test
        UhdSpeedTestPhase.Download -> R.string.uhd_speed_downloading
        UhdSpeedTestPhase.Report -> R.string.uhd_speed_reporting
    })
    state.error != null -> speedError(state.error)
    state.result != null && !state.result.reportSubmitted -> stringResource(R.string.uhd_speed_report_failed)
    state.cancelled -> stringResource(R.string.uhd_speed_cancelled)
    else -> null
}

@Composable
private fun speedError(error: NovumError): String {
    // The speed repository supplies local, actionable server messages including the 429 cooldown.
    if (error is NovumError.Server && !error.message.isNullOrBlank()) return error.message.orEmpty()
    val transfer = (error as? NovumError.Network)?.cause as? UhdSpeedTransferException
    return when (transfer?.reason) {
        UhdSpeedTransferException.Reason.Timeout -> stringResource(R.string.uhd_speed_timeout)
        UhdSpeedTransferException.Reason.Compressed -> stringResource(R.string.uhd_speed_compressed)
        UhdSpeedTransferException.Reason.UnexpectedSize -> stringResource(R.string.uhd_speed_unexpected_size)
        else -> error.userMessage()
    }
}

@Composable
private fun SpeedGauge(speed: Double?, peak: Double?, averaged: Boolean, modifier: Modifier = Modifier) {
    val number = speed?.let(::rate) ?: "—"
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(modifier.widthIn(max = 260.dp).fillMaxWidth()) {
        val numberStyle = when {
            fontScale > 1.4f && number.length >= 7 -> NovumType.Section
            fontScale > 1.4f || maxWidth < 400.dp -> NovumType.Title
            else -> NovumType.Display
        }
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Canvas(Modifier.fillMaxWidth().aspectRatio(2f)) {
                val stroke = 8.dp.toPx()
                val radius = minOf(size.width / 2 - stroke, size.height - stroke)
                val center = Offset(size.width / 2, size.height - stroke)
                val origin = Offset(center.x - radius, center.y - radius)
                val bounds = Size(radius * 2, radius * 2)
                drawArc(NovumPalette.SurfaceHigh, 180f, 180f, false, origin, bounds,
                    style = Stroke(stroke, cap = StrokeCap.Round))
                val ceiling = maxOf(1000.0, peak ?: 0.0)
                val ratio = ((speed ?: 0.0) / ceiling).coerceIn(0.0, 1.0)
                if (ratio > 0) drawArc(NovumPalette.Paper, 180f, (ratio * 180).toFloat(), false, origin, bounds,
                    style = Stroke(stroke, cap = StrokeCap.Round))
                val angle = PI + PI * ratio
                val tip = Offset(center.x + (cos(angle) * radius * 0.82).toFloat(),
                    center.y + (sin(angle) * radius * 0.82).toFloat())
                drawLine(NovumPalette.Paper, center, tip, 3.dp.toPx(), StrokeCap.Round)
                drawCircle(NovumPalette.Paper, 5.dp.toPx(), center)
            }
            Text(stringResource(if (averaged) R.string.uhd_speed_average else R.string.uhd_speed_instant),
                style = NovumType.Caption, color = NovumPalette.PaperMuted, textAlign = TextAlign.Center)
            Text(number, style = numberStyle, color = NovumPalette.Paper,
                textAlign = TextAlign.Center, modifier = Modifier.testTag("uhd-speed-readout"))
            Text(stringResource(R.string.uhd_speed_unit), style = NovumType.Caption, color = NovumPalette.PaperMuted)
        }
    }
}

@Composable
private fun SpeedStatistics(peak: Double?) {
    val peakLabel = stringResource(R.string.uhd_speed_peak)
    val peakValue = peak?.let { stringResource(R.string.uhd_speed_rate, rate(it)) } ?: "—"
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
        SpeedStatistic(peakLabel, peakValue)
    }
}

@Composable
private fun SpeedStatistic(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = NovumType.Caption, color = NovumPalette.PaperMuted)
        Text(value, style = NovumType.BodyStrong, color = NovumPalette.Paper)
    }
}

private fun rate(value: Double): String = String.format(Locale.ROOT, "%.1f", value)
