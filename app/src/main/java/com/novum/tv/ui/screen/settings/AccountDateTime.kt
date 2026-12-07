package com.novum.tv.ui.screen.settings

import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val accountDateTimeFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ROOT)

/** API timestamps are absolute instants; show them in the TV's local time zone. */
internal fun formatAccountDateTime(value: String?, zoneId: ZoneId = ZoneId.systemDefault()): String =
    value?.trim()?.takeIf { it.isNotEmpty() }?.let { timestamp ->
        runCatching {
            OffsetDateTime.parse(timestamp).atZoneSameInstant(zoneId).format(accountDateTimeFormat)
        }.getOrNull()
    } ?: "—"
