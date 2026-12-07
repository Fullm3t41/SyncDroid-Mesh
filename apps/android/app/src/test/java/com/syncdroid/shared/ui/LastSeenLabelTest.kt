package com.syncdroid.shared.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

class LastSeenLabelTest {
    private val zone = ZoneId.of("Australia/Adelaide")
    private val now = ZonedDateTime.of(2026, 12, 7, 22, 9, 0, 0, zone)
    private fun at(day: Int, hour: Int, minute: Int) =
        ZonedDateTime.of(2026, 12, day, hour, minute, 0, 0, zone).toInstant().toEpochMilli()

    @Test fun aDeviceSeenTodayShowsOnlyTheTime() {
        assertEquals("Last seen 9:44 PM", lastSeenLabel(at(7, 21, 44), now, Locale.US))
    }

    @Test fun aDeviceSeenOnAnEarlierDayShowsOnlyTheDate() {
        assertEquals("Last seen 12/3/26", lastSeenLabel(at(3, 22, 59), now, Locale.US))
        assertEquals("Last seen 12/6/26", lastSeenLabel(at(6, 23, 59), now, Locale.US))
    }

    @Test fun aDeviceNeverSeenIsOffline() {
        assertEquals("Offline", lastSeenLabel(null, now, Locale.US))
    }
}
