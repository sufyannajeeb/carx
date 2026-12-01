package com.example.carxx

import org.junit.Assert.assertEquals
import org.junit.Test

/** Shared trip clock used by the dashboard and the floating mini dashboard. */
class FormatTest {

    @Test
    fun minutesAndSecondsBelowOneHour() {
        assertEquals("0:00", formatClock(0))
        assertEquals("0:59", formatClock(59))
        assertEquals("1:00", formatClock(60))
        assertEquals("59:59", formatClock(3599))
    }

    @Test
    fun hoursAreAddedAboveOneHour() {
        assertEquals("1:00:00", formatClock(3600))
        assertEquals("2:05:09", formatClock(7509))
    }

    @Test
    fun negativeValuesAreClamped() {
        assertEquals("0:00", formatClock(-30))
    }

    @Test
    fun drivingTimeIsReadable() {
        assertEquals("0 min", formatTripDuration(0))
        assertEquals("35 min", formatTripDuration(35 * 60))
        assertEquals("1hr", formatTripDuration(3600))
        assertEquals("1hr 10 min", formatTripDuration(3600 + 10 * 60))
        assertEquals("2hr 5 min", formatTripDuration(7509))
        assertEquals("0 min", formatTripDuration(-30))
    }
}
