package com.example.carxx

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** Small-place selection used by the dashboard (no Android dependencies). */
class LocalitiesTest {

    private val home = Place("Aramalakunnu", KIND_LOCAL, 9.435983, 76.559698)
    private val bigCity = Place("Changanassery", 2, 9.446515, 76.540309)
    private val village = Place("Thrikkodithanam", KIND_VILLAGE, 9.439149, 76.565688)

    @Test
    fun nearestSmallPlaceWinsOverMajorCity() {
        val places = listOf(bigCity, village)
        val picked = pickNearest(places, HOME_LAT, HOME_LNG)
        assertEquals("Thrikkodithanam", picked?.name)
    }

    @Test
    fun closestVillageIsChosen() {
        val far = Place("Nalukody", KIND_VILLAGE, 9.425656, 76.562063)
        val picked = pickNearest(listOf(far, village), HOME_LAT, HOME_LNG)
        assertEquals("Thrikkodithanam", picked?.name)
    }

    @Test
    fun localAreaNamesAroundHomeAreDetected() {
        val places = listOf(home, bigCity, village)
        assertEquals("Aramalakunnu", pickNearest(places, HOME_LAT, HOME_LNG)?.name)
    }

    @Test
    fun fallsBackToMajorCityWhenNoSmallPlaceIsNearby() {
        val picked = pickNearest(listOf(bigCity), HOME_LAT, HOME_LNG)
        assertEquals("Changanassery", picked?.name)
    }

    @Test
    fun returnsNullOutsideCoverage() {
        assertNull(pickNearest(listOf(village), 0.0, 0.0))
    }

    /**
     * The drive from home to Kidangara must name verified places along the way.
     * The old guess placed "Kurishummoodu" 1.9 km from its OSM node; that point
     * now correctly resolves to the nearby verified suburb "Fathimapuram".
     */
    @Test
    fun homeToKidangaraNamesEveryPlace() {
        val route = listOf(
            9.43532 to 76.56263, // home
            9.43865 to 76.56098, // Aramalakunnu / Mukkattypadi
            9.44166 to 76.55760, // Eroopa
            9.44416 to 76.55542, // Fathimapuram
            9.44457 to 76.54760, // Changanassery approach
            9.44620 to 76.53604, // Vandipetta
            9.44421 to 76.52745  // Kidangara
        )
        val names = route.map { (lat, lng) ->
            pickNearest(Localities.CURATED, lat, lng)?.name
        }
        assertEquals(
            listOf(
                "Aramalakunnu",
                "Mukkattypadi",
                "Eroopa",
                "Fathimapuram",
                "Fathimapuram",
                "Vandipetta",
                "Kidangara"
            ),
            names
        )
    }

    /** The unverified block must never put a far-away name on the dashboard. */
    @Test
    fun unverifiedChanganasseryPlacesAreGone() {
        val names = Localities.CURATED.map { it.name }
        listOf(
            "Cheeranchira", "Puzhavathu", "Poochamukku", "Morkulangara",
            "Laikad", "Kurisumood", "Nalunnackal", "Mazhuvangad",
            "Railway Station Junction", "KSRTC Junction"
        ).forEach { assertFalse("$it should not be curated", it in names) }
    }

    @Test
    fun kidangaraIsNotHiddenByFathimapuram() {
        val picked = pickNearest(Localities.CURATED, 9.442642, 76.525595)
        assertEquals("Kidangara", picked?.name)
    }
}
