package com.example.carxx

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Checks the real boundary polygons used for district / state greetings.
 * These run without an emulator: ./gradlew testDebugUnitTest
 */
class DistrictBoundaryTest {

    private val areas by lazy {
        File("src/main/assets/districts.tsv").bufferedReader().useLines { parseAreas(it) }
    }

    @Test
    fun bundledBoundariesLoad() {
        assertTrue("only ${areas.size} polygons", areas.size > 40)
    }

    @Test
    fun kidangaraAndMancombuUseTheirRealDistricts() {
        // Kidangara (Kottayam side) is still in Kottayam district.
        assertEquals("Kottayam", districtAt(areas, 9.442642, 76.525595)?.district)
        // Mancombu / Kuttanad and the Alappuzha-side Kidangara are in Alappuzha.
        assertEquals("Alappuzha", districtAt(areas, 9.437248, 76.428791)?.district)
        assertEquals("Alappuzha", districtAt(areas, 9.420529, 76.494457)?.district)
        // The old nearest-city rule called both of these the wrong district.
        assertEquals("Kottayam", districtAt(areas, HOME_LAT, HOME_LNG)?.district)
        assertEquals("Alappuzha", districtAt(areas, 9.3180, 76.6150)?.district)
    }

    @Test
    fun borderBetweenKidangaraAndMancombuIsRespected() {
        val west = districtAt(areas, 9.4411, 76.4975)
        val east = districtAt(areas, 9.4430, 76.5000)
        assertEquals("Alappuzha", west?.district)
        assertEquals("Kottayam", east?.district)
    }

    @Test
    fun stateComesFromThePolygonNotTheNearestCity() {
        val kerala = districtAt(areas, 9.4442, 76.5400)
        assertEquals("Kerala", kerala?.state)
        assertEquals("Kottayam", kerala?.district)

        val tamilNadu = districtAt(areas, 11.0168, 76.9558)
        assertNotNull(tamilNadu)
        assertEquals("Tamil Nadu", tamilNadu?.state)
        assertEquals("Coimbatore", tamilNadu?.district)

        val karnataka = districtAt(areas, 12.9141, 74.8560)
        assertNotNull(karnataka)
        assertEquals("Karnataka", karnataka?.state)
    }

    @Test
    fun outsideBundledCoverageReturnsNull() {
        assertNull(districtAt(areas, 0.0, 0.0))
    }
}
