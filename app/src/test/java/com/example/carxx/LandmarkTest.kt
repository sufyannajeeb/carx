package com.example.carxx

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Airports and tourist spot arrivals must be pure, offline and unit testable. */
class LandmarkTest {

    @Test
    fun requestedAirportsArePresent() {
        val ids = LANDMARKS.map { it.id }
        assertTrue(ids.contains("cochin_airport"))
        assertTrue(ids.contains("trivandrum_airport"))
        assertTrue(LANDMARKS.filter { it.kind == LandmarkKind.AIRPORT }.size >= 2)
    }

    @Test
    fun requestedTouristSpotsArePresent() {
        val ids = LANDMARKS.map { it.id }
        listOf("munnar", "wagamon", "valparai", "ooty").forEach {
            assertTrue("missing $it", ids.contains(it))
        }
    }

    @Test
    fun arrivingAtCochinAirportIsDetected() {
        val lm = landmarkAt(10.151994, 76.401906)
        assertEquals("cochin_airport", lm?.id)
    }

    @Test
    fun arrivingAtWagamonIsDetected() {
        val lm = landmarkAt(9.686181, 76.905229)
        assertEquals("wagamon", lm?.id)
    }

    @Test
    fun noLandmarkFarAway() {
        assertNull(landmarkAt(12.9716, 77.5946)) // Bengaluru
        assertNull(landmarkAt(9.435335, 76.562629)) // home
    }

    @Test
    fun landmarkHasAnExitRadiusLargerThanArrivalRadius() {
        LANDMARKS.forEach {
            assertTrue(it.exitRadiusM() > it.radiusM)
        }
    }

    @Test
    fun everyLandmarkHasSplashTextAndArrivalRadius() {
        LANDMARKS.forEach {
            assertTrue("missing name: ${it.id}", it.name.isNotBlank())
            assertTrue("missing subtitle: ${it.id}", it.subtitle.isNotBlank())
            assertTrue("bad radius: ${it.id}", it.radiusM > 0.0)
        }
    }
}
