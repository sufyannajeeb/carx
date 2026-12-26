package com.example.carxx

import android.content.Context
import android.location.Location
import com.example.carxx.Districts.at
import kotlin.math.abs

/**
 * Persists the last real GPS/network fix so a cold auto-launch can show the
 * current place immediately, instead of sitting on "SEARCHING..." until the
 * head unit's GPS chip finishes its cold satellite acquisition.
 */
object CachedFix {

    private const val PREFIX = "cached_fix_"
    private const val MAX_AGE_MS = 12 * 60 * 60_000L

    fun save(c: Context, loc: Location) {
        val lat = loc.latitude
        val lng = loc.longitude
        if (!valid(lat, lng) || loc.time <= 0L) return
        Prefs.sp(c).edit()
            .putFloat(PREFIX + "lat", lat.toFloat())
            .putFloat(PREFIX + "lng", lng.toFloat())
            .putLong(PREFIX + "time", loc.time)
            .putFloat(PREFIX + "acc", loc.accuracy)
            .putFloat(PREFIX + "alt", loc.altitude.toFloat())
            .putFloat(PREFIX + "bearing", loc.bearing)
            .putFloat(PREFIX + "speed", loc.speed)
            .putString(PREFIX + "provider", loc.provider ?: "")
            .apply()
    }

    fun load(c: Context, maxAgeMs: Long = MAX_AGE_MS): Location? {
        val sp = Prefs.sp(c)
        val time = sp.getLong(PREFIX + "time", 0L)
        if (time <= 0L) return null
        val now = System.currentTimeMillis()
        if (now - time > maxAgeMs || time - now > 60_000L) return null
        val lat = sp.getFloat(PREFIX + "lat", Float.NaN).toDouble()
        val lng = sp.getFloat(PREFIX + "lng", Float.NaN).toDouble()
        if (!valid(lat, lng)) return null

        return Location(sp.getString(PREFIX + "provider", "cached") ?: "cached").apply {
            this.latitude = lat
            this.longitude = lng
            this.time = time
            this.accuracy = sp.getFloat(PREFIX + "acc", 0f)
            this.altitude = sp.getFloat(PREFIX + "alt", 0f).toDouble()
            this.bearing = sp.getFloat(PREFIX + "bearing", 0f)
            this.speed = sp.getFloat(PREFIX + "speed", 0f)
        }
    }

    private fun valid(lat: Double, lng: Double): Boolean =
        lat.isFinite() && lng.isFinite() &&
            lat in -90.0..90.0 && lng in -180.0..180.0 &&
            !(abs(lat) < 0.0001 && abs(lng) < 0.0001)
}

/**
 * Populates the shared dashboard state from the last saved fix without raising
 * any arrival banner or touching trip/speed calculations. Called before the
 * service starts so the dashboard and mini dashboard never show "SEARCHING..."
 * during auto-start.
 */
fun DriveState.restoreCachedFix(c: Context): Location? {
    val loc = CachedFix.load(c) ?: return null
    // Never let an older cache overwrite a newer live fix.
    if (hasFix && lastFixAt >= loc.time) return null

    Localities.load(c)
    Districts.load(c)
    val city = nearestCity(loc.latitude, loc.longitude)
    val area = Districts.at(loc.latitude, loc.longitude)

    lat = loc.latitude
    lng = loc.longitude
    accuracyM = if (loc.hasAccuracy()) loc.accuracy else 0f
    altitudeM = if (loc.hasAltitude()) loc.altitude else 0.0
    if (loc.hasBearing()) bearingDeg = ((loc.bearing % 360f) + 360f) % 360f
    hasFix = true
    lastFixAt = loc.time
    currentCity = city
    currentPlace = Localities.nearest(loc.latitude, loc.longitude)
    currentDistrict = area?.district ?: city?.district
    currentState = area?.state ?: city?.state
    homeDistanceM = distanceMeters(loc.latitude, loc.longitude, HOME_LAT, HOME_LNG)
    return loc
}
