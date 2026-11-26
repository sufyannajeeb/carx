package com.example.carxx

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

/** Logs and trip data are now replaced at 12:00 AM local time, not after 24 hours. */
class LogRetentionTest {

    private val now = 1_760_000_000_000L
    private val today = startOfLocalDay(now)

    private fun previousDayStart(ms: Long): Long = Calendar.getInstance().apply {
        timeInMillis = ms
        add(Calendar.DAY_OF_YEAR, -1)
    }.timeInMillis

    @Test
    fun keepsEntriesFromTodayOnly() {
        val yesterday = previousDayStart(today)
        val raw = listOf(
            "${today + 1_000}|just after midnight",
            "${now}|now",
            "${yesterday + 23 * 60 * 60 * 1000}|late yesterday",
            "${yesterday}|yesterday midnight"
        ).joinToString("\n")

        val kept = pruneLogEntries(raw, dayCutoff(now))

        assertEquals(2, kept.size)
        assertEquals("${today + 1_000}|just after midnight", kept[0])
        assertEquals("${now}|now", kept[1])
    }

    @Test
    fun dropsLegacyEntriesWithoutTimestamp() {
        val raw = "12 23:26:18  SERVICE started\n${now}|new entry"
        val kept = pruneLogEntries(raw, dayCutoff(now))
        assertEquals(1, kept.size)
        assertEquals("${now}|new entry", kept[0])
    }

    @Test
    fun cutoffIsTodaysMidnight() {
        assertEquals(today, dayCutoff(now))
        val boundary = pruneLogEntries(
            "${today}|midnight\n${today - 1}|just before",
            dayCutoff(now)
        )
        assertEquals(1, boundary.size)
        assertEquals("${today}|midnight", boundary[0])
    }

    @Test
    fun dayChangeIsDetectedByLocalDate() {
        assertFalse(isDifferentLocalDay(today, now))
        assertTrue(isDifferentLocalDay(previousDayStart(today), now))
    }

    @Test
    fun nextDayIsFoundWithoutAddingFixed24Hours() {
        assertTrue(nextLocalDay(now) > now)
        assertEquals(today, startOfLocalDay(nextLocalDay(now) - 1_000))
    }
}
