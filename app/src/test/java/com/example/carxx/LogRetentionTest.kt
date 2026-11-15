package com.example.carxx

import org.junit.Assert.assertEquals
import org.junit.Test

/** The event log must keep a rolling 24-hour window and replace older entries. */
class LogRetentionTest {

    private val now = 1_760_000_000_000L
    private val hour = 60 * 60 * 1000L

    @Test
    fun keepsEntriesYoungerThan24Hours() {
        val raw = listOf(
            "${now - 1 * hour}|one hour ago",
            "${now - 23 * hour}|23 hours ago",
            "${now - 25 * hour}|25 hours ago",
            "${now - 48 * hour}|two days ago"
        ).joinToString("\n")

        val kept = pruneLogEntries(raw, now - RETENTION_MS)

        assertEquals(2, kept.size)
        assertEquals("${now - 1 * hour}|one hour ago", kept[0])
        assertEquals("${now - 23 * hour}|23 hours ago", kept[1])
    }

    @Test
    fun dropsLegacyEntriesWithoutTimestamp() {
        val raw = "12 23:26:18  SERVICE started\n${now - hour}|new entry"
        val kept = pruneLogEntries(raw, now - RETENTION_MS)
        assertEquals(1, kept.size)
        assertEquals("${now - hour}|new entry", kept[0])
    }

    @Test
    fun retentionIsExactly24Hours() {
        assertEquals(24L * 60 * 60 * 1000, RETENTION_MS)
        val boundary = pruneLogEntries(
            "${now - RETENTION_MS}|exactly 24h\n${now - RETENTION_MS - 1}|just over",
            now - RETENTION_MS
        )
        assertEquals(1, boundary.size)
        assertEquals("${now - RETENTION_MS}|exactly 24h", boundary[0])
    }
}
