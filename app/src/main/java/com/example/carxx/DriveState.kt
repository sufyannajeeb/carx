package com.example.carxx

// ---------- Live driving data shared between the service and the dashboard ----------
object DriveState {
    @Volatile var speedKmh = 0f
    @Volatile var altitudeM = 0.0
    @Volatile var lat = 0.0
    @Volatile var lng = 0.0
    @Volatile var accuracyM = 0f
    @Volatile var bearingDeg = 0f
    @Volatile var hasFix = false
    @Volatile var lastFixAt = 0L

    @Volatile var tripKm = 0.0
    @Volatile var tripSeconds = 0L
    @Volatile var tripStartedAt = 0L
    @Volatile var moving = false
    @Volatile var homeDistanceM = -1.0
    @Volatile var currentCity: City? = null

    /** Small place name shown on the dashboard (no banner is raised for it). */
    @Volatile var currentPlace: Place? = null
    @Volatile var serviceRunning = false

    /** True while MainActivity is on screen; used to avoid re-opening it. */
    @Volatile var dashboardVisible = false

    /** True while the full-screen welcome video owns the screen. */
    @Volatile var welcomeVisible = false

    /** True while the full-screen city splash is drawn over other apps. */
    @Volatile var citySplashVisible = false

    val avgKmh: Float
        get() = if (tripSeconds > 5) (tripKm / (tripSeconds / 3600.0)).toFloat() else 0f

    /** Minutes left before the 24-hour trip window resets, or -1 when unknown. */
    val tripMinutesLeft: Long
        get() {
            if (tripStartedAt <= 0L) return -1
            val left = tripStartedAt + RETENTION_MS - System.currentTimeMillis()
            return (left / 60_000L).coerceAtLeast(0L)
        }

    fun resetTrip() {
        tripKm = 0.0
        tripSeconds = 0L
        tripStartedAt = System.currentTimeMillis()
        moving = false
    }
}
