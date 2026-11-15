package com.example.carxx

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM checks for the offline city database and home geofence maths.
 * These run without an emulator: ./gradlew testDebugUnitTest
 */
class CityDetectionTest {

    @Test
    fun distanceIsZeroForSamePoint() {
        assertEquals(0.0, distanceMeters(9.9816, 76.2999, 9.9816, 76.2999), 0.001)
    }

    @Test
    fun changanasseryToKottayamIsRoughly14km() {
        val d = distanceMeters(9.4442, 76.5400, 9.5916, 76.5222)
        assertTrue("was $d", d in 15_000.0..18_000.0)
    }

    @Test
    fun ernakulamCoordinatesResolveToErnakulam() {
        val city = nearestCity(9.9816, 76.2999)
        assertEquals("Ernakulam", city?.name)
        assertEquals("Ernakulam", city?.district)
    }

    @Test
    fun homeCoordinatesResolveToChanganassery() {
        val city = nearestCity(HOME_LAT, HOME_LNG)
        assertEquals("Changanassery", city?.name)
    }

    @Test
    fun farOutAtSeaReturnsNull() {
        assertNull(nearestCity(0.0, 0.0))
    }

    @Test
    fun homeGeofenceHitsAtHomePoint() {
        val d = distanceMeters(HOME_LAT, HOME_LNG, HOME_LAT, HOME_LNG)
        assertTrue(d <= HOME_RADIUS_M)
    }

    @Test
    fun homeGeofenceMissesKottayamTown() {
        val d = distanceMeters(9.5916, 76.5222, HOME_LAT, HOME_LNG)
        assertTrue("was $d", d > HOME_RADIUS_M * 2.5)
    }

    @Test
    fun everyCityEntryIsUniqueAndSane() {
        assertEquals(CITIES.size, CITIES.map { it.name }.toSet().size)
        CITIES.forEach { c ->
            assertTrue("${c.name} lat", c.lat in 6.0..15.0)
            assertTrue("${c.name} lng", c.lng in 73.0..81.0)
            assertTrue("${c.name} district", c.district.isNotBlank())
        }
    }

    @Test
    fun hometownIsInTheDatabase() {
        assertTrue(CITIES.any { it.name == HOMETOWN })
    }

    @Test
    fun townArrivalFiresAtAlappuzhaCentre() {
        val town = townAt(9.4981, 76.3388)
        assertEquals("Alappuzha", town?.name)
        assertEquals("Alappuzha", town?.district)
    }

    @Test
    fun townArrivalIgnoresCountrysideBetweenDistricts() {
        // Mancombu / Kuttanad: inside Alappuzha district but far from the town itself.
        assertNull(townAt(9.4700, 76.4500))
    }

    @Test
    fun townArrivalDoesNotFireAtHome() {
        assertNull(townAt(HOME_LAT, HOME_LNG))
    }

    @Test
    fun townArrivalUsesOneKilometreRadius() {
        assertNull(townAt(9.4442, 76.5500))   // ~1.1 km east of Changanassery centre
        assertEquals("Changanassery", townAt(9.4442, 76.5450)?.name) // ~550 m east
    }
}
