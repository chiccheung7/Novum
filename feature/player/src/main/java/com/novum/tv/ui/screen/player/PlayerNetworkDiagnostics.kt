package com.novum.tv.ui.screen.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.novum.tv.core.designsystem.R
import com.novum.tv.model.PlaybackPlan
import com.novum.tv.ui.component.NovumOptionRow
import androidx.tv.material3.Text
import com.novum.tv.ui.theme.NovumPalette
import com.novum.tv.ui.theme.NovumType
import kotlinx.coroutines.launch

internal data class MediaProbeUiState(
    val running: Boolean = false,
    val statusRes: Int? = null,
    val averageBps: Long? = null,
    val sustainedBps: Long? = null,
    val minimumBps: Long? = null,
    val firstByteMs: Long? = null,
    val origin: String? = null,
)

/** No URI path, query string, credential or account identifier may enter these UI values. */
@Composable
internal fun NetworkDiagnostics(
    plan: PlaybackPlan,
    stats: PlayerLiveStats,
    probeState: State<MediaProbeUiState>?,
    onProbe: () -> Unit,
    onCancelProbe: () -> Unit,
) {
    DiagnosticLine(stringResource(R.string.player_network_selected_line), plan.lineLabel)
    DiagnosticLine(stringResource(R.string.player_network_actual_origin),
        stats.mediaOrigin ?: stringResource(R.string.player_network_origin_waiting))
    val sample = stats.network
    DiagnosticLine(stringResource(R.string.player_network_current_rate), when {
        sample.receivedBitsPerSecond > 0L -> dualRate(sample.receivedBitsPerSecond)
        !sample.transferring && stats.bufferedAheadSeconds > 0 ->
            stringResource(R.string.player_network_buffered, stats.bufferedAheadSeconds)
        else -> stringResource(R.string.player_network_waiting)
    })
    DiagnosticLine(stringResource(R.string.player_network_active_rate),
        sample.activeBitsPerSecond.takeIf { it >= 0 }?.let(::dualRate))
    Text(stringResource(R.string.player_network_rate_note), style = NovumType.Caption,
        color = NovumPalette.PaperMuted)
    if (probeState == null) return
    val probe = probeState.value
    val bringIntoView = remember { BringIntoViewRequester() }
    val scope = rememberCoroutineScope()
    NovumOptionRow(
        text = stringResource(if (probe.running) R.string.player_network_probe_cancel else R.string.player_network_probe),
        selected = false,
        onClick = if (probe.running) onCancelProbe else onProbe,
        modifier = Modifier.bringIntoViewRequester(bringIntoView),
        onFocused = { focused -> if (focused) scope.launch { bringIntoView.bringIntoView() } },
    )
    Text(stringResource(R.string.player_network_probe_note), style = NovumType.Caption,
        color = NovumPalette.PaperMuted)
    val status = if (probe.running) R.string.player_network_probe_running else probe.statusRes
    status?.let { DiagnosticLine(stringResource(R.string.player_network_probe_status), stringResource(it)) }
    probe.averageBps?.let { DiagnosticLine(stringResource(R.string.player_network_probe_result), dualRate(it)) }
    probe.sustainedBps?.let { DiagnosticLine(stringResource(R.string.player_network_probe_sustained), dualRate(it)) }
    probe.minimumBps?.let { DiagnosticLine(stringResource(R.string.player_network_probe_minimum), dualRate(it)) }
    probe.firstByteMs?.let {
        DiagnosticLine(stringResource(R.string.player_network_probe_ttfb), stringResource(R.string.player_network_probe_ttfb_fmt, it))
    }
    probe.origin?.let { DiagnosticLine(stringResource(R.string.player_network_actual_origin), it) }
    val bitrate = plan.videoSpec?.bitrate?.takeIf { it > 0 }
    val sustained = probe.sustainedBps
    if (bitrate != null && sustained != null && sustained > 0) {
        DiagnosticLine(stringResource(R.string.player_network_probe_headroom), stringResource(
            if (sustained.toDouble() >= bitrate * 1.5) R.string.player_network_probe_headroom_ok
            else R.string.player_network_probe_headroom_low))
    }
}

internal fun dualRate(bps: Long): String = "${formatSpeed(bps)} · ${formatBitrate(bps.coerceAtLeast(0L))}"

@Composable
private fun DiagnosticLine(label: String, value: String?) {
    if (value.isNullOrBlank()) return
    Text(label, style = NovumType.Caption, color = NovumPalette.PaperMuted)
    Text(value, style = NovumType.Body, color = NovumPalette.Paper)
}
