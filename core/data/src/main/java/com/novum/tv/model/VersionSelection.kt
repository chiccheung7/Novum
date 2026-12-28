package com.novum.tv.model

/** Raw provider metadata. A single DV stream can also match HDR, and displayed rates are rounded. */
data class VersionSelection(
    val dolby: Boolean,
    val hdr: Boolean,
    val sdr: Boolean,
    val bitrateBps: Double?,
    val fallbackSizeBytes: Long? = null,
)

private val dolbyVisionMarker = Regex("""(?i)(?<![a-z0-9])(?:dolby[ _-]?vision|dovi|(?:dvhe|dvh1|dva1|dvav|dav1|dv)(?![a-z0-9]))""")

/** Only use video metadata. Filenames and audio labels may refer to another format. */
internal fun hasDolbyVisionMarker(vararg fields: String?): Boolean =
    fields.any { it != null && dolbyVisionMarker.containsMatchIn(it) }

/** Use the same stable first match and bitrate ordering before and during playback. */
internal inline fun <T> List<T>.selectVersion(strategy: String?, selection: (T) -> VersionSelection): T? =
    when (strategy) {
        "dolby" -> firstOrNull { selection(it).dolby }
        "hdr" -> firstOrNull { selection(it).hdr }
        "sdr" -> firstOrNull { selection(it).sdr }
        "bitrate" -> mapNotNull { item -> selection(item).bitrateBps?.let { item to it } }
            .maxByOrNull { it.second }?.first ?: maxByOrNull { selection(it).fallbackSizeBytes ?: 0L }
        else -> null
    } ?: firstOrNull()

/** A remembered source only applies while it is still available on this item. */
fun List<MediaVersionOption>.preferredVersion(strategy: String, rememberedId: String?): MediaVersionOption? =
    firstOrNull { it.sourceId == rememberedId }
        ?: selectVersion(strategy.lowercase()) { it.selection ?: it.selectionFromDisplay() }

// Older or manually created options may have only the public display fields.
private fun MediaVersionOption.selectionFromDisplay(): VersionSelection {
    val range = dynamicRange.orEmpty()
    val rate = bitrate?.trim()?.lowercase().orEmpty()
    val multiplier = when {
        rate.endsWith("mbps") -> 1_000_000
        rate.endsWith("kbps") -> 1_000
        else -> 1
    }
    return VersionSelection(
        dolby = hasDolbyVisionMarker(range, codec),
        hdr = range.contains("HDR", true) || range.contains("HLG", true),
        sdr = range.equals("SDR", true),
        bitrateBps = rate.takeWhile { it.isDigit() || it == '.' }.toDoubleOrNull()?.times(multiplier),
        fallbackSizeBytes = sizeBytes,
    )
}
