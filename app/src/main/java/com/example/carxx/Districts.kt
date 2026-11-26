package com.example.carxx

import android.content.Context

/**
 * A district boundary from the bundled geoBoundaries extract.
 *
 * Coordinates are stored in GeoJSON order (lng, lat) as flat arrays so a
 * location fix only needs a bounding-box check and a ray-cast test.
 */
data class DistrictArea(
    val district: String,
    val state: String,
    val lngs: DoubleArray,
    val lats: DoubleArray,
    val minLng: Double,
    val minLat: Double,
    val maxLng: Double,
    val maxLat: Double
)

data class DistrictInfo(val district: String, val state: String)

/**
 * Offline district/state detection.
 *
 * The old code inferred a district from the nearest city point, which moved the
 * Kottayam–Alappuzha border to wherever a city happened to be closest. Real
 * polygons make the greeting fire at the actual border (Kidangara / Kuttanad),
 * not at a town centre tens of kilometres away.
 *
 * Source: geoBoundaries India ADM2 (ODbL 1.0), labelled with ADM1 (CC BY 2.5 IN).
 * Regenerate with tools/build_districts.py.
 */
object Districts {

    private const val ASSET = "districts.tsv"

    @Volatile
    private var areas: List<DistrictArea> = emptyList()

    /** Loads the tiny boundary file once; safe to call from any thread. */
    fun load(context: Context) {
        if (areas.isNotEmpty()) return
        synchronized(this) {
            if (areas.isNotEmpty()) return
            val parsed = try {
                context.assets.open(ASSET).bufferedReader().useLines { parseAreas(it) }
            } catch (_: Exception) {
                emptyList()
            }
            areas = parsed
        }
    }

    fun isLoaded(): Boolean = areas.isNotEmpty()

    fun at(lat: Double, lng: Double): DistrictInfo? = districtAt(areas, lat, lng)
}

/** Parses the compact TSV produced by tools/build_districts.py. */
fun parseAreas(lines: Sequence<String>): List<DistrictArea> = lines
    .filter { it.isNotBlank() && !it.startsWith("#") }
    .mapNotNull { line ->
        val parts = line.split('\t')
        if (parts.size < 3) return@mapNotNull null
        val points = parts[2].split(';').mapNotNull { pair ->
            val xy = pair.split(',')
            if (xy.size != 2) return@mapNotNull null
            val x = xy[0].toDoubleOrNull() ?: return@mapNotNull null
            val y = xy[1].toDoubleOrNull() ?: return@mapNotNull null
            x to y
        }
        if (points.size < 3) return@mapNotNull null
        DistrictArea(
            district = parts[0].trim(),
            state = parts[1].trim(),
            lngs = DoubleArray(points.size) { points[it].first },
            lats = DoubleArray(points.size) { points[it].second },
            minLng = points.minOf { it.first },
            minLat = points.minOf { it.second },
            maxLng = points.maxOf { it.first },
            maxLat = points.maxOf { it.second }
        )
    }
    .toList()

/** Pure point-in-polygon lookup, kept separate for unit tests. */
fun districtAt(areas: List<DistrictArea>, lat: Double, lng: Double): DistrictInfo? {
    for (area in areas) {
        if (lng < area.minLng || lng > area.maxLng || lat < area.minLat || lat > area.maxLat) {
            continue
        }
        var inside = false
        var j = area.lngs.size - 1
        for (i in area.lngs.indices) {
            val xi = area.lngs[i]
            val yi = area.lats[i]
            val xj = area.lngs[j]
            val yj = area.lats[j]
            if ((yi > lat) != (yj > lat) &&
                lng < (xj - xi) * (lat - yi) / (yj - yi) + xi
            ) {
                inside = !inside
            }
            j = i
        }
        if (inside) return DistrictInfo(area.district, area.state)
    }
    return null
}
