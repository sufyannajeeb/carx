package com.example.carxx

import kotlin.math.roundToInt

/** Short human distance: metres below 1 km, otherwise one decimal of a km. */
fun formatKm(km: Double): String =
    if (km < 1.0) "${(km * 1000).roundToInt()} m" else String.format(java.util.Locale.US, "%.1f km", km)

/** Trip / travel clock: m:ss below an hour, h:mm:ss above. */
fun formatClock(totalSeconds: Long): String {
    val s = totalSeconds.coerceAtLeast(0)
    val h = s / 3600
    val m = (s % 3600) / 60
    val sec = s % 60
    return if (h > 0) String.format(java.util.Locale.US, "%d:%02d:%02d", h, m, sec)
    else String.format(java.util.Locale.US, "%d:%02d", m, sec)
}
