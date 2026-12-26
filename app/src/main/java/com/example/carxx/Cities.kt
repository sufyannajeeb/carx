package com.example.carxx

import android.content.Context
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

// ---------- Offline city database (no internet, nearest-point matching) ----------
data class City(
    val name: String,
    val district: String,
    val lat: Double,
    val lng: Double,
    val state: String = "Kerala"
)

// The user's home (house) — not the same as the home town.
const val HOME_LAT = 9.435335
const val HOME_LNG = 76.562629

/** Arrival is detected anywhere inside this radius around the home point. */
const val HOME_RADIUS_M = 10f

// Shifa is also treated as home — gets the same arrival banner as the main home.
const val SHIFA_LAT = 9.439149
const val SHIFA_LNG = 76.541496

/** Shifa banner fires within 20 m; it re-arms after moving beyond 50 m. */
const val SHIFA_RADIUS_M = 20f

/**
 * Entering this radius around a town centre counts as arriving in the town itself,
 * which gets its own "WELCOME TO <town>" splash — separate from the district border
 * greeting that fires much earlier.
 */
const val TOWN_RADIUS_M = 1_000.0

/** Must move this far away before the same town can greet again (stops GPS jitter). */
const val TOWN_EXIT_RADIUS_M = 1_800.0

const val HOMETOWN = "Changanassery"

