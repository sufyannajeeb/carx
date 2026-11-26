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
     * Local place names that the village-only OSM extract does not contain.
     *
     * Coordinates were checked against current OpenStreetMap place nodes
     * (© OpenStreetMap contributors, ODbL 1.0). Names without an OSM node are
     * long-standing local ward names around home and are marked as such — they
     * are kept only where a road-side landmark is known locally. Unverified
     * guesses (including the old Cheeranchira / Puzhavathu block) were removed:
     * a wrong point near Changanassery made the dashboard name a place several
     * kilometres away.
     */
    internal val CURATED = listOf(
        // ---- home ward names (local knowledge, no OSM place node) ----
        Place("Aramalakunnu", KIND_LOCAL, 9.435983, 76.559698),
        Place("Mukkattypadi", KIND_LOCAL, 9.440594, 76.559223),
        Place("Eroopa", KIND_LOCAL, 9.441827, 76.555813),
        Place("Kolettupady", KIND_LOCAL, 9.439054, 76.570355),
        Place("Madatheruvi", KIND_LOCAL, 9.440795, 76.575636),
        Place("Munthirikavala", KIND_LOCAL, 9.458454, 76.551641),
        Place("Industrial Estate Nagar", KIND_LOCAL, 9.467255, 76.568556),
        Place("Parackal", KIND_LOCAL, 9.427857, 76.515683),
        Place("Mampuzhakkary", KIND_LOCAL, 9.412017, 76.473604),
        Place("Mithrakkari", KIND_LOCAL, 9.403784, 76.466581),
        Place("Oorukkari", KIND_LOCAL, 9.406835, 76.471858),

        // ---- OSM-verified names around home ----
        Place("Fathimapuram", KIND_LOCAL, 9.444226, 76.553643),
        Place("Chumathra", KIND_LOCAL, 9.410089, 76.571999),
        Place("Madukamood", KIND_LOCAL, 9.463759, 76.564949),
        Place("Valiyakulam", KIND_LOCAL, 9.462063, 76.560055),
        Place("Vellappally", KIND_LOCAL, 9.430554, 76.587040),
        Place("Chakrathikkunnu", KIND_LOCAL, 9.446757, 76.565975),
        Place("Kodinattumkunnu", KIND_LOCAL, 9.455154, 76.565904),
        Place("Vadakkekara", KIND_LOCAL, 9.469389, 76.545441),
        Place("Moscow", KIND_LOCAL, 9.463914, 76.578764),

        // ---- Changanassery town and the road to Kidangara ----
        Place("Perunna", KIND_LOCAL, 9.438145, 76.544247),
        Place("Kurishummoodu", KIND_LOCAL, 9.459464, 76.554659),
        Place("Vandipetta", KIND_LOCAL, 9.446317, 76.529909),
        Place("Kidangara", KIND_LOCAL, 9.442642, 76.525595),
        Place("Mathumoola", KIND_LOCAL, 9.457177, 76.533669),
        Place("Pulinchuvadu", KIND_LOCAL, 9.442752, 76.469039),

        // ---- Alappuzha–Changanassery road / Kuttanad side ----
        Place("Kumarankary", KIND_LOCAL, 9.458429, 76.494881),
        Place("Valady", KIND_LOCAL, 9.467320, 76.494270),
        Place("Valady Randam Kalinku", KIND_LOCAL, 9.468104, 76.491500),
        Place("Ramankari", KIND_LOCAL, 9.433310, 76.466560),
        Place("Narakathara", KIND_LOCAL, 9.469192, 76.466082),
        Place("Krishnapuram", KIND_LOCAL, 9.469066, 76.465681),
        Place("Kesaria", KIND_LOCAL, 9.461474, 76.465141),
        Place("Puthukkulangara", KIND_LOCAL, 9.457231, 76.465867),

        // ---- Thrikkodithanam / Mepral side ----
        Place("Perumthuruthy", KIND_LOCAL, 9.408595, 76.558403),
        Place("Azhiyidathuchira", KIND_LOCAL, 9.392116, 76.551348),
        Place("Muthoor", KIND_LOCAL, 9.398584, 76.566119),
        Place("Kizhakken Muthoor", KIND_LOCAL, 9.407331, 76.584243),
        Place("Puthukkary", KIND_LOCAL, 9.404111, 76.468519),
        Place("Narayanamangalam", KIND_LOCAL, 9.404507, 76.461280),
        Place("Thrikkodithanam", KIND_LOCAL, 9.439149, 76.565688)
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
