package com.novum.tv.ui.component

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.novum.tv.core.designsystem.R
import java.util.Locale

/** 只格式化服务端已提供的参数；缺失规格不推断，不把明细塞入简洁列表行。 */
@Composable
fun versionDetailsText(
    label: String?, resolution: String?, dynamicRange: String?, bitrate: String?,
    width: Int?, height: Int?, codec: String?, container: String?, frameRate: Float?,
    sizeBytes: Long?, durationMs: Long?, bitDepth: Int?,
    audioDetails: List<String>, subtitleDetails: List<String>,
): String {
    val nameLabel = stringResource(R.string.version_details_name)
    val sizeLabel = stringResource(R.string.version_details_size)
    val durationLabel = stringResource(R.string.version_details_duration)
    val videoLabel = stringResource(R.string.player_info_video)
    val bitrateLabel = stringResource(R.string.player_info_bitrate)
    val containerLabel = stringResource(R.string.player_info_container)
    val audioLabel = stringResource(R.string.player_info_audio)
    val subtitleLabel = stringResource(R.string.player_info_subtitle)
    val duration = durationMs?.takeIf { it > 0 }?.let {
        stringResource(R.string.version_details_duration_value, it / 60_000, it / 1_000 % 60)
    }
    val unavailable = stringResource(R.string.version_details_unavailable)
    return buildList {
        fun line(name: String, value: String?) {
            if (!value.isNullOrBlank()) {
                add("$name：${formatVersionDetailValue(name, value)}")
            }
        }
        line(nameLabel, label)
        line(videoLabel, listOfNotNull(
            if (width != null && height != null) "${width}×${height}" else resolution,
            dynamicRange, codec?.uppercase(Locale.ROOT),
            frameRate?.takeIf { it > 0 }?.let { String.format(Locale.US, "%.3f fps", it) },
            bitDepth?.takeIf { it > 0 }?.let { "$it bit" },
        ).joinToString(" · "))
        line(bitrateLabel, bitrate)
        line(containerLabel, container?.uppercase(Locale.ROOT))
        line(sizeLabel, sizeBytes?.takeIf { it > 0 }?.let {
            if (it >= 1_073_741_824L) String.format(Locale.US, "%.2f GiB", it / 1_073_741_824.0)
            else String.format(Locale.US, "%.1f MiB", it / 1_048_576.0)
        })
        line(durationLabel, duration)
        line(audioLabel, audioDetails.takeIf { it.isNotEmpty() }?.joinToString("\n"))
        line(subtitleLabel, subtitleDetails.takeIf { it.isNotEmpty() }?.joinToString("\n"))
    }.joinToString("\n\n").ifBlank { unavailable }
}

/**
 * Keep wrapped audio/subtitle entries under the first value instead of
 * restarting them at the left edge of the detail dialog.
 *
 * Ideographic spaces are used because these labels are Chinese and the TV
 * font gives them the same advance as the label glyphs. The helper is pure so
 * the alignment contract can be tested without composing the dialog.
 */
internal fun formatVersionDetailValue(label: String, value: String): String {
    val continuationIndent = "　".repeat(label.codePointCount(0, label.length) + 1)
    return value.lineSequence().mapIndexed { index, line ->
        if (index == 0) line else continuationIndent + line
    }.joinToString("\n")
}
