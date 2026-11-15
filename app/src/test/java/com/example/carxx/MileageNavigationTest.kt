package com.example.carxx

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** Mileage records and offline navigation maths must work without Android. */
class MileageNavigationTest {

    // ---------- Mileage ----------

    @Test
    fun parsesStoredFuelRecordsNewestFirst() {
        val raw = listOf(
            "1000|10.0|300.0|1100",
            "2000|20.0|500.0|2100"
        ).joinToString("\n")

        val records = parseFuelRecords(raw)

        assertEquals(2, records.size)
        assertEquals(2000L, records[0].at)
        assertEquals(20.0, records[0].liters, 0.0001)
        assertEquals(500.0, records[0].km, 0.0001)
        assertEquals(2100L, records[0].completedAt)
        assertEquals(1000L, records[1].at)
    }

    @Test
    fun ignoresMalformedAndZeroEntries() {
        val raw = listOf(
            "garbage",
            "1000|0.0|300.0",
            "3000|abc|500.0",
            "5000|10.0|-5.0",
            "4000|10.0|250.0",
            "2000|8.0|0.0"
        ).joinToString("\n")

        val records = parseFuelRecords(raw)

        assertEquals(2, records.size)
        assertEquals(4000L, records[0].at)
        assertEquals(2000L, records[1].at)
        assertTrue(records[1].isPending)
    }

    @Test
    fun oldThreeFieldRecordsStillLoadAsCompleted() {
        val records = parseFuelRecords("1500|12.0|240.0")
        assertEquals(1, records.size)
        assertEquals(1500L, records[0].completedAt)
        assertTrue(!records[0].isPending)
    }

    @Test
    fun twoStepFlowSavesLitresThenAddsKm() {
        // Step 1 — only litres are known.
        val pending = FuelRecord(5000L, 10.0, 0.0, 0L)
        assertTrue(pending.isPending)
        assertEquals("—", formatKmPerL(pending.kmPerL))

        // Step 2 — the km run completes the same fill.
        val raw = serializeFuelRecords(listOf(pending))
        val (updatedRaw, completed) = completeFuelKmRecord(raw, km = 250.0, now = 9000L)

        assertEquals(1, parseFuelRecords(updatedRaw).size)
        assertEquals(5000L, completed?.at)
        assertEquals(10.0, completed?.liters ?: 0.0, 0.0001)
        assertEquals(250.0, completed?.km ?: 0.0, 0.0001)
        assertEquals(9000L, completed?.completedAt)
        assertEquals(25.0, completed?.kmPerL ?: 0.0, 0.0001)
        assertEquals(4.0, completed?.lPer100Km ?: 0.0, 0.0001)
    }

    @Test
    fun completingWithoutPendingFillReturnsNull() {
        val (raw, record) = completeFuelKmRecord("1000|10.0|200.0|1100", 50.0, 2000L)
        assertNull(record)
        assertEquals("1000|10.0|200.0|1100", raw)
    }

    @Test
    fun completionUsesNewestPendingFillOnly() {
        val raw = listOf(
            "1000|10.0|0.0|0",
            "2000|8.0|0.0|0"
        ).joinToString("\n")

        val (updatedRaw, completed) = completeFuelKmRecord(raw, 120.0, 3000L)
        val records = parseFuelRecords(updatedRaw)

        assertEquals(2000L, completed?.at)
        assertEquals(2, records.size)
        assertTrue(records.first { it.at == 1000L }.isPending)
        assertTrue(!records.first { it.at == 2000L }.isPending)
    }

    @Test
    fun computesKmPerLitreAndLitresPer100Km() {
        val record = FuelRecord(0L, liters = 10.0, km = 250.0, completedAt = 10L)

        assertEquals(25.0, record.kmPerL, 0.0001)
        assertEquals(4.0, record.lPer100Km, 0.0001)
        assertEquals("25.00", formatKmPerL(record.kmPerL))
    }

    @Test
    fun zeroInputsDoNotDivideByZero() {
        assertEquals(0.0, FuelRecord(0L, 0.0, 100.0).kmPerL, 0.0001)
        assertEquals(0.0, FuelRecord(0L, 10.0, 0.0).lPer100Km, 0.0001)
        assertEquals("—", formatKmPerL(0.0))
    }