val CITIES = listOf(
    // ---- Kerala ----
    City("Thiruvananthapuram", "Thiruvananthapuram", 8.5241, 76.9366),
    City("Attingal", "Thiruvananthapuram", 8.6960, 76.8150),
    City("Varkala", "Thiruvananthapuram", 8.7330, 76.7160),
    City("Nedumangad", "Thiruvananthapuram", 8.6000, 77.0000),
    City("Neyyattinkara", "Thiruvananthapuram", 8.4000, 77.0800),
    City("Kazhakkoottam", "Thiruvananthapuram", 8.5680, 76.8770),
    City("Kovalam", "Thiruvananthapuram", 8.3988, 76.9780),

    City("Kollam", "Kollam", 8.8932, 76.6141),
    City("Karunagappally", "Kollam", 9.0540, 76.5340),
    City("Kottarakkara", "Kollam", 9.0000, 76.7833),
    City("Punalur", "Kollam", 9.0190, 76.9290),
    City("Chathannoor", "Kollam", 8.8000, 76.7500),
    City("Paravur", "Kollam", 8.8150, 76.6690),

    City("Pathanamthitta", "Pathanamthitta", 9.2648, 76.7870),
    City("Adoor", "Pathanamthitta", 9.1550, 76.7320),
    City("Thiruvalla", "Pathanamthitta", 9.3856, 76.5744),
    City("Pandalam", "Pathanamthitta", 9.2260, 76.6790),
    City("Ranni", "Pathanamthitta", 9.3830, 76.7830),
    City("Kozhencherry", "Pathanamthitta", 9.3380, 76.7100),
    City("Konni", "Pathanamthitta", 9.2400, 76.8500),

    City("Alappuzha", "Alappuzha", 9.4981, 76.3388),
    City("Chengannur", "Alappuzha", 9.3180, 76.6150),
    City("Mavelikkara", "Alappuzha", 9.2440, 76.5290),
    City("Kayamkulam", "Alappuzha", 9.1720, 76.5010),
    City("Cherthala", "Alappuzha", 9.6850, 76.3350),
    City("Haripad", "Alappuzha", 9.2830, 76.4600),

    City("Kottayam", "Kottayam", 9.5916, 76.5222),
    City("Changanassery", "Kottayam", 9.4442, 76.5400),
    City("Pala", "Kottayam", 9.7130, 76.6840),
    City("Vaikom", "Kottayam", 9.7480, 76.3950),
    City("Kanjirappally", "Kottayam", 9.5560, 76.7900),
    City("Mundakayam", "Kottayam", 9.5360, 76.8820),

    City("Thodupuzha", "Idukki", 9.8950, 76.7180),
    City("Munnar", "Idukki", 10.0889, 77.0595),
    City("Kumily", "Idukki", 9.6000, 77.1600),
    City("Adimali", "Idukki", 10.0100, 76.9500),
    City("Painavu", "Idukki", 9.8500, 76.9500),

    City("Kochi", "Ernakulam", 9.9312, 76.2673),
    City("Ernakulam", "Ernakulam", 9.9816, 76.2999),
    City("Aluva", "Ernakulam", 10.1076, 76.3516),
    City("Perumbavoor", "Ernakulam", 10.1140, 76.4740),
    City("Muvattupuzha", "Ernakulam", 9.9840, 76.5780),
    City("Thrippunithura", "Ernakulam", 9.9470, 76.3500),
    City("Angamaly", "Ernakulam", 10.1960, 76.3860),
    City("North Paravur", "Ernakulam", 10.1470, 76.2270),
    City("Kothamangalam", "Ernakulam", 10.0600, 76.6300),

    City("Thrissur", "Thrissur", 10.5276, 76.2144),
    City("Chalakudy", "Thrissur", 10.3060, 76.3330),
    City("Irinjalakuda", "Thrissur", 10.3420, 76.2140),
    City("Kodungallur", "Thrissur", 10.2320, 76.1950),
    City("Guruvayur", "Thrissur", 10.5950, 76.0410),
    City("Kunnamkulam", "Thrissur", 10.6520, 76.0710),
    City("Wadakkanchery", "Thrissur", 10.6600, 76.2500),

    City("Palakkad", "Palakkad", 10.7867, 76.6548),
    City("Ottapalam", "Palakkad", 10.7700, 76.3830),
    City("Shoranur", "Palakkad", 10.7610, 76.2710),
    City("Chittur", "Palakkad", 10.7000, 76.7470),
    City("Alathur", "Palakkad", 10.6500, 76.5400),
    City("Mannarkkad", "Palakkad", 10.9900, 76.4600),
    City("Pattambi", "Palakkad", 10.8000, 76.1800),

    City("Malappuram", "Malappuram", 11.0510, 76.0711),
    City("Tirur", "Malappuram", 10.9090, 75.9210),
    City("Manjeri", "Malappuram", 11.1200, 76.1200),
    City("Perinthalmanna", "Malappuram", 10.9770, 76.2270),
    City("Ponnani", "Malappuram", 10.7770, 75.9260),
    City("Kottakkal", "Malappuram", 11.0000, 76.0000),
    City("Nilambur", "Malappuram", 11.2770, 76.2260),
    City("Kondotty", "Malappuram", 11.1500, 75.9600),

    City("Kozhikode", "Kozhikode", 11.2588, 75.7804),
    City("Vatakara", "Kozhikode", 11.6020, 75.5860),
    City("Koyilandy", "Kozhikode", 11.4390, 75.6940),
    City("Thamarassery", "Kozhikode", 11.4100, 75.9400),
    City("Feroke", "Kozhikode", 11.1800, 75.8500),
    City("Ramanattukara", "Kozhikode", 11.1900, 75.8600),

    City("Kalpetta", "Wayanad", 11.6080, 76.0830),
    City("Sulthan Bathery", "Wayanad", 11.6650, 76.2600),
    City("Mananthavady", "Wayanad", 11.8000, 76.0000),
    City("Vythiri", "Wayanad", 11.5500, 76.0400),

    City("Kannur", "Kannur", 11.8745, 75.3704),
    City("Thalassery", "Kannur", 11.7480, 75.4920),
    City("Payyanur", "Kannur", 12.1000, 75.2000),
    City("Mattannur", "Kannur", 11.9300, 75.5700),
    City("Kuthuparamba", "Kannur", 11.8300, 75.5700),
    City("Iritty", "Kannur", 11.9800, 75.6700),

    City("Kasaragod", "Kasaragod", 12.5000, 74.9900),
    City("Kanhangad", "Kasaragod", 12.3000, 75.0900),
    City("Uppala", "Kasaragod", 12.7500, 74.9000),
    City("Manjeshwar", "Kasaragod", 12.7100, 74.8800),

    // ---- Nearby cities outside Kerala ----
    City("Coimbatore", "Coimbatore", 11.0168, 76.9558, "Tamil Nadu"),
    City("Pollachi", "Coimbatore", 10.6609, 77.0085, "Tamil Nadu"),
    City("Tiruppur", "Tiruppur", 11.1085, 77.3411, "Tamil Nadu"),
    City("Erode", "Erode", 11.3410, 77.7172, "Tamil Nadu"),
    City("Salem", "Salem", 11.6643, 78.1460, "Tamil Nadu"),
    City("Madurai", "Madurai", 9.9252, 78.1198, "Tamil Nadu"),
    City("Dindigul", "Dindigul", 10.3673, 77.9803, "Tamil Nadu"),
    City("Theni", "Theni", 10.0104, 77.4768, "Tamil Nadu"),
    City("Cumbum", "Theni", 9.7347, 77.2847, "Tamil Nadu"),
    City("Bodinayakanur", "Theni", 10.0117, 77.3490, "Tamil Nadu"),
    City("Kanyakumari", "Kanyakumari", 8.0883, 77.5385, "Tamil Nadu"),
    City("Nagercoil", "Kanyakumari", 8.1833, 77.4119, "Tamil Nadu"),
    City("Tirunelveli", "Tirunelveli", 8.7139, 77.7567, "Tamil Nadu"),
    City("Thoothukudi", "Thoothukudi", 8.7642, 78.1348, "Tamil Nadu"),
    City("Tenkasi", "Tenkasi", 8.9600, 77.3152, "Tamil Nadu"),
    City("Sengottai", "Tenkasi", 8.9731, 77.2444, "Tamil Nadu"),
    City("Rajapalayam", "Virudhunagar", 9.4520, 77.5533, "Tamil Nadu"),
    City("Srivilliputhur", "Virudhunagar", 9.5120, 77.6330, "Tamil Nadu"),
    City("Virudhunagar", "Virudhunagar", 9.5875, 77.9514, "Tamil Nadu"),
    City("Rameswaram", "Ramanathapuram", 9.2885, 79.3127, "Tamil Nadu"),
    City("Ramanathapuram", "Ramanathapuram", 9.3639, 78.8395, "Tamil Nadu"),
    City("Karaikudi", "Sivaganga", 10.0661, 78.7675, "Tamil Nadu"),
    City("Tiruchirappalli", "Tiruchirappalli", 10.7905, 78.7047, "Tamil Nadu"),
    City("Ooty", "Nilgiris", 11.4102, 76.6950, "Tamil Nadu"),
    City("Coonoor", "Nilgiris", 11.3530, 76.7959, "Tamil Nadu"),
    City("Gudalur", "Nilgiris", 11.5200, 76.4900, "Tamil Nadu"),
    City("Kodaikanal", "Dindigul", 10.2381, 77.4892, "Tamil Nadu"),
    City("Hosur", "Krishnagiri", 12.7409, 77.8253, "Tamil Nadu"),
    City("Chennai", "Chennai", 13.0827, 80.2707, "Tamil Nadu"),
    City("Mangaluru", "Dakshina Kannada", 12.9141, 74.8560, "Karnataka"),
    City("Udupi", "Udupi", 13.3409, 74.7421, "Karnataka"),
    City("Bengaluru", "Bengaluru", 12.9716, 77.5946, "Karnataka"),
    City("Mysuru", "Mysuru", 12.2958, 76.6394, "Karnataka")
)

