package com.novum.tv.ui.screen.calendar

import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Test

class CalendarDateTest {
    @Test fun defaultDayUsesShanghaiAcrossUtcDateBoundary() {
        val clock = Clock.fixed(Instant.parse("2026-12-06T16:01:00Z"), ZoneOffset.UTC)
        assertEquals(LocalDate.parse("2026-12-07"), shanghaiToday(clock))
        assertEquals(1, shanghaiToday(clock).dayOfWeek.value)
    }
}