    // ---------- Navigation ----------

    @Test
    fun bearingNorthEastSouthWest() {
        assertEquals(0.0, bearingDegrees(10.0, 76.0, 11.0, 76.0), 0.5)
        assertEquals(90.0, bearingDegrees(10.0, 76.0, 10.0, 77.0), 0.5)
        assertEquals(180.0, bearingDegrees(10.0, 76.0, 9.0, 76.0), 0.5)
        assertEquals(270.0, bearingDegrees(10.0, 76.0, 10.0, 75.0), 0.5)
    }

    @Test
    fun bearingAlwaysInRange() {
        val b = bearingDegrees(9.435335, 76.562629, 9.5916, 76.5222)
        assertTrue(b >= 0.0 && b < 360.0)
        assertTrue(abs(b - 347.0) < 15.0) // Kottayam is roughly north-north-west of home
    }

    @Test
    fun turnDegreesAreSignedLeftAndRight() {
        assertEquals(0.0, relativeTurnDegrees(0.0, 0.0), 0.001)
        assertEquals(90.0, relativeTurnDegrees(90.0, 0.0), 0.001)
        assertEquals(-90.0, relativeTurnDegrees(270.0, 0.0), 0.001)
        assertEquals(20.0, relativeTurnDegrees(10.0, 350.0), 0.001)
        assertEquals(-20.0, relativeTurnDegrees(350.0, 10.0), 0.001)
        assertEquals(-180.0, relativeTurnDegrees(180.0, 0.0), 0.001)
    }

    @Test
    fun turnTextFollowsHeading() {
        assertEquals("Straight ahead", relativeTurnText(0.0, 0.0))
        assertEquals("Turn right 90°", relativeTurnText(90.0, 0.0))
        assertEquals("Turn left 90°", relativeTurnText(270.0, 0.0))
        assertEquals("Bear right 30°", relativeTurnText(30.0, 0.0))
        assertEquals("Bear left 30°", relativeTurnText(330.0, 0.0))
        assertEquals("Turn back left", relativeTurnText(180.0, 0.0))
    }

    @Test
    fun turnTextWrapsAroundNorth() {
        // Destination almost straight ahead when heading 350 and bearing 355.
        assertEquals("Straight ahead", relativeTurnText(355.0, 350.0))
        assertEquals("Turn left 90°", relativeTurnText(350.0, 80.0))
    }

    @Test
    fun distanceFormatting() {
        assertEquals("750 m", formatKm(0.75))
        assertEquals("12.5 km", formatKm(12.5))
    }

    @Test
    fun nearestCityReturnsKnownKeralaCity() {
        val city = nearestCity(9.5916, 76.5222)
        assertEquals("Kottayam", city?.name)
        assertNull(nearestCity(0.0, 0.0))
    }

    // ---------- City search ----------

    @Test
    fun searchMatchesCityNameCaseInsensitive() {
        val names = searchCities("kotta").map { it.name }
        assertTrue(names.contains("Kottayam"))
        assertTrue(names.contains("Kottarakkara"))
    }

    @Test
    fun searchMatchesDistrictName() {
        val names = searchCities("Kollam", limit = 20).map { it.name }
        assertTrue(names.contains("Kollam"))
        assertTrue(names.contains("Karunagappally"))
        assertTrue(names.contains("Punalur"))
    }

    @Test
    fun searchIsSortedAndLimited() {
        val result = searchCities("a", limit = 3)
        assertEquals(3, result.size)
        assertEquals(result.map { it.name }.sorted(), result.map { it.name })
    }

    @Test
    fun searchIgnoresBlankAndUnknownQueries() {
        assertTrue(searchCities("").isEmpty())
        assertTrue(searchCities("   ").isEmpty())
        assertTrue(searchCities("zzzz").isEmpty())
    }

    @Test
    fun searchTrimsSpaces() {
        assertEquals(
            searchCities("Kottayam").map { it.name },
            searchCities("  Kottayam  ").map { it.name }
        )
    }

    @Test
    fun searchKeepsOneEntryPerCityName() {
        val names = searchCities("Ernakulam", limit = 20).map { it.name }
        assertEquals(names.distinct().size, names.size)
        assertTrue(names.contains("Ernakulam"))
    }
}