fun distanceMeters(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
    val r = 6371000.0
    val p1 = Math.toRadians(lat1)
    val p2 = Math.toRadians(lat2)
    val dp = Math.toRadians(lat2 - lat1)
    val dl = Math.toRadians(lng2 - lng1)
    val a = sin(dp / 2).pow(2.0) + cos(p1) * cos(p2) * sin(dl / 2).pow(2.0)
    return 2 * r * atan2(sqrt(a), sqrt(1 - a))
}

/** Nearest known city within [maxMeters], or null when out of coverage. */
fun nearestCity(lat: Double, lng: Double, maxMeters: Double = 30_000.0): City? {
    var best: City? = null
    var bestDistance = Double.MAX_VALUE
    for (c in CITIES) {
        val d = distanceMeters(lat, lng, c.lat, c.lng)
        if (d < bestDistance) {
            bestDistance = d
            best = c
        }
    }
    return if (bestDistance <= maxMeters) best else null
}

/**
 * The town whose centre is within [TOWN_RADIUS_M] of the fix, or null while the
 * vehicle is still in the countryside between towns. This is what makes the town
 * welcome fire at the town itself, long after the district border splash.
 */
fun townAt(lat: Double, lng: Double): City? = nearestCity(lat, lng, TOWN_RADIUS_M)

/**
 * Offline city search helper.
 * Matches the city name or district (case-insensitive), keeps one entry per name
 * and sorts alphabetically. Pure function so it can be unit tested.
 */
