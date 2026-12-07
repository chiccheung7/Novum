package com.novum.tv.ui.screen.settings

import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Test

class AccountDateTimeTest {
    private val shanghai = ZoneId.of("Asia/Shanghai")

    @Test
    fun convertsUtcAndOffsetTimestampsToTheSameLocalTime() {
        assertEquals("2027-01-01 07:59", formatAccountDateTime("2026-12-31T23:59:59Z", shanghai))
        assertEquals("2027-01-01 07:59", formatAccountDateTime("2027-01-01T07:59:59+08:00", shanghai))
        assertEquals("2027-01-01 07:59", formatAccountDateTime("2026-12-31T23:59:59.123456789Z", shanghai))
    }

    @Test
    fun usesTheSelectedLocalZoneIncludingDaylightSaving() {
        val zone = ZoneId.of("America/New_York")
        assertEquals("2026-01-01 07:00", formatAccountDateTime("2026-01-01T12:00:00Z", zone))
        assertEquals("2026-07-01 08:00", formatAccountDateTime("2026-07-01T12:00:00Z", zone))
    }

    @Test
    fun missingAndMalformedDatesDoNotLeakRawApiValues() {
        listOf(null, "", " ", "bad-date", "2026-13-01T00:00:00Z").forEach {
            assertEquals("—", formatAccountDateTime(it, shanghai))
        }
    }
}
