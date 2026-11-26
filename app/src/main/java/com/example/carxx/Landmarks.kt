package com.example.carxx

/**
 * A place that gets its own arrival welcome, separate from the city/town system.
 *
 * Airports and tourist spots are not necessarily the nearest city, so they are
 * checked by their own coordinates. Each one can also have its own locally saved
 * welcome clip (assigned from the WELCOME VIDEO page).
 */
enum class LandmarkKind { AIRPORT, SPOT }

data class Landmark(
    val id: String,
    val name: String,
    val label: String,
    val kind: LandmarkKind,
    val lat: Double,
    val lng: Double,
    val radiusM: Double,
    val subtitle: String
)

val LANDMARKS: List<Landmark> = listOf(
    // ---- Airports ----
    Landmark(
        id = "cochin_airport",
        name = "COCHIN INTERNATIONAL AIRPORT",
        label = "Cochin International Airport (COK)",
        kind = LandmarkKind.AIRPORT,
        lat = 10.151994,
        lng = 76.401906,
        radiusM = 4_000.0,
        subtitle = "NEDEMBASERY • KERALA\nWELCOME ABOARD"
    ),
    Landmark(
        id = "trivandrum_airport",
        name = "TRIVANDRUM INTERNATIONAL AIRPORT",
        label = "Trivandrum International Airport (TRV)",
        kind = LandmarkKind.AIRPORT,
        lat = 8.482120,
        lng = 76.920097,
        radiusM = 4_000.0,
        subtitle = "THIRUVANANTHAPURAM • KERALA\nHAVE A SAFE FLIGHT"
    ),

    // ---- Hill stations requested by the driver ----
    Landmark(
        id = "munnar",
        name = "MUNNAR",
        label = "Munnar",
        kind = LandmarkKind.SPOT,
        lat = 10.0889,
        lng = 77.0595,
        radiusM = 3_500.0,
        subtitle = "IDUKKI • KERALA\nENJOY THE TEA GARDENS"
    ),
    Landmark(
        id = "wagamon",
        name = "WAGAMON",
        label = "Wagamon / Vagamon",
        kind = LandmarkKind.SPOT,
        lat = 9.686181,
        lng = 76.905229,
        radiusM = 3_000.0,
        subtitle = "IDUKKI • KERALA\nHILLS, MISTS & TEA PLANTATIONS"
    ),
    Landmark(
        id = "valparai",
        name = "VALPARAI",
        label = "Valparai",
        kind = LandmarkKind.SPOT,
        lat = 10.326910,
        lng = 76.951160,
        radiusM = 3_500.0,
        subtitle = "COIMBATORE • TAMIL NADU\nANAIMALAI HILLS"
    ),
    Landmark(
        id = "ooty",
        name = "OOTY",
        label = "Ooty / Udhagamandalam",
        kind = LandmarkKind.SPOT,
        lat = 11.4102,
        lng = 76.6950,
        radiusM = 4_000.0,
        subtitle = "NILGIRIS • TAMIL NADU\nTHE QUEEN OF HILL STATIONS"
    ),

    // ---- Other major Kerala / nearby spots ----
    Landmark(
        id = "kodaikanal",
        name = "KODAIKANAL",
        label = "Kodaikanal",
        kind = LandmarkKind.SPOT,
        lat = 10.2381,
        lng = 77.4892,
        radiusM = 3_500.0,
        subtitle = "DINDIGUL • TAMIL NADU\nTHE PRINCESS OF HILL STATIONS"
    ),
    Landmark(
        id = "wayanad",
        name = "WAYANAD",
        label = "Wayanad (Kalpetta)",
        kind = LandmarkKind.SPOT,
        lat = 11.6080,
        lng = 76.0830,
        radiusM = 5_000.0,
        subtitle = "KERALA\nSPICE GARDENS & WATERFALLS"
    ),
    Landmark(
        id = "thekkady",
        name = "THEKKADY",
        label = "Thekkady / Kumily",
        kind = LandmarkKind.SPOT,
        lat = 9.6000,
        lng = 77.1600,
        radiusM = 3_000.0,
        subtitle = "IDUKKI • KERALA\nPERIYAR WILDLIFE SANCTUARY"
    ),
    Landmark(
        id = "alleppey",
        name = "ALLEPPEY",
        label = "Alleppey / Alappuzha",
        kind = LandmarkKind.SPOT,
        lat = 9.4981,
        lng = 76.3388,
        radiusM = 3_000.0,
        subtitle = "KERALA\nBACKWATERS & HOUSEBOATS"
    ),
    Landmark(
        id = "varkala",
        name = "VARKALA",
        label = "Varkala",
        kind = LandmarkKind.SPOT,
        lat = 8.7330,
        lng = 76.7160,
        radiusM = 2_500.0,
        subtitle = "THIRUVANANTHAPURAM • KERALA\nCLIFFS BY THE ARABIAN SEA"
    ),
    Landmark(
        id = "kovalam",
        name = "KOVALAM",
        label = "Kovalam",
        kind = LandmarkKind.SPOT,
        lat = 8.3988,
        lng = 76.9780,
        radiusM = 2_500.0,
        subtitle = "THIRUVANANTHAPURAM • KERALA\nLIGHTHOUSE BEACH"
    ),
    Landmark(
        id = "kanyakumari",
        name = "KANYAKUMARI",
        label = "Kanyakumari",
        kind = LandmarkKind.SPOT,
        lat = 8.0883,
        lng = 77.5385,
        radiusM = 3_000.0,
        subtitle = "TAMIL NADU\nWHERE THREE SEAS MEET"
    )
)

/** Must travel this far past a landmark before it can welcome again. */
fun Landmark.exitRadiusM(): Double = radiusM + 1_200.0

/** Shared preference keys for a place's optional clip; null means the main video. */
fun videoPrefKey(landmarkId: String?): String =
    if (landmarkId == null) "video_uri" else "place_video_${landmarkId}_uri"

fun videoLabelPrefKey(landmarkId: String?): String =
    if (landmarkId == null) "video_label" else "place_video_${landmarkId}_label"

fun videoFilePrefix(landmarkId: String?): String =
    if (landmarkId == null) "welcome_video" else "place_video_${landmarkId}_"

/** Nearest landmark inside its own arrival radius, or null when away from all of them. */
fun landmarkAt(lat: Double, lng: Double, landmarks: List<Landmark> = LANDMARKS): Landmark? =
    landmarks
        .map { it to distanceMeters(lat, lng, it.lat, it.lng) }
        .filter { (lm, d) -> d <= lm.radiusM }
        .minByOrNull { it.second }
        ?.first