fun searchCities(query: String, limit: Int = 8, cities: List<City> = CITIES): List<City> {
    val q = query.trim()
    if (q.isEmpty()) return emptyList()
    return cities
        .filter { it.name.contains(q, ignoreCase = true) || it.district.contains(q, ignoreCase = true) }
        .distinctBy { it.name }
        .sortedBy { it.name }
        .take(limit)
}

/** Compass bearing (0 = north, clockwise) from point 1 to point 2. */
fun bearingDegrees(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
    val p1 = Math.toRadians(lat1)
    val p2 = Math.toRadians(lat2)
    val dl = Math.toRadians(lng2 - lng1)
    val y = sin(dl) * cos(p2)
    val x = cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl)
    return (Math.toDegrees(atan2(y, x)) + 360.0) % 360.0
}

/** Signed turn angle in degrees: negative = left, positive = right, range -180..180. */
fun relativeTurnDegrees(bearing: Double, heading: Double): Double =
    ((bearing - heading + 540.0) % 360.0) - 180.0

/** Short turn instruction relative to the direction the vehicle is facing. */
fun relativeTurnText(bearing: Double, heading: Double): String {
    val delta = relativeTurnDegrees(bearing, heading)
    val abs = kotlin.math.abs(delta)
    return when {
        abs < 12.0 -> "Straight ahead"
        abs < 60.0 -> if (delta > 0) "Bear right ${abs.toInt()}°" else "Bear left ${abs.toInt()}°"
        abs < 125.0 -> if (delta > 0) "Turn right ${abs.toInt()}°" else "Turn left ${abs.toInt()}°"
        else -> if (delta > 0) "Turn back right" else "Turn back left"
    }
}

// ---------- Visited city storage ----------
fun saveVisitedCity(c: android.content.Context, city: City) {
    val sp = Prefs.sp(c)
    val raw = sp.getString("visited", "") ?: ""
    val stamp = java.text.SimpleDateFormat("dd MMM HH:mm", java.util.Locale.US)
        .format(java.util.Date())
    val lines = raw.split("\n").filter { it.isNotBlank() }.toMutableList()
    lines.removeAll { it.startsWith(city.name + "|") }
    lines.add(0, "${city.name}|${city.district}|$stamp")
    sp.edit().putString("visited", lines.take(60).joinToString("\n")).apply()
}

data class VisitedCity(val name: String, val district: String, val whenText: String)

fun readVisitedCities(c: Context): List<VisitedCity> {
    val raw = Prefs.sp(c).getString("visited", "") ?: ""
    return raw.split("\n").filter { it.isNotBlank() }.mapNotNull { line ->
        val parts = line.split("|")
        if (parts.size >= 3) VisitedCity(parts[0], parts[1], parts[2]) else null
    }
}

// ---------- Today's route (used by the home-arrival animation) ----------
private const val TRIP_ROUTE_KEY = "trip_route"
private const val TRIP_ROUTE_MAX = 24

/** Records a visited city in chronological order, without repeating the last one. */
fun recordTripPlace(c: Context, name: String) {
    val clean = name.trim()
    if (clean.isEmpty()) return
    val sp = Prefs.sp(c)
    val lines = (sp.getString(TRIP_ROUTE_KEY, "") ?: "")
        .split("\n")
        .filter { it.isNotBlank() }
    if (lines.lastOrNull()?.substringAfter('|', "")?.equals(clean, ignoreCase = true) == true) return
    val stamp = System.currentTimeMillis()
    val out = (lines + "$stamp|$clean").takeLast(TRIP_ROUTE_MAX).joinToString("\n")
    sp.edit().putString(TRIP_ROUTE_KEY, out).apply()
}

/** Today's visited places, oldest first. Anything saved before 12:00 AM is ignored. */
fun readTripPlaces(c: Context): List<String> {
    val cutoff = startOfLocalDay(System.currentTimeMillis())
    return (Prefs.sp(c).getString(TRIP_ROUTE_KEY, "") ?: "")
        .split("\n")
        .filter { it.isNotBlank() }
        .mapNotNull { line ->
            val parts = line.split("|", limit = 2)
            val at = parts[0].toLongOrNull() ?: return@mapNotNull null
            val name = parts.getOrNull(1)?.trim().orEmpty()
            if (at >= cutoff && name.isNotEmpty()) name else null
        }
}

fun clearTripPlaces(c: Context) {
    Prefs.sp(c).edit().remove(TRIP_ROUTE_KEY).apply()
}
