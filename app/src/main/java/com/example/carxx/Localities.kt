package com.example.carxx

import android.content.Context

/**
 * A small place / locality shown on the dashboard.
 *
 * [kind] follows the bundled OpenStreetMap extract:
 * 1 = city, 2 = town, 3 = village or hamlet. Kind 0 is used for the
 * hand-checked local-area names around home.
 */
data class Place(
    val name: String,
    val kind: Int,
    val lat: Double,
    val lng: Double
)

const val KIND_LOCAL = 0
const val KIND_VILLAGE = 3

/**
 * Offline locality database.
 *
 * Major cities (which raise the arrival banner) are kept in [CITIES]. This
 * database is deliberately separate: it holds the small place names that the
 * dashboard and CITY page show, so passing through a village never fires a
 * city banner.
 *
 * Data comes from the bundled OpenStreetMap extract, © OpenStreetMap
 * contributors, ODbL 1.0.
 */
object Localities {

    private const val ASSET = "places.tsv"

    /** Places farther away than this fall back to the nearest major city. */
    const val MAX_METERS = 6000.0

    /**
     * Name + OSM local-authority centroid for the home area and the roads
     * leading out of it. The extract only stores place=village nodes, so many
     * of these ward / junction names (Eroopa, Perunna, Vandipetta, …) would
     * otherwise be missing and the dashboard would keep showing one far-away
     * village for several kilometres.
     *
     * Coordinates are taken from the OpenStreetMap place nodes, © OpenStreetMap
     * contributors, ODbL 1.0.
     */
    internal val CURATED = listOf(
        // ---- home ward names ----
        Place("Aramalakunnu", KIND_LOCAL, 9.435983, 76.559698),
        Place("Mukkattypadi", KIND_LOCAL, 9.440594, 76.559223),
        Place("Eroopa", KIND_LOCAL, 9.441827, 76.555813),
        Place("Fathimapuram", KIND_LOCAL, 9.444226, 76.553643),
        Place("Chumathra", KIND_LOCAL, 9.430569, 76.564815),
        Place("Madukamood", KIND_LOCAL, 9.426101, 76.562247),
        Place("Valiyakulam", KIND_LOCAL, 9.447515, 76.563562),
        Place("Kolettupady", KIND_LOCAL, 9.439054, 76.570355),
        Place("Madatheruvi", KIND_LOCAL, 9.440795, 76.575636),
        Place("Vellappally", KIND_LOCAL, 9.443404, 76.582596),
        Place("Kodinattumkunnu", KIND_LOCAL, 9.455154, 76.565904),
        Place("Munthirikavala", KIND_LOCAL, 9.458454, 76.551641),
        Place("Vadakkekara", KIND_LOCAL, 9.459428, 76.553827),
        Place("Moscow", KIND_LOCAL, 9.459598, 76.574345),
        Place("Industrial Estate Nagar", KIND_LOCAL, 9.467255, 76.568556),

        // ---- Changanassery town and the road to Kidangara ----
        Place("Perunna", KIND_LOCAL, 9.433404, 76.543849),
        Place("Kurishummoodu", KIND_LOCAL, 9.447557, 76.542438),
        Place("Vandipetta", KIND_LOCAL, 9.443032, 76.530948),
        Place("Kidangara", KIND_LOCAL, 9.442642, 76.525595),
        Place("Mathumoola", KIND_LOCAL, 9.462880, 76.527582),
        Place("Parackal", KIND_LOCAL, 9.427857, 76.515683),
        Place("Pulinchuvadu", KIND_LOCAL, 9.425167, 76.489048),

        // ---- Alappuzha–Changanassery road / Kuttanad side ----
        Place("Kumarankary", KIND_LOCAL, 9.458429, 76.494881),
        Place("Valady", KIND_LOCAL, 9.467320, 76.494270),
        Place("Valady Randam Kalinku", KIND_LOCAL, 9.459494, 76.495257),
        Place("Ramankari", KIND_LOCAL, 9.452829, 76.467023),
        Place("Narakathara", KIND_LOCAL, 9.469192, 76.466082),
        Place("Krishnapuram", KIND_LOCAL, 9.469066, 76.465681),
        Place("Kesaria", KIND_LOCAL, 9.457638, 76.465704),
        Place("Puthukkulangara", KIND_LOCAL, 9.457231, 76.465867),

        // ---- Thrikkodithanam / Mepral side ----
        Place("Perumthuruthy", KIND_LOCAL, 9.408595, 76.558403),
        Place("Azhiyidathuchira", KIND_LOCAL, 9.392116, 76.551348),
        Place("Muthoor", KIND_LOCAL, 9.389545, 76.569842),
        Place("Kizhakken Muthoor", KIND_LOCAL, 9.410178, 76.582451),
        Place("Mampuzhakkary", KIND_LOCAL, 9.412017, 76.473604),
        Place("Mithrakkari", KIND_LOCAL, 9.403784, 76.466581),
        Place("Puthukkary", KIND_LOCAL, 9.404111, 76.468519),
        Place("Narayanamangalam", KIND_LOCAL, 9.406671, 76.471750),
        Place("Oorukkari", KIND_LOCAL, 9.406835, 76.471858)
    )

    @Volatile
    private var places: List<Place> = emptyList()

    /** Loads the tiny TSV once; safe to call from any thread. */
    fun load(context: Context) {
        if (places.isNotEmpty()) return
        synchronized(this) {
            if (places.isNotEmpty()) return
            val list = ArrayList<Place>(3300)
            try {
                context.assets.open(ASSET).bufferedReader().useLines { lines ->
                    lines.forEach { line ->
                        if (line.isBlank() || line.startsWith("#")) return@forEach
                        val parts = line.split('\t')
                        if (parts.size < 4) return@forEach
                        val kind = parts[0].toIntOrNull() ?: KIND_VILLAGE
                        val lat = parts[2].toDoubleOrNull() ?: return@forEach
                        val lng = parts[3].toDoubleOrNull() ?: return@forEach
                        val name = parts[1].trim()
                        if (name.isNotEmpty()) list.add(Place(name, kind, lat, lng))
                    }
                }
            } catch (_: Exception) {
                // A missing asset is not fatal: the dashboard falls back to the
                // nearest major city named in CITIES.
            }
            list.addAll(CURATED)
            places = list
        }
    }

    fun isLoaded(): Boolean = places.isNotEmpty()

    fun nearest(lat: Double, lng: Double, maxMeters: Double = MAX_METERS): Place? =
        pickNearest(places, lat, lng, maxMeters)
}

/**
 * Pure nearest-place selection, kept outside the Android object so it can be
 * unit tested. Villages and local areas win over city/town nodes so the
 * dashboard never repeats the major-city name that already has its own banner.
 */
fun pickNearest(
    places: List<Place>,
    lat: Double,
    lng: Double,
    maxMeters: Double = Localities.MAX_METERS
): Place? {
    var nearest: Place? = null
    var nearestMeters = Double.MAX_VALUE
    var small: Place? = null
    var smallMeters = Double.MAX_VALUE

    for (p in places) {
        val d = distanceMeters(lat, lng, p.lat, p.lng)
        if (d < nearestMeters) {
            nearestMeters = d
            nearest = p
        }
        if ((p.kind == KIND_LOCAL || p.kind >= KIND_VILLAGE) && d < smallMeters) {
            smallMeters = d
            small = p
        }
    }

    if (small != null && smallMeters <= maxMeters) return small
    return nearest?.takeIf { nearestMeters <= maxMeters }
}
