package com.example.carxx

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable

import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.OpenableColumns
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Space
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

// ---------- App page themes ----------
const val PREF_THEME = "app_theme"

data class AppTheme(
    val key: String,
    val name: String,
    val bgTop: Int,
    val bgMid: Int,
    val bgBottom: Int,
    val cardTop: Int,
    val cardBottom: Int,
    val cardStroke: Int,
    val accent: Int,
    val accent2: Int,
    val text: Int,
    val muted: Int,
    val input: Int,
    val inputStroke: Int
)

val APP_THEMES = listOf(
    AppTheme("teal", "Teal (Default)", 0xFF071018.toInt(), 0xFF0B1B28.toInt(), 0xFF050B12.toInt(), 0xFF152134.toInt(), 0xFF0F1826.toInt(), 0xFF243550.toInt(), 0xFF35E0C4.toInt(), 0xFF3B82F6.toInt(), 0xFFE8F6F4.toInt(), 0xFF8FA6BF.toInt(), 0xFF0B1522.toInt(), 0xFF2A4058.toInt()),
    AppTheme("ocean", "Ocean Blue", 0xFF06121E.toInt(), 0xFF0A1E33.toInt(), 0xFF040B14.toInt(), 0xFF12263F.toInt(), 0xFF0D1B2E.toInt(), 0xFF244567.toInt(), 0xFF38BDF8.toInt(), 0xFF6366F1.toInt(), 0xFFEAF6FF.toInt(), 0xFF8FB3CF.toInt(), 0xFF0A1626.toInt(), 0xFF2B4A66.toInt()),
    AppTheme("amber", "Amber", 0xFF171005.toInt(), 0xFF241806.toInt(), 0xFF0E0A04.toInt(), 0xFF2E2210.toInt(), 0xFF20180C.toInt(), 0xFF4A3820.toInt(), 0xFFFFC66D.toInt(), 0xFFF97316.toInt(), 0xFFFFF5E6.toInt(), 0xFFC8A97A.toInt(), 0xFF1C140A.toInt(), 0xFF4A3820.toInt()),
    AppTheme("purple", "Purple", 0xFF100A1A.toInt(), 0xFF1A1028.toInt(), 0xFF0A0612.toInt(), 0xFF24183A.toInt(), 0xFF1A122B.toInt(), 0xFF3D2A5C.toInt(), 0xFFC084FC.toInt(), 0xFF6366F1.toInt(), 0xFFF4ECFF.toInt(), 0xFFB39DCC.toInt(), 0xFF160F22.toInt(), 0xFF3D2A5C.toInt()),
    AppTheme("green", "Emerald", 0xFF06140E.toInt(), 0xFF0A2017.toInt(), 0xFF040D0A.toInt(), 0xFF112C22.toInt(), 0xFF0C2019.toInt(), 0xFF245040.toInt(), 0xFF34D399.toInt(), 0xFF22C55E.toInt(), 0xFFE9FFF6.toInt(), 0xFF8FC7AE.toInt(), 0xFF091912.toInt(), 0xFF245040.toInt()),
    AppTheme("rose", "Rose", 0xFF1A0A10.toInt(), 0xFF281017.toInt(), 0xFF12070B.toInt(), 0xFF331824.toInt(), 0xFF26121B.toInt(), 0xFF5C2A40.toInt(), 0xFFFB7185.toInt(), 0xFFF43F5E.toInt(), 0xFFFFF0F4.toInt(), 0xFFD0A0AE.toInt(), 0xFF1E0E16.toInt(), 0xFF5C2A40.toInt()),
    AppTheme("mono", "Black & Grey", 0xFF000000.toInt(), 0xFF0A0A0A.toInt(), 0xFF000000.toInt(), 0xFF161616.toInt(), 0xFF0D0D0D.toInt(), 0xFF3A3A3A.toInt(), 0xFFC8C8C8.toInt(), 0xFF8A8A8A.toInt(), 0xFFF2F2F2.toInt(), 0xFF9E9E9E.toInt(), 0xFF121212.toInt(), 0xFF3A3A3A.toInt()),
    AppTheme("night", "Night (Auto 7 PM)", 0xFF03050D.toInt(), 0xFF0A1024.toInt(), 0xFF02040A.toInt(), 0xFF101830.toInt(), 0xFF0A1020.toInt(), 0xFF263258.toInt(), 0xFFA5B4FC.toInt(), 0xFF7DD3FC.toInt(), 0xFFE8EEFF.toInt(), 0xFF8E9EC6.toInt(), 0xFF070C1B.toInt(), 0xFF2B3A66.toInt())
)

private var liveMainActivity: MainActivity? = null
private var currentTheme: AppTheme = APP_THEMES[0]

const val PREF_AUTO_NIGHT_THEME = "auto_night_theme"
const val PREF_THEME_BEFORE_NIGHT = "theme_before_night"
const val PREF_EVENING_BANNER_DAY = "evening_banner_day"
const val PREF_AUTO_NIGHT_APPLIED = "auto_night_applied_period"
const val NIGHT_THEME_KEY = "night"
private const val EVENING_START_HOUR = 19
private const val MORNING_START_HOUR = 6

/**
 * Identifies the current 7 PM -> 6 AM night block (by its evening date) or the
 * current daytime period. Auto-night only acts when this value changes, so a
 * theme chosen by the driver is never overwritten on HOME / app resume.
 */
fun autoNightPeriodKey(now: Calendar = Calendar.getInstance()): String {
    val hour = now.get(Calendar.HOUR_OF_DAY)
    val dayKey = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(now.time)
    if (hour >= EVENING_START_HOUR) return "night:$dayKey"
    if (hour < MORNING_START_HOUR) {
        val evening = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -1) }
        return "night:" + SimpleDateFormat("yyyy-MM-dd", Locale.US).format(evening.time)
    }
    return "day:$dayKey"
}

fun isAutoNightThemeEnabled(c: android.content.Context): Boolean =
    Prefs.sp(c).getBoolean(PREF_AUTO_NIGHT_THEME, true)

/**
 * At 7 PM switches to the deep Night theme and shows the evening banner once
 * that day; at 6 AM restores whatever theme the driver had chosen before.
 * Called by the service, keep-alive alarm and dashboard so it works whether or
 * not carx is open when the clock crosses 19:00.
 */
fun checkEveningTheme(c: android.content.Context, showBanner: Boolean = true): Boolean {
    if (!isAutoNightThemeEnabled(c)) return false
    val now = Calendar.getInstance()
    val hour = now.get(Calendar.HOUR_OF_DAY)
    val dayKey = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(now.time)
    val period = autoNightPeriodKey(now)
    val sp = Prefs.sp(c)
    val applied = sp.getString(PREF_AUTO_NIGHT_APPLIED, "") ?: ""
    val current = sp.getString(PREF_THEME, "teal") ?: "teal"
    val nightHours = period.startsWith("night:")

    if (nightHours) {
        // Only switch once when the 7 PM window begins. A theme the driver picks
        // later is kept until the next 7 PM / 6 AM boundary.
        if (applied != period) {
            if (current != NIGHT_THEME_KEY) {
                sp.edit()
                    .putString(PREF_THEME_BEFORE_NIGHT, current)
                    .putString(PREF_THEME, NIGHT_THEME_KEY)
                    .putString(PREF_AUTO_NIGHT_APPLIED, period)
                    .apply()
                applyAppTheme(c)
                liveMainActivity?.refreshTheme()
                logEvent(c, "7 PM NIGHT THEME ON")
            } else {
                sp.edit().putString(PREF_AUTO_NIGHT_APPLIED, period).apply()
            }
        }
        if (showBanner && hour in EVENING_START_HOUR..(EVENING_START_HOUR + 1) &&
            sp.getString(PREF_EVENING_BANNER_DAY, "") != dayKey
        ) {
            val shown = PlaceBanner(c).showEveningTheme()
            if (shown) sp.edit().putString(PREF_EVENING_BANNER_DAY, dayKey).apply()
            return shown
        }
        return false
    }

    // Daytime: restore the saved theme only when leaving a night period.
    if (current == NIGHT_THEME_KEY && applied.startsWith("night:")) {
        val restore = sp.getString(PREF_THEME_BEFORE_NIGHT, "teal") ?: "teal"
        sp.edit()
            .putString(PREF_THEME, restore)
            .putString(PREF_AUTO_NIGHT_APPLIED, period)
            .apply()
        applyAppTheme(c)
        liveMainActivity?.refreshTheme()
        logEvent(c, "MORNING THEME RESTORED ($restore)")
    } else if (applied != period) {
        sp.edit().putString(PREF_AUTO_NIGHT_APPLIED, period).apply()
    }
    return false
}

private var C_BG_TOP = currentTheme.bgTop
private var C_BG_MID = currentTheme.bgMid
private var C_BG_BOTTOM = currentTheme.bgBottom
private var C_CARD_TOP = currentTheme.cardTop
private var C_CARD_BOTTOM = currentTheme.cardBottom
private var C_CARD_STROKE = currentTheme.cardStroke
private var C_TEAL = currentTheme.accent
private var C_BLUE = currentTheme.accent2
private var C_TEXT = currentTheme.text
private var C_MUTED = currentTheme.muted
private val C_DANGER = 0xFFFF8A8A.toInt()
private val C_ON_ACCENT = 0xFF04121A.toInt()
private var C_INPUT = currentTheme.input
private var C_INPUT_STROKE = currentTheme.inputStroke

/** Read-only palette access for the custom views and the floating overlay. */
internal fun activeTheme(): AppTheme = currentTheme

/** Color with a new alpha channel, derived from the active palette. */
internal fun alphaColor(color: Int, alpha: Int): Int =
    Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))

/** Blend two palette colors; [bWeight] is how much of [b] to keep. */
internal fun mixColors(a: Int, b: Int, bWeight: Float): Int {
    val t = bWeight.coerceIn(0f, 1f)
    val s = 1f - t
    return Color.argb(
        (Color.alpha(a) * s + Color.alpha(b) * t).roundToInt(),
        (Color.red(a) * s + Color.red(b) * t).roundToInt(),
        (Color.green(a) * s + Color.green(b) * t).roundToInt(),
        (Color.blue(a) * s + Color.blue(b) * t).roundToInt()
    )
}

fun applyAppTheme(context: android.content.Context) {
    val key = Prefs.sp(context).getString(PREF_THEME, "teal") ?: "teal"
    currentTheme = APP_THEMES.firstOrNull { it.key == key } ?: APP_THEMES[0]
    C_BG_TOP = currentTheme.bgTop
    C_BG_MID = currentTheme.bgMid
    C_BG_BOTTOM = currentTheme.bgBottom
    C_CARD_TOP = currentTheme.cardTop
    C_CARD_BOTTOM = currentTheme.cardBottom
    C_CARD_STROKE = currentTheme.cardStroke
    C_TEAL = currentTheme.accent
    C_BLUE = currentTheme.accent2
    C_TEXT = currentTheme.text
    C_MUTED = currentTheme.muted
    C_INPUT = currentTheme.input
    C_INPUT_STROKE = currentTheme.inputStroke
}

// ---------- Main UI ----------
class MainActivity : Activity() {

    private val PICK_VIDEO = 11
    private val REQ_LOC = 12
    private val REQ_NOTIF = 13

    /** Optional home-screen entry so Android itself opens carx on boot. */
    private val HOME_ALIAS = ComponentName("com.example.carxx", "com.example.carxx.LauncherAlias")

    private lateinit var content: FrameLayout
    private lateinit var navContainer: LinearLayout
    private var selected = 0

    /** Sidebar pages in visit order, so the physical Back button can walk back. */
    private val pageHistory = mutableListOf(0)

    /**
     * The welcome video is checked only once for a fresh activity launch.
     * Returning from the reverse camera or another app resumes this same
     * activity, so no video is replayed. A full close + reopen creates a new
     * activity (and the flag is set again).
     */
    private var welcomeDueThisLaunch = false

    /** Set when a boot/wake auto-open reuses this activity instead of recreating it. */
    private var welcomeDueFromWake = false

    /** Starts the video only after the dashboard has been built and drawn. */
    private var pendingWelcome: (() -> Unit)? = null
    private val welcomeStarter = Runnable {
        val start = pendingWelcome
        pendingWelcome = null
        start?.invoke()
    }

    /** Unregisters the Android 16 predictive-Back callback when the activity dies. */
    private var unregisterBack: (() -> Unit)? = null

    private val ui = Handler(Looper.getMainLooper())
    private var gauge: SpeedGaugeView? = null
    private var compass: CompassView? = null
    private var mediaCard: NowPlayingCard? = null

    private val mediaRefresh: () -> Unit = {
        mediaCard?.let { it.update(CarxMedia.snapshot(this)) }
        Unit
    }

    private var altitudeValue: TextView? = null
    private var distanceValue: TextView? = null
    private var durationValue: TextView? = null
    private var avgValue: TextView? = null
    private var gpsValue: TextView? = null
    private var cityValue: TextView? = null
    private var districtValue: TextView? = null
    private var coordsValue: TextView? = null
    private var accuracyValue: TextView? = null
    private var lastFixValue: TextView? = null
    private var homeDistanceValue: TextView? = null
    private var homeStatusValue: TextView? = null
    private var dashCityValue: TextView? = null
    private var dashDistrictValue: TextView? = null
    private var clockValue: TextView? = null
    private var tripWindowValue: TextView? = null
    private var majorCityValue: TextView? = null

    // Mileage page
    private var litresInput: EditText? = null
    private var kmInput: EditText? = null
    private var mileageResult: TextView? = null
    private var mileagePendingValue: TextView? = null
    private var lastSavedResult: String? = null


    private val ticker = object : Runnable {
        override fun run() {
            updateLiveViews()
            ui.postDelayed(this, 500)
        }
    }

    private fun updateLiveViews() {
        gauge?.speedKmh = DriveState.speedKmh
        // Compass follows GPS movement direction (no magnetometer required).
        compass?.azimuth = DriveState.bearingDeg
        mediaCard?.update(CarxMedia.snapshot(this))
        clockValue?.setIfChanged(
            SimpleDateFormat("h:mm:ss a", Locale.US).format(Date())
        )

        altitudeValue?.setIfChanged(
            if (DriveState.hasFix) String.format(Locale.US, "%.0f", DriveState.altitudeM) else "—"
        )
        distanceValue?.setIfChanged(String.format(Locale.US, "%.1f", DriveState.tripKm))
        durationValue?.setIfChanged(formatDuration(DriveState.tripSeconds))
        avgValue?.setIfChanged(String.format(Locale.US, "%.0f", DriveState.avgKmh))

        gpsValue?.setIfChanged(
            if (DriveState.hasFix) {
                "GPS fixed • ±${DriveState.accuracyM.roundToInt()} m"
            } else {
                "Waiting for GPS fix"
            }
        )

        val city = DriveState.currentCity
        cityValue?.setIfChanged(localityHeadline())
        districtValue?.setIfChanged(localityContext())
        majorCityValue?.setIfChanged(when {
            city == null -> "—"
            !DriveState.hasFix -> city.name
            else -> "${city.name} • " + formatKm(
                distanceMeters(DriveState.lat, DriveState.lng, city.lat, city.lng) / 1000.0
            ) + " away"
        })

        coordsValue?.setIfChanged(
            if (DriveState.hasFix) {
                String.format(Locale.US, "%.6f, %.6f", DriveState.lat, DriveState.lng)
            } else "—"
        )

        accuracyValue?.setIfChanged(
            if (DriveState.hasFix) "±${DriveState.accuracyM.roundToInt()} m" else "—"
        )

        lastFixValue?.setIfChanged(when {
            DriveState.lastFixAt <= 0L -> "No fix yet"
            else -> {
                val secs = ((System.currentTimeMillis() - DriveState.lastFixAt) / 1000L)
                    .coerceAtLeast(0L)
                if (secs < 60) "$secs s ago" else "${secs / 60} min ago"
            }
        })

        val homeDistance = DriveState.homeDistanceM
        homeDistanceValue?.setIfChanged(
            if (homeDistance >= 0) {
                if (homeDistance < 1000) "${homeDistance.roundToInt()} m"
                else String.format(Locale.US, "%.1f km", homeDistance / 1000.0)
            } else "—"
        )

        homeStatusValue?.setIfChanged(when {
            homeDistance < 0 -> "Waiting for GPS"
            homeDistance <= HOME_RADIUS_M.toDouble() -> "AT HOME"
            else -> "Away from home"
        })

        dashCityValue?.setIfChanged(localityHeadline())
        dashDistrictValue?.setIfChanged(localityContext())

        val minutesLeft = DriveState.tripMinutesLeft
        tripWindowValue?.setIfChanged(when {
            minutesLeft < 0 -> ""
            minutesLeft >= 60 -> "Trip resets in ${minutesLeft / 60} h ${minutesLeft % 60} m"
            else -> "Trip resets in $minutesLeft min"
        })
    }

    /** Big place name: the small locality when known, otherwise the major city. */
    private fun localityHeadline(): String {
        val city = DriveState.currentCity
        val place = DriveState.currentPlace
        return (place?.name ?: city?.name)?.uppercase() ?: "SEARCHING…"
    }

    /** "Near Changanassery • Kottayam district • Kerala", always title case for readability. */
    private fun localityContext(): String {
        val stateName = DriveState.currentState?.takeIf { it.isNotBlank() }
        val state = if (stateName.isNullOrBlank()) "" else " • $stateName"
        val city = DriveState.currentCity
        if (city == null) {
            val district = DriveState.currentDistrict
            return when {
                !district.isNullOrBlank() -> "$district district$state"
                DriveState.currentPlace != null -> "Local area • offline GPS"
                else -> "Detecting place offline from GPS"
            }
        }
        val place = DriveState.currentPlace
        val homeTown = if (city.name == HOMETOWN) " • Home town" else ""
        val district = DriveState.currentDistrict ?: city.district
        val resolvedState = stateName ?: city.state
        val resolvedStateText = if (resolvedState.isNotBlank()) " • $resolvedState" else ""
        return if (place != null && !place.name.equals(city.name, ignoreCase = true)) {
            "Near ${city.name} • $district district$resolvedStateText$homeTown"
        } else {
            "$district district$resolvedStateText$homeTown"
        }
    }

    /** Avoids needless re-layout and accessibility churn on a 500 ms tick. */
    private fun TextView.setIfChanged(value: String) {
        if (text?.toString() != value) text = value
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private var rootView: LinearLayout? = null
    private var headerView: View? = null

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        liveMainActivity = this
        if (isHomeIntent(intent) && isCarxLauncherModeEnabled(this) && DriveState.dashboardWasShownThisProcess) {
            launchRealSystemHome(this)
            finish()
            return
        }
        val homeBootLaunch = isHomeIntent(intent) && isCarxLauncherModeEnabled(this) && b == null
        val autoWakeIntent = intent?.getBooleanExtra(EXTRA_AUTO_WAKE, false) == true
        if (homeBootLaunch || autoWakeIntent) {
            markAutoLaunch(this, if (homeBootLaunch) "HOME BOOT" else "AUTO WAKE")
        }
        unregisterBack = registerCarxBack { handleBack() }
        applyAppTheme(this)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(C_BG_TOP, C_BG_MID, C_BG_BOTTOM)
            )
        }
        rootView = root
        root.setOnApplyWindowInsetsListener { v, insets ->
            @Suppress("DEPRECATION")
            v.setPadding(
                insets.systemWindowInsetLeft,
                insets.systemWindowInsetTop,
                insets.systemWindowInsetRight,
                insets.systemWindowInsetBottom
            )
            insets
        }

        headerView = buildHeader().also {
            root.addView(it, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }

        val body = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(16), dp(6), dp(16), dp(16))
        }

        navContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val screenWidthDp = resources.displayMetrics.widthPixels / resources.displayMetrics.density
        val navWidth = if (screenWidthDp < 760f) 176 else 220
        body.addView(navContainer, LinearLayout.LayoutParams(dp(navWidth), MATCH_PARENT))

        content = FrameLayout(this)
        body.addView(content, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f).apply {
            marginStart = dp(18)
        })

        root.addView(body, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        setContentView(root)

        // Remember the current boot so a later reboot is detectable even when the
        // system never delivers BOOT_COMPLETED to us.
        if (!Prefs.sp(this).contains("boot_count_seen")) recordBootCount(this)

        // A null savedInstanceState means this is a fresh app open. An activity
        // recreated by the system after a kill must not replay the video.
        welcomeDueThisLaunch = b == null
        welcomeDueFromWake = autoWakeIntent || homeBootLaunch

        // Show the last known place immediately on auto-launch instead of
        // "SEARCHING..." while the head unit's GPS chip acquires satellites.
        DriveState.restoreCachedFix(this)?.let { cached ->
            logEvent(this, "GPS cached fix restored (${((System.currentTimeMillis() - cached.time) / 1000L).coerceAtLeast(0L)}s old)")
        }

        applyHomeAlias()
        buildNav()
        pageHistory.clear()
        pageHistory.add(0)
        select(0)
    }

    /**
     * A palette change has to reach every view, not only the page body: the header
     * and the sidebar are built from color snapshots, so they are rebuilt here too.
     */
    internal fun refreshTheme() {
        val root = rootView ?: return
        root.background = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(C_BG_TOP, C_BG_MID, C_BG_BOTTOM)
        )
        headerView?.let { root.removeView(it) }
        headerView = buildHeader()
        root.addView(headerView, 0, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        select(selected)
    }

    /**
     * A boot/wake launch uses CLEAR_TOP + SINGLE_TOP. If MainActivity is already
     * alive, Android calls this instead of onCreate(), so flag the video here.
     */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (isHomeIntent(intent) && isCarxLauncherModeEnabled(this)) {
            if (DriveState.dashboardWasShownThisProcess) {
                // HOME button pressed while carx is the launcher: hand off to real system launcher.
                launchRealSystemHome(this)
                return
            }
            // Fresh HOME launch (boot) - treat as auto wake.
            markAutoLaunch(this, "HOME BOOT")
            welcomeDueFromWake = true
            return
        }
        if (intent.getBooleanExtra(EXTRA_AUTO_WAKE, false)) {
            markAutoLaunch(this, "AUTO WAKE")
            welcomeDueFromWake = true
        }
    }

    override fun onResume() {
        super.onResume()
        if (!::content.isInitialized) return
        checkEveningTheme(this)
        DriveState.dashboardVisible = true
        DriveState.dashboardWasShownThisProcess = true
        markDashboardForeground(this)
        scheduleDisplayWakeCheck(this, 20_000L)
        // The driver has come back, so auto-opening is allowed again.
        DriveState.userLeftApp = false
        // Build the dashboard, start GPS and draw the live UI first. The welcome
        // video is then played over the ready dashboard and returns to it after 5 s.
        select(selected)
        startServiceSafely(Intent(this, TripService::class.java).putExtra("mini_reopen", true))
        CarxMedia.addListener(mediaRefresh)
        CarxMedia.refreshIfNeeded(this)
        ui.removeCallbacks(ticker)
        ui.post(ticker)

        // Play the welcome video only for a fresh app launch. Returning from the
        // reverse camera / HOME / another app just reuses this activity.
        if (welcomeDueFromWake) {
            welcomeDueFromWake = false
            welcomeDueThisLaunch = false
            pendingWelcome = { welcomeOnAutoWake(this) }
        } else if (welcomeDueThisLaunch) {
            welcomeDueThisLaunch = false
            pendingWelcome = { welcomeOnDashboardOpen(this, firstOpen = true) }
        }
        pendingWelcome?.let {
            ui.removeCallbacks(welcomeStarter)
            ui.postDelayed(welcomeStarter, 700L)
        }
    }

    override fun onPause() {
        DriveState.dashboardVisible = false
        markDashboardBackground(this)
        ui.removeCallbacks(welcomeStarter)
        pendingWelcome = null
        CarxMedia.removeListener(mediaRefresh)
        ui.removeCallbacks(ticker)
        super.onPause()
    }

    override fun onDestroy() {
        if (liveMainActivity === this) liveMainActivity = null
        unregisterBack?.invoke()
        super.onDestroy()
    }


    // ---------- Header ----------
    private fun buildHeader(): View {
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(24), dp(18), dp(24), dp(14))
        }

        val logo = TextView(this).apply {
            text = "CX"
            setTextColor(C_ON_ACCENT)
            textSize = 18f
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-black", Typeface.NORMAL)
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(C_TEAL, C_BLUE)
            ).apply { cornerRadius = dp(16).toFloat() }
        }
        header.addView(logo, LinearLayout.LayoutParams(dp(52), dp(52)))

        val titles = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), 0, 0, 0)
        }
        titles.addView(TextView(this).apply {
            text = "CARX"
            setTextColor(C_TEXT)
            textSize = 22f
            letterSpacing = 0.10f
            typeface = Typeface.create("sans-serif-black", Typeface.NORMAL)
        })
        titles.addView(TextView(this).apply {
            text = "Smart driving dashboard • Offline GPS"
            setTextColor(C_MUTED)
            textSize = 13f
            setPadding(0, dp(2), 0, 0)
        })
        header.addView(titles, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))

        header.addView(pill("OFFLINE READY"))
        return header
    }

    // ---------- Sidebar ----------
    private fun buildNav() {
        navContainer.removeAllViews()
        val items = listOf(
            Triple("DASHBOARD", "Live driving data", 0),
            Triple("LOCATION", "Local area, city & home", 1),
            Triple("MILEAGE", "Litres, km & history", 2),
            Triple("WELCOME VIDEO", "Video & repeat timing", 3),
            Triple("SYSTEM", "Permissions & auto-start", 4),
            Triple("EVENT LOG", "Recent activity", 5)
        )

        items.forEach { (title, sub, index) ->
            val active = index == selected
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                background = if (active) {
                    GradientDrawable(
                        GradientDrawable.Orientation.TL_BR,
                        intArrayOf(
                            mixColors(C_CARD_TOP, C_TEAL, 0.38f),
                            mixColors(C_CARD_BOTTOM, C_TEAL, 0.18f)
                        )
                    ).apply {
                        cornerRadius = dp(16).toFloat()
                        setStroke(dp(1), mixColors(C_CARD_STROKE, C_TEAL, 0.6f))
                    }
                } else {
                    rounded(0x00000000, 16)
                }
                isClickable = true
                isFocusable = true
                setOnClickListener { navigateTo(index) }
            }
            item.addView(View(this).apply {
                background = rounded(if (active) C_TEAL else 0x00000000, 2)
            }, LinearLayout.LayoutParams(dp(3), MATCH_PARENT).apply {
                topMargin = dp(10)
                bottomMargin = dp(10)
            })

            val texts = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(15), dp(12), dp(16), dp(12))
            }
            texts.addView(TextView(this).apply {
                text = title
                setTextColor(if (active) C_TEAL else C_TEXT)
                textSize = 14f
                letterSpacing = 0.08f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            })
            texts.addView(TextView(this).apply {
                text = sub
                setTextColor(if (active) mixColors(C_TEXT, C_TEAL, 0.6f) else C_MUTED)
                textSize = 11f
                setPadding(0, dp(3), 0, 0)
            })
            item.addView(texts, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            navContainer.addView(item, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                bottomMargin = dp(8)
            })
        }

        navContainer.addView(Space(this), LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        navContainer.addView(TextView(this).apply {
            text = "NO INTERNET REQUIRED\nGPS ONLY • AUTO-START ON BOOT"
            setTextColor(C_MUTED)
            textSize = 10f
            letterSpacing = 0.1f
            setPadding(dp(18), dp(10), dp(18), dp(8))
        })
    }

    private fun select(index: Int) {
        selected = index
        buildNav()
        content.removeAllViews()

        gauge = null
        compass = null
        mediaCard = null
        altitudeValue = null
        distanceValue = null
        durationValue = null
        avgValue = null
        gpsValue = null
        cityValue = null
        districtValue = null
        coordsValue = null
        accuracyValue = null
        lastFixValue = null
        homeDistanceValue = null
        homeStatusValue = null
        dashCityValue = null
        dashDistrictValue = null
        clockValue = null
        tripWindowValue = null
        majorCityValue = null
        litresInput = null
        kmInput = null
        mileageResult = null
        mileagePendingValue = null

        val page = when (index) {
            0 -> dashboardPage()
            1 -> cityPage()
            2 -> mileagePage()
            3 -> videoPage()
            4 -> systemPage()
            else -> logPage()
        }
        content.addView(page, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        ticker.run()
    }

    /**
     * A sidebar tap remembers where the driver came from. Revisiting a page that
     * is already in the history trims the stack to it, so Back always retraces
     * the actual route instead of exiting the app from a settings screen.
     */
    private fun navigateTo(index: Int) {
        if (index == selected) return
        val existing = pageHistory.indexOf(index)
        if (existing >= 0) {
            while (pageHistory.lastIndex > existing) {
                pageHistory.removeAt(pageHistory.lastIndex)
            }
        } else {
            pageHistory.add(index)
        }
        logEvent(this, "NAV -> $index (history ${pageHistory.joinToString(">")})")
        select(index)
    }

    private fun handleBack() {
        if (pageHistory.size > 1) {
            pageHistory.removeAt(pageHistory.lastIndex)
            val previous = pageHistory.last()
            logEvent(this, "BACK -> $previous")
            select(previous)
            return
        }
        // Already on the dashboard: really leave and stop auto-reopening.
        logEvent(this, "BACK -> exit")
        DriveState.userLeftApp = true
        finishAffinity()
    }

    /** Older Android versions still deliver Back through this method. */
    override fun onBackPressed() {
        @Suppress("DEPRECATION")
        handleBack()
    }

    /** HOME / recents: the driver wants out, so boot and wake retries must not reopen. */
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        logEvent(this, "HOME -> leave")
        DriveState.userLeftApp = true
    }

    // ---------- Page helpers ----------
    private fun page(build: (LinearLayout) -> Unit): View {
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = false
        }
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(4), dp(8), dp(4), dp(24))
        }
        build(list)
        scroll.addView(list, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        return scroll
    }

    private fun card(
        title: String,
        subtitle: String? = null,
        padH: Int = 22,
        padV: Int = 20
    ): LinearLayout {
        val c = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(padH), dp(padV), dp(padH), dp(padV))
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(C_CARD_TOP, C_CARD_BOTTOM)
            ).apply {
                cornerRadius = dp(20).toFloat()
                setStroke(dp(1), C_CARD_STROKE)
            }
        }
        c.addView(TextView(this).apply {
            text = title
            setTextColor(C_TEAL)
            textSize = 12f
            letterSpacing = 0.14f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        })
        if (subtitle != null) {
            c.addView(TextView(this).apply {
                text = subtitle
                setTextColor(C_MUTED)
                textSize = 13f
                setPadding(0, dp(6), 0, dp(2))
            })
        }
        return c
    }

    private fun addCard(list: LinearLayout, c: LinearLayout) {
        list.addView(c, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            bottomMargin = dp(18)
        })
    }

    private fun settingRow(title: String, subtitle: String, right: View): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(12), 0, dp(12))
        }
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(TextView(this@MainActivity).apply {
            text = title
            setTextColor(C_TEXT)
            textSize = 16f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        })
        texts.addView(TextView(this@MainActivity).apply {
            text = subtitle
            setTextColor(C_MUTED)
            textSize = 12f
            setPadding(0, dp(3), dp(12), 0)
        })
        row.addView(texts, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        row.addView(right)
        return row
    }

    private fun toggle(checked: Boolean, onChange: (Boolean) -> Unit): Switch =
        Switch(this).apply {
            isChecked = checked
            thumbTintList = ColorStateList.valueOf(C_TEAL)
            trackTintList = ColorStateList(
                arrayOf(
                    intArrayOf(-android.R.attr.state_checked),
                    intArrayOf(android.R.attr.state_checked)
                ),
                intArrayOf(C_INPUT_STROKE, mixColors(C_INPUT_STROKE, C_TEAL, 0.8f))
            )
            setOnCheckedChangeListener { _, on -> onChange(on) }
        }

    private fun statusPill(ok: Boolean): TextView = TextView(this).apply {
        text = if (ok) "READY" else "SETUP"
        setTextColor(if (ok) C_TEAL else C_DANGER)
        textSize = 10f
        letterSpacing = 0.12f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setPadding(dp(10), dp(5), dp(10), dp(5))
        background = rounded(
            alphaColor(if (ok) C_TEAL else C_DANGER, 0x1A),
            20,
            alphaColor(if (ok) C_TEAL else C_DANGER, 0x55)
        )
    }

    private fun pill(text: String): TextView = TextView(this).apply {
        this.text = text
        setTextColor(C_TEAL)
        textSize = 10f
        letterSpacing = 0.12f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setPadding(dp(12), dp(7), dp(12), dp(7))
        background = rounded(alphaColor(C_TEAL, 0x1A), 20, alphaColor(C_TEAL, 0x55))
    }

    private fun label(text: String): TextView = TextView(this).apply {
        this.text = text
        setTextColor(C_MUTED)
        textSize = 11f
        letterSpacing = 0.14f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setPadding(0, dp(10), 0, dp(2))
    }

    private fun divider(): View = View(this).apply {
        setBackgroundColor(alphaColor(C_TEAL, 0x1A))
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, dp(1)).apply {
            topMargin = dp(14)
            bottomMargin = dp(2)
        }
    }

    private fun button(text: String, primary: Boolean = false, onClick: () -> Unit): Button =
        Button(this).apply {
            this.text = text
            isAllCaps = false
            textSize = 15f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            stateListAnimator = null
            minHeight = 0
            minimumHeight = dp(50)
            minWidth = 0
            setPadding(dp(18), dp(10), dp(18), dp(10))
            setTextColor(if (primary) C_ON_ACCENT else C_TEXT)
            background = if (primary) {
                GradientDrawable(
                    GradientDrawable.Orientation.TL_BR,
                    intArrayOf(C_TEAL, C_BLUE)
                ).apply { cornerRadius = dp(14).toFloat() }
            } else {
                rounded(0x00000000, 14, C_INPUT_STROKE)
            }
            setOnClickListener { onClick() }
        }

    private fun addButton(
        c: LinearLayout,
        text: String,
        primary: Boolean = false,
        onClick: () -> Unit
    ) {
        c.addView(button(text, primary, onClick), LinearLayout.LayoutParams(
            MATCH_PARENT, WRAP_CONTENT
        ).apply { topMargin = dp(10) })
    }

    private fun rounded(color: Int, radiusDp: Int, strokeColor: Int? = null): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(radiusDp).toFloat()
            setColor(color)
            if (strokeColor != null) setStroke(dp(1), strokeColor)
        }

    private fun infoText(text: String): TextView = TextView(this).apply {
        this.text = text
        setTextColor(C_MUTED)
        textSize = 12f
        setPadding(0, dp(6), 0, dp(2))
    }

    private fun toast(text: String) =
        Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    private fun formatDuration(seconds: Long): String = formatTripDuration(seconds)

    private fun statTile(
        parent: LinearLayout,
        labelText: String,
        initial: String,
        unit: String,
        weight: Float,
        compact: Boolean = false
    ): TextView {
        val pad = if (compact) 11 else 18
        val tile = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(pad), dp(if (compact) 8 else 14), dp(pad), dp(if (compact) 8 else 14))
            background = rounded(C_INPUT, 16, C_INPUT_STROKE)
        }
        tile.addView(TextView(this).apply {
            text = labelText
            setTextColor(C_MUTED)
            textSize = if (compact) 9f else 10f
            letterSpacing = 0.10f
            maxLines = 1
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        })
        val valueRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
            setPadding(0, dp(if (compact) 2 else 6), 0, 0)
        }
        val value = TextView(this).apply {
            text = initial
            setTextColor(C_TEXT)
            textSize = if (compact) 21f else 26f
            typeface = Typeface.create("sans-serif-black", Typeface.NORMAL)
            maxLines = 1
        }
        valueRow.addView(value)
        if (unit.isNotEmpty()) {
            valueRow.addView(TextView(this).apply {
                text = unit
                setTextColor(C_MUTED)
                textSize = if (compact) 10f else 12f
                setPadding(dp(4), 0, 0, dp(2))
            })
        }
        tile.addView(valueRow)

        parent.addView(tile, LinearLayout.LayoutParams(0, WRAP_CONTENT, weight).apply {
            marginEnd = dp(if (compact) 7 else 12)
        })
        return value
    }

    // ---------- Page 1: driving dashboard ----------
    /**
     * A single, non-scrolling screen. The place card, gauges, trip figures and
     * status all share the available height, so the running time stays visible
     * on head units without the driver having to scroll.
     */
    private fun dashboardPage(): View {
        val screenHeightDp = resources.displayMetrics.heightPixels / resources.displayMetrics.density
        val shortScreen = screenHeightDp < 520f

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(4), dp(8), dp(4), dp(2))
        }

        // ---- current place ----
        val here = card("YOU ARE HERE", null, padH = 18, padV = 12)
        val placeBlock = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        dashCityValue = TextView(this).apply {
            text = "SEARCHING…"
            setTextColor(C_TEXT)
            textSize = if (shortScreen) 30f else 38f
            letterSpacing = 0.02f
            typeface = Typeface.create("sans-serif-black", Typeface.NORMAL)
            setPadding(0, dp(4), 0, 0)
            maxLines = 2
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                setAutoSizeTextTypeUniformWithConfiguration(
                    if (shortScreen) 24 else 30, 46, 1, TypedValue.COMPLEX_UNIT_SP
                )
            }
        }
        placeBlock.addView(dashCityValue)
        dashDistrictValue = TextView(this).apply {
            text = "Detecting place offline from GPS"
            setTextColor(C_TEAL)
            textSize = 13f
            letterSpacing = 0.02f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(0, dp(1), 0, 0)
        }
        placeBlock.addView(dashDistrictValue)

        // Live digital clock, sitting to the right of the place name.
        val clockBlock = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END
        }
        clockBlock.addView(TextView(this).apply {
            text = "LOCAL TIME"
            gravity = Gravity.END
            setTextColor(C_MUTED)
            textSize = 9f
            letterSpacing = 0.14f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        })
        clockValue = TextView(this).apply {
            text = "0:00:00 AM"
            gravity = Gravity.END
            setTextColor(C_TEAL)
            textSize = if (shortScreen) 20f else 26f
            letterSpacing = 0.04f
            typeface = Typeface.MONOSPACE
            setPadding(0, dp(1), 0, 0)
            maxLines = 1
        }
        clockBlock.addView(clockValue)

        val hereRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        hereRow.addView(placeBlock, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        hereRow.addView(clockBlock, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
            marginStart = dp(12)
        })
        here.addView(hereRow)

        // ---- gauges fill whatever height is left ----
        val live = card("SMART DRIVING", null, padH = 12, padV = 9)
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        gauge = SpeedGaugeView(this)
        row.addView(gauge, LinearLayout.LayoutParams(0, MATCH_PARENT, 1.05f))
        compass = CompassView(this)
        row.addView(compass, LinearLayout.LayoutParams(0, MATCH_PARENT, 0.95f).apply {
            marginStart = dp(8)
        })
        live.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply {
            topMargin = dp(2)
        })

        if (shortScreen) {
            // Short head-unit screens: the place and the gauges sit side by side
            // so the needles keep a useful size instead of being squeezed flat.
            here.gravity = Gravity.CENTER_VERTICAL
            val topRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            topRow.addView(here, LinearLayout.LayoutParams(0, MATCH_PARENT, 0.95f))
            topRow.addView(live, LinearLayout.LayoutParams(0, MATCH_PARENT, 1.05f).apply {
                marginStart = dp(9)
            })
            root.addView(topRow, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        } else {
            root.addView(here, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            root.addView(live, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply {
                topMargin = dp(9)
            })
        }

        // ---- trip figures in one compact row ----
        val stats = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        altitudeValue = statTile(stats, "ALTITUDE", "—", "m", 0.9f, compact = true)
        distanceValue = statTile(stats, "DISTANCE", "0.0", "km", 1f, compact = true)
        durationValue = statTile(stats, "DRIVING TIME", "0 min", "", 1.15f, compact = true)
        avgValue = statTile(stats, "AVERAGE", "0", "km/h", 1f, compact = true)
        root.addView(stats, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            topMargin = dp(8)
        })

        // ---- now playing / music transport controls ----
        mediaCard = NowPlayingCard(
            this,
            MediaPalette(
                C_CARD_TOP, C_CARD_BOTTOM, C_CARD_STROKE,
                C_TEAL, C_BLUE, C_TEXT, C_MUTED
            ),
            onOpenAccess = { CarxMedia.openAccessSettings(this) }
        )
        root.addView(mediaCard, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            topMargin = dp(8)
        })

        // ---- status + reset ----
        val footer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val footerTexts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        gpsValue = TextView(this).apply {
            text = "Waiting for GPS fix"
            setTextColor(C_TEXT)
            textSize = 11f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        footerTexts.addView(gpsValue)
        tripWindowValue = TextView(this).apply {
            text = "Trip resets at 12:00 AM"
            setTextColor(C_MUTED)
            textSize = 10f
            setPadding(0, dp(1), 0, 0)
        }
        footerTexts.addView(tripWindowValue)
        footer.addView(footerTexts, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))

        val reset = button("Reset trip") {
            confirmAction("Reset trip", "Are you sure you want to reset?", "Reset") {
                resetTrip()
            }
        }.apply {
            textSize = 13f
            minimumHeight = dp(38)
            minHeight = dp(38)
            setPadding(dp(12), dp(6), dp(12), dp(6))
        }
        footer.addView(reset, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))

        val endTrip = button("End trip") {
            confirmAction("End trip", "Show the destination summary banner now?", "End trip") {
                endTrip()
            }
        }.apply {
            textSize = 13f
            minimumHeight = dp(38)
            minHeight = dp(38)
            setPadding(dp(12), dp(6), dp(12), dp(6))
        }
        footer.addView(endTrip, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
            marginStart = dp(8)
        })

        root.addView(footer, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            topMargin = dp(6)
        })

        return root
    }

    private fun resetTrip() {
        DriveState.resetTrip()
        clearTripPlaces(this)
        Prefs.sp(this).edit()
            .putLong("trip_m", 0L)
            .putLong("trip_sec", 0L)
            .putLong("trip_started_at", DriveState.tripStartedAt)
            .apply()
        try {
            startServiceSafely(Intent(this, TripService::class.java).putExtra("reset_trip", true))
        } catch (_: Exception) { }
        toast("Trip reset")
        select(0)
    }

    /** Shared confirmation for destructive trip actions. */
    private fun confirmAction(
        title: String,
        message: String,
        positive: String,
        onConfirm: () -> Unit
    ) {
        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(positive) { dialog, _ ->
                onConfirm()
                dialog.dismiss()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** End trip is the only manual action that says REACHED DESTINATION. */
    private fun endTrip() {
        previewBanner { PlaceBanner(this).showEndTrip() }
    }


    // ---------- Page 4: mileage ----------
    private fun mileagePage(): View {
        val sp = Prefs.sp(this)
        val pending = pendingFuelRecord(this)
        return page { list ->
            val calc = card(
                "MILEAGE • TWO STEPS",
                "Step 1: save the litres at the fuel station. Step 2: after the drive, add the km and save again."
            )

            calc.addView(label("STEP 1 — LITRES FILLED"))
            litresInput = numberField(
                "e.g. 10.5",
                sp.getString(DRAFT_LITERS, "") ?: "",
                DRAFT_LITERS
            )
            calc.addView(litresInput, LinearLayout.LayoutParams(MATCH_PARENT, dp(56)).apply {
                topMargin = dp(6)
            })
            addButton(calc, "Save litres", primary = true) { saveLitres() }

            mileagePendingValue = TextView(this).apply {
                text = if (pending != null) {
                    "PENDING • ${String.format(Locale.US, "%.2f", pending.liters)} L saved ${pending.whenText}\n" +
                            "After the drive, add the km below and press “Save km”."
                } else {
                    "No pending fill. Save the litres first."
                }
                setTextColor(if (pending != null) 0xFFFFC66D.toInt() else C_MUTED)
                textSize = 13f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setPadding(dp(14), dp(12), dp(14), dp(12))
                background = rounded(C_INPUT, 14, if (pending != null) 0xFF4A3A1E.toInt() else C_INPUT_STROKE)
            }
            calc.addView(mileagePendingValue, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                topMargin = dp(12)
            })

            calc.addView(divider())
            calc.addView(label("STEP 2 — KILOMETRES RUN"))
            kmInput = numberField(
                "e.g. 320.0",
                sp.getString(DRAFT_KM, "") ?: "",
                DRAFT_KM
            )
            calc.addView(kmInput, LinearLayout.LayoutParams(MATCH_PARENT, dp(56)).apply {
                topMargin = dp(6)
            })
            addButton(calc, "Save km & calculate", primary = true) { saveKmRun() }

            mileageResult = TextView(this).apply {
                text = lastSavedResult ?: "Kilometres are added later — no need to type both at once."
                setTextColor(if (lastSavedResult != null) C_TEAL else C_MUTED)
                textSize = if (lastSavedResult != null) 24f else 14f
                typeface = if (lastSavedResult != null) {
                    Typeface.create("sans-serif-black", Typeface.NORMAL)
                } else {
                    Typeface.create("sans-serif", Typeface.NORMAL)
                }
                setPadding(0, dp(16), 0, 0)
            }
            calc.addView(mileageResult)

            addButton(calc, "Clear inputs") { clearMileageInputs() }
            addCard(list, calc)

            val records = readFuelRecords(this)
            val done = records.filter { !it.isPending }
            val history = card(
                "FUEL HISTORY",
                "Stored inside the app with date and time. Pending fills wait for their km."
            )

            if (records.isEmpty()) {
                history.addView(infoText("No entries yet. Save litres now, then add the km after the drive."))
            } else {
                if (done.isNotEmpty()) {
                    val totalKm = done.sumOf { it.km }
                    val totalLitres = done.sumOf { it.liters }
                    val overall = if (totalLitres > 0.0) totalKm / totalLitres else 0.0
                    history.addView(TextView(this).apply {
                        text = "OVERALL  ${formatKmPerL(overall)} km/l" +
                                "   •   ${formatKm(totalKm)}   •   " +
                                String.format(Locale.US, "%.1f L", totalLitres) +
                                "   •   ${done.size} fill(s)"
                        setTextColor(C_TEAL)
                        textSize = 13f
                        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                        setPadding(0, dp(12), 0, dp(4))
                    })
                }

                records.take(30).forEachIndexed { i, r ->
                    if (r.isPending) {
                        history.addView(settingRow(
                            r.whenText,
                            String.format(Locale.US, "%.2f L  •  waiting for km run", r.liters),
                            TextView(this).apply {
                                text = "PENDING"
                                setTextColor(0xFFFFC66D.toInt())
                                textSize = 14f
                                letterSpacing = 0.10f
                                typeface = Typeface.create("sans-serif-black", Typeface.NORMAL)
                            }
                        ))
                    } else {
                        history.addView(settingRow(
                            r.whenText,
                            String.format(
                                Locale.US,
                                "%.2f L  •  %s  •  %.2f L/100km%s",
                                r.liters, formatKm(r.km), r.lPer100Km,
                                if (r.completedText != null) "  •  km saved ${r.completedText}" else ""
                            ),
                            TextView(this).apply {
                                text = "${formatKmPerL(r.kmPerL)} km/l"
                                setTextColor(C_TEXT)
                                textSize = 18f
                                typeface = Typeface.create("sans-serif-black", Typeface.NORMAL)
                            }
                        ))
                    }
                    if (i != records.take(30).lastIndex) history.addView(divider())
                }
                if (records.size > 30) {
                    history.addView(infoText("Showing the latest 30 of ${records.size} entries."))
                }
            }

            addButton(history, "Clear all saved records") {
                clearFuelRecords(this)
                lastSavedResult = null
                toast("Fuel history cleared")
                select(2)
            }
            addCard(list, history)
        }
    }

    private fun numberField(hintText: String, initial: String, draftKey: String): EditText =
        EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            hint = hintText
            setHintTextColor(C_MUTED)
            setText(initial)
            setTextColor(C_TEXT)
            textSize = 20f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setSingleLine(true)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = rounded(C_INPUT, 14, C_INPUT_STROKE)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) { }
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { }
                override fun afterTextChanged(s: Editable?) {
                    Prefs.sp(this@MainActivity).edit()
                        .putString(draftKey, s?.toString() ?: "")
                        .apply()
                }
            })
        }

    private fun readNumber(field: EditText?): Double? =
        field?.text?.toString()?.trim()?.replace(',', '.')?.toDoubleOrNull()

    /** STEP 1 — save just the litres; the km comes later. */
    private fun saveLitres() {
        val litres = readNumber(litresInput)
        if (litres == null || litres <= 0.0) {
            toast("Enter the litres filled")
            return
        }
        val record = saveFuelLitres(this, litres)
        lastSavedResult = null
        Prefs.sp(this).edit().remove(DRAFT_LITERS).apply()
        toast(String.format(Locale.US, "%.2f L saved — add km after the drive", record.liters))
        select(2)
    }

    /** STEP 2 — attach the km run to the saved litres and show the mileage. */
    private fun saveKmRun() {
        val km = readNumber(kmInput)
        if (km == null || km <= 0.0) {
            toast("Enter the kilometres run")
            return
        }
        val record = completeFuelKm(this, km)
        if (record == null) {
            toast("Save the litres first (step 1)")
            return
        }
        lastSavedResult = String.format(
            Locale.US,
            "%.2f km/l   •   %.2f L/100 km",
            record.kmPerL, record.lPer100Km
        )
        Prefs.sp(this).edit().remove(DRAFT_KM).apply()
        toast("Mileage saved with date and time")
        select(2)
    }

    private fun clearMileageInputs() {
        litresInput?.setText("")
        kmInput?.setText("")
        Prefs.sp(this).edit().remove(DRAFT_LITERS).remove(DRAFT_KM).apply()
        lastSavedResult = null
        mileageResult?.text = "Kilometres are added later — no need to type both at once."
        mileageResult?.setTextColor(C_MUTED)
        toast("Inputs cleared")
    }

    // ---------- Page 3: city ----------
    private fun cityPage(): View {
        return page { list ->
            val current = card(
                "CURRENT LOCALITY",
                "Your small local place, read from the offline place database — no internet needed."
            )
            cityValue = TextView(this).apply {
                text = "SEARCHING…"
                setTextColor(C_TEXT)
                textSize = 38f
                letterSpacing = 0.02f
                typeface = Typeface.create("sans-serif-black", Typeface.NORMAL)
                setPadding(0, dp(10), 0, 0)
            }
            current.addView(cityValue)
            districtValue = TextView(this).apply {
                text = "Detecting place offline from GPS"
                setTextColor(C_TEAL)
                textSize = 14f
                letterSpacing = 0.02f
                setPadding(0, dp(5), 0, 0)
            }
            current.addView(districtValue)
            current.addView(divider())
            current.addView(label("NEAREST MAJOR CITY"))
            majorCityValue = TextView(this).apply {
                text = "—"
                setTextColor(C_TEXT)
                textSize = 18f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setPadding(0, dp(5), 0, 0)
            }
            current.addView(majorCityValue)
            current.addView(infoText(
                "Only major cities trigger the arrival banner and appear in visited-city history. " +
                        "Villages and local areas never do."
            ))
            current.addView(divider())
            current.addView(label("CURRENT COORDINATES"))
            coordsValue = TextView(this).apply {
                text = "—"
                setTextColor(C_TEXT)
                textSize = 15f
                typeface = Typeface.MONOSPACE
                setPadding(0, dp(4), 0, 0)
            }
            current.addView(coordsValue)
            current.addView(
                settingRow("GPS accuracy", "Lower is better.", statusText(accuracyValue = true))
            )
            current.addView(
                settingRow("Last update", "Time since the last GPS fix.", statusText(lastFix = true))
            )
            addCard(list, current)

            val home = card(
                "HOME",
                "Home arrival alert within a 10 m radius of 9.435335, 76.562629."
            )
            home.addView(settingRow(
                "Distance to home",
                "A full-screen #272757 / #8686AC welcome appears as soon as you are within 10 m of home, from any direction.",
                TextView(this).apply {
                    homeDistanceValue = this
                    text = "—"
                    setTextColor(C_TEAL)
                    textSize = 20f
                    typeface = Typeface.create("sans-serif-black", Typeface.NORMAL)
                }
            ))
            homeStatusValue = TextView(this).apply {
                text = "Waiting for GPS"
                setTextColor(C_MUTED)
                textSize = 13f
                setPadding(0, dp(6), 0, 0)
            }
            home.addView(homeStatusValue)
            addCard(list, home)

            val visited = card(
                "VISITED MAJOR CITIES",
                "Saved only when a major city is detected. Small localities are never stored here."
            )
            val cities = readVisitedCities(this)
            if (cities.isEmpty()) {
                visited.addView(infoText("No major cities saved yet. Drive to a city and it will appear here."))
            } else {
                cities.forEachIndexed { i, c ->
                    val row = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(0, dp(11), 0, dp(11))
                    }
                    val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                    texts.addView(TextView(this@MainActivity).apply {
                        text = c.name.uppercase()
                        setTextColor(C_TEXT)
                        textSize = 14f
                        letterSpacing = 0.05f
                        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    })
                    texts.addView(TextView(this@MainActivity).apply {
                        text = "${c.district} • ${c.whenText}"
                        setTextColor(C_MUTED)
                        textSize = 11f
                        setPadding(0, dp(2), 0, 0)
                    })
                    row.addView(texts, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                    if (c.name == HOMETOWN) row.addView(pill("HOME TOWN"))
                    visited.addView(row)
                    if (i != cities.lastIndex) visited.addView(divider())
                }
            }
            addCard(list, visited)
        }
    }

    // Small helper used by the city page status rows.
    private fun statusText(accuracyValue: Boolean = false, lastFix: Boolean = false): TextView =
        TextView(this).apply {
            text = "—"
            setTextColor(C_TEAL)
            textSize = 13f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            if (accuracyValue) {
                this@MainActivity.accuracyValue = this
            }
            if (lastFix) {
                this@MainActivity.lastFixValue = this
            }
        }

    // ---------- Page 3: video ----------
    private fun videoPage(): View {
        val sp = Prefs.sp(this)
        return page { list ->
            val video = card(
                "WELCOME VIDEO",
                "Plays on app open and auto launch, at most once per chosen interval."
            )
            video.addView(
                settingRow(
                    "Play when carx opens",
                    "Show the full-screen video when you start the app.",
                    toggle(sp.getBoolean("video_on_open", true)) { on ->
                        sp.edit().putBoolean("video_on_open", on).apply()
                    }
                )
            )
            video.addView(divider())
            video.addView(label("SHOW IT AGAIN ONLY AFTER"))
            video.addView(intervalSpinner(sp), LinearLayout.LayoutParams(MATCH_PARENT, dp(52)).apply {
                topMargin = dp(6)
            })
            video.addView(infoText(
                "After the video plays, the next app open or auto launch waits this long. " +
                        "Choose “Every time” to play on every launch. Preview always plays. " +
                        "Reset timer allows the next launch to play it."
            ))
            video.addView(divider())
            video.addView(label("SELECTED VIDEO"))
            val stored = sp.getString("video_uri", null)
            val label = sp.getString("video_label", null)
            video.addView(TextView(this).apply {
                text = when {
                    stored == null -> "No video selected yet"
                    stored.startsWith("file:") ->
                        (label ?: "Saved video") + "\nStored inside carx — works offline"
                    else -> label ?: stored
                }
                setTextColor(if (stored == null) C_DANGER else C_TEXT)
                textSize = 12f
                typeface = Typeface.MONOSPACE
                setPadding(0, dp(4), 0, 0)
                maxLines = 3
            })
            val lastPlayed = sp.getLong("last_welcome", 0L)
            video.addView(infoText(
                if (lastPlayed <= 0L) {
                    "Not played yet. The video plays automatically the next time you open carx."
                } else {
                    "Last attempt: " + SimpleDateFormat("dd MMM HH:mm", Locale.US)
                        .format(Date(lastPlayed)) +
                            (if (sp.getBoolean("welcome_pending", false)) " • still pending" else "")
                }
            ))
            if (stored != null && !stored.startsWith("file:")) {
                video.addView(TextView(this).apply {
                    text = "This selection points outside carx. Save a copy inside carx so the " +
                            "video always plays, even after a reboot or when the USB drive is removed."
                    setTextColor(C_DANGER)
                    textSize = 12f
                    setPadding(0, dp(8), 0, 0)
                })
                addButton(video, "Save a copy inside carx") { importVideo(Uri.parse(stored)) }
            }
            addButton(video, "Choose video") { pickVideo() }
            addButton(video, "Preview video", primary = true) {
                startActivity(Intent(this@MainActivity, WelcomeActivity::class.java))
            }
            addButton(video, "Reset timer (allow next app open)") {
                sp.edit().remove("last_welcome").apply()
                toast("Timer reset — the next time carx opens the video will play")
            }
            addCard(list, video)
        }
    }

    private fun intervalSpinner(sp: SharedPreferences): Spinner {
        val current = sp.getInt("welcome_interval_min", DEFAULT_WELCOME_INTERVAL_MIN)
        val index = WELCOME_INTERVALS.indexOfFirst { it.first == current }.coerceAtLeast(0)
        val labels = WELCOME_INTERVALS.map { it.second }
        val adapter = object : ArrayAdapter<String>(
            this,
            android.R.layout.simple_spinner_item,
            labels
        ) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val tv = super.getView(position, convertView, parent) as TextView
                tv.setTextColor(C_TEXT)
                tv.textSize = 15f
                tv.setPadding(dp(14), dp(10), dp(14), dp(10))
                return tv
            }

            override fun getDropDownView(
                position: Int,
                convertView: View?,
                parent: ViewGroup
            ): View {
                val tv = super.getDropDownView(position, convertView, parent) as TextView
                tv.setTextColor(C_TEXT)
                tv.textSize = 15f
                tv.setPadding(dp(18), dp(12), dp(18), dp(12))
                return tv
            }
        }
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)

        return Spinner(this).apply {
            this.adapter = adapter
            setSelection(index)
            background = rounded(C_INPUT, 14, C_INPUT_STROKE)
            setPopupBackgroundDrawable(rounded(C_INPUT, 14, C_INPUT_STROKE))
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(
                    parent: AdapterView<*>?,
                    view: View?,
                    position: Int,
                    id: Long
                ) {
                    sp.edit()
                        .putInt("welcome_interval_min", WELCOME_INTERVALS[position].first)
                        .apply()
                }

                override fun onNothingSelected(parent: AdapterView<*>?) { }
            }
        }
    }

    /** Dropdown for the overspeed alert limit. */
    private fun speedLimitSpinner(sp: SharedPreferences): Spinner {
        val current = savedSpeedLimitKmh(this)
        val index = SPEED_LIMIT_OPTIONS.indexOf(current).coerceAtLeast(0)
        val labels = SPEED_LIMIT_OPTIONS.map { "$it km/h" }
        val adapter = object : ArrayAdapter<String>(
            this,
            android.R.layout.simple_spinner_item,
            labels
        ) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val tv = super.getView(position, convertView, parent) as TextView
                tv.setTextColor(C_TEXT)
                tv.textSize = 15f
                tv.setPadding(dp(14), dp(10), dp(14), dp(10))
                return tv
            }

            override fun getDropDownView(
                position: Int,
                convertView: View?,
                parent: ViewGroup
            ): View {
                val tv = super.getDropDownView(position, convertView, parent) as TextView
                tv.setTextColor(C_TEXT)
                tv.textSize = 15f
                tv.setPadding(dp(18), dp(12), dp(18), dp(12))
                return tv
            }
        }
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)

        return Spinner(this).apply {
            this.adapter = adapter
            setSelection(index)
            background = rounded(C_INPUT, 14, C_INPUT_STROKE)
            setPopupBackgroundDrawable(rounded(C_INPUT, 14, C_INPUT_STROKE))
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(
                    parent: AdapterView<*>?,
                    view: View?,
                    position: Int,
                    id: Long
                ) {
                    sp.edit()
                        .putInt(PREF_SPEED_LIMIT_KMH, SPEED_LIMIT_OPTIONS[position])
                        .apply()
                }

                override fun onNothingSelected(parent: AdapterView<*>?) { }
            }
        }
    }

    private fun pickVideo() {
        startActivityForResult(
            Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "video/*"
                addFlags(
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                            Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            },
            PICK_VIDEO
        )
    }

    // ---------- Page 4: system ----------
    private fun systemPage(): View {
        return page { list ->
            val setup = card(
                "AUTOMATIC START",
                "carx starts itself on boot and a watchdog restarts it every 15 minutes."
            )
            setup.addView(settingRow(
                "Location permission",
                "Choose “Allow all the time” so GPS works without opening the app.",
                statusPill(hasFineLocation() && hasBackgroundLocation())
            ))
            addButton(setup, "Grant location permission") { askLocation() }

            setup.addView(divider())
            setup.addView(settingRow(
                "Display over other apps",
                "Required for full-screen town, airport, tourist, district & home welcomes and the mini dashboard.",
                statusPill(Settings.canDrawOverlays(this@MainActivity))
            ))
            addButton(setup, "Allow display over other apps") { openOverlaySettings() }

            setup.addView(divider())
            setup.addView(settingRow(
                "Music control access",
                "Lets the dashboard show the current song and skip / pause / resume playback.",
                statusPill(CarxMedia.isAccessEnabled(this@MainActivity))
            ))
            addButton(setup, "Enable music control access") {
                CarxMedia.openAccessSettings(this@MainActivity)
            }

            addButton(setup, "Preview town welcome (1 km arrival)") {
                previewBanner {
                    val city = DriveState.currentCity
                        ?: CITIES.first { it.name == HOMETOWN }
                    PlaceBanner(this).showTown(city)
                }
            }
            addButton(setup, "Preview district welcome") {
                previewBanner {
                    val city = DriveState.currentCity
                        ?: CITIES.first { it.name == HOMETOWN }
                    PlaceBanner(this).showDistrict(city.district)
                }
            }

            setup.addView(divider())
            setup.addView(settingRow(
                "Battery optimization",
                "Keep GPS and the banner service alive in the background.",
                statusPill(isIgnoringBattery())
            ))
            addButton(setup, "Disable battery optimization") { requestIgnoreBattery() }

            setup.addView(divider())
            setup.addView(settingRow(
                "Background service",
                "Keeps GPS and wake detection alive. Use “Restart background service” below if this shows SETUP.",
                statusPill(DriveState.serviceRunning)
            ))

            addCard(list, setup)

            val bannerPreview = card(
                "DESTINATION & SAFETY PREVIEWS",
                "Previews use the same full-screen overlays as real events. Arrival stays 30 seconds, " +
                        "overspeed 10 seconds, rest reminder 9 seconds; double-tap to open carx."
            )
            bannerPreview.addView(infoText(
                "Home arrival: \"REACHED HOME\" → animated route through today's places, ending at HOME " +
                        "→ today's distance and driving time.\n" +
                        "End trip (manual button): \"REACHED DESTINATION\" → the same route, ending at DESTINATION.\n" +
                        "Shifa arrival: \"REACHED SHIFA\" → the same home-style banner, ending at SHIFA."
            ))
            addButton(bannerPreview, "Preview home arrival banner") {
                previewBanner { PlaceBanner(this).previewCurrentHome() }
            }
            addButton(bannerPreview, "Preview End trip destination banner", primary = true) {
                previewBanner { PlaceBanner(this).previewCurrentEndTrip() }
            }
            val speedLimit = savedSpeedLimitKmh(this)
            bannerPreview.addView(label("OVERSPEED LIMIT"))
            bannerPreview.addView(
                speedLimitSpinner(Prefs.sp(this)),
                LinearLayout.LayoutParams(MATCH_PARENT, dp(52)).apply { topMargin = dp(6) }
            )
            bannerPreview.addView(infoText(
                "The red SLOW DOWN alert fires above the chosen limit and resets 5 km/h below it."
            ))
            bannerPreview.addView(divider())
            bannerPreview.addView(label("SPEED CALIBRATION"))
            val offsetValue = TextView(this).apply {
                textSize = 15f
                setTextColor(C_TEAL)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                gravity = Gravity.CENTER
                minWidth = dp(76)
            }
            fun refreshOffset() {
                val off = savedSpeedOffsetKmh(this@MainActivity).toInt()
                offsetValue.text = if (off == 0) "0 km/h"
                else "${if (off > 0) "+" else ""}$off km/h"
            }
            refreshOffset()
            fun stepView(symbol: String, delta: Int): TextView = TextView(this).apply {
                text = symbol
                gravity = Gravity.CENTER
                setTextColor(C_TEXT)
                textSize = 18f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setPadding(dp(12), dp(8), dp(12), dp(8))
                background = rounded(C_INPUT, 12, C_INPUT_STROKE)
                setOnClickListener {
                    val next = (savedSpeedOffsetKmh(this@MainActivity).toInt() + delta)
                        .coerceIn(-MAX_SPEED_OFFSET_KMH, MAX_SPEED_OFFSET_KMH)
                    Prefs.sp(this@MainActivity).edit()
                        .putInt(PREF_SPEED_OFFSET_KMH, next).apply()
                    refreshOffset()
                }
            }
            val offsetRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(stepView("−", -1))
                addView(offsetValue)
                addView(stepView("+", 1))
            }
            bannerPreview.addView(settingRow(
                "Speed reading adjustment",
                "If carx shows 7 km/h more than the car, set -7. Applies to the gauge and overspeed alert.",
                offsetRow
            ))
            addButton(bannerPreview, "Preview overspeed alert ($speedLimit km/h)") {
                previewBanner {
                    val limit = savedSpeedLimitKmh(this)
                    PlaceBanner(this).showOverspeed(limit + 12f, limit)
                }
            }
            addButton(bannerPreview, "Preview rest reminder (2 hr)", primary = true) {
                previewBanner { PlaceBanner(this).showRestReminder(2f) }
            }
            addCard(list, bannerPreview)

            val themeCard = card(
                "PAGE THEME",
                "Choose a color theme for the whole app, including the menu bar."
            )
            val selectedKey = Prefs.sp(this).getString(PREF_THEME, "teal") ?: "teal"
            var row: LinearLayout? = null
            APP_THEMES.forEachIndexed { index, t ->
                if (index % 3 == 0) {
                    row = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        setPadding(0, dp(8), 0, 0)
                    }
                    themeCard.addView(row)
                }
                val isSel = t.key == selectedKey
                val chip = TextView(this).apply {
                    text = t.name
                    gravity = Gravity.CENTER
                    setTextColor(if (isSel) C_ON_ACCENT else C_TEXT)
                    textSize = 12f
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setPadding(dp(10), dp(12), dp(10), dp(12))
                    background = if (isSel) {
                        GradientDrawable(
                            GradientDrawable.Orientation.TL_BR,
                            intArrayOf(t.accent, t.accent2)
                        ).apply { cornerRadius = dp(14).toFloat() }
                    } else {
                        rounded(t.cardTop, 14, t.accent)
                    }
                    isClickable = true
                    setOnClickListener {
                        // Remember the manual choice so auto-night cannot undo it
                        // until the next 7 PM / 6 AM boundary.
                        Prefs.sp(this@MainActivity).edit()
                            .putString(PREF_THEME, t.key)
                            .putString(PREF_THEME_BEFORE_NIGHT, t.key)
                            .putString(PREF_AUTO_NIGHT_APPLIED, autoNightPeriodKey())
                            .apply()
                        applyAppTheme(this@MainActivity)
                        refreshTheme()
                        toast("Theme set: ${t.name}")
                    }
                }
                row?.addView(chip, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                    marginEnd = if (index % 3 == 2) 0 else dp(8)
                    bottomMargin = dp(8)
                })
            }
            themeCard.addView(divider())
            themeCard.addView(settingRow(
                "Auto Night theme at 7 PM",
                "Switches to the dark Night theme at 7:00 PM with a greeting banner, and restores your theme at 6:00 AM.",
                toggle(isAutoNightThemeEnabled(this)) { on ->
                    Prefs.sp(this).edit().putBoolean(PREF_AUTO_NIGHT_THEME, on).apply()
                    if (on) checkEveningTheme(this, showBanner = false)
                    else {
                        val restore = Prefs.sp(this).getString(PREF_THEME_BEFORE_NIGHT, "teal") ?: "teal"
                        if (Prefs.sp(this).getString(PREF_THEME, "teal") == NIGHT_THEME_KEY) {
                            Prefs.sp(this).edit().putString(PREF_THEME, restore).apply()
                            applyAppTheme(this)
                            refreshTheme()
                        }
                    }
                }
            ))
            addCard(list, themeCard)

            val miniCard = card(
                "MINI DASHBOARD",
                "A slim header strip across the top of the home screen or other apps — speed, place, " +
                        "DRIVING TIME, distance and average speed. Drag it up or down, double-tap to " +
                        "open carx, or tap × to hide it once. It comes back the next time carx opens."
            )
            miniCard.addView(settingRow(
                "Show over other apps",
                "Stays visible as a header strip while another app or the home screen is in front. It hides when carx opens; × hides it only until carx opens again.",
                toggle(Prefs.sp(this).getBoolean(PREF_MINI_DASHBOARD, false)) { on ->
                    Prefs.sp(this).edit().putBoolean(PREF_MINI_DASHBOARD, on).apply()
                    if (on && !Settings.canDrawOverlays(this)) {
                        toast("Allow “Display over other apps” to show the mini dashboard")
                        openOverlaySettings()
                    }
                    startServiceSafely()
                }
            ))
            if (!Settings.canDrawOverlays(this)) {
                miniCard.addView(TextView(this).apply {
                    text = "Needs “Display over other apps” — the same permission used by the " +
                            "town, district and home welcome."
                    setTextColor(C_DANGER)
                    textSize = 12f
                    setPadding(0, dp(8), 0, 0)
                })
            }
            addButton(miniCard, "Reset mini dashboard position") {
                startServiceSafely(
                    Intent(this, TripService::class.java).putExtra("mini_reset", true)
                )
                toast("Mini dashboard position reset")
            }
            addCard(list, miniCard)

            val boot = card(
                "BOOT BEHAVIOUR",
                "How carx behaves when the Android system powers on."
            )
            boot.addView(settingRow(
                "Auto wake after restart",
                "Opens carx when Android boots or the screen wakes. Your launcher stays unchanged.",
                toggle(Prefs.sp(this).getBoolean(PREF_AUTO_WAKE_AFTER_RESTART, true)) { on ->
                    Prefs.sp(this).edit().putBoolean(PREF_AUTO_WAKE_AFTER_RESTART, on).apply()
                    if (on) startServiceSafely()
                }
            ))
            boot.addView(divider())
            boot.addView(settingRow(
                "Open carx automatically after restart",
                "Also open on boot while Auto wake after restart is on.",
                toggle(Prefs.sp(this).getBoolean("open_on_boot", true)) { on ->
                    Prefs.sp(this).edit().putBoolean("open_on_boot", on).apply()
                }
            ))
            boot.addView(divider())
            boot.addView(settingRow(
                "Open when the screen wakes",
                "Also open on wake while Auto wake after restart is on.",
                toggle(Prefs.sp(this).getBoolean("open_on_wake", true)) { on ->
                    Prefs.sp(this).edit().putBoolean("open_on_wake", on).apply()
                    if (on) startServiceSafely()
                }
            ))
            boot.addView(divider())
            boot.addView(settingRow(
                "Gentle auto-start (stable mode)",
                "Turns off repeating wake / keep-alive alarms and GPS re-arming. Use this if the head unit becomes unstable on boot; carx still opens normally when you tap it.",
                toggle(Prefs.sp(this).getBoolean(PREF_GENTLE_AUTOSTART, false)) { on ->
                    Prefs.sp(this).edit().putBoolean(PREF_GENTLE_AUTOSTART, on).apply()
                    if (on) startServiceSafely()
                }
            ))
            boot.addView(divider())
            boot.addView(settingRow(
                "Use carx as the home screen (reliable auto-start)",
                "Boot launches carx as HOME. Pressing HOME while carx is open returns to the system launcher.",
                toggle(homeAliasEnabled()) { on -> setHomeAlias(on) }
            ))
            if (!Settings.canDrawOverlays(this)) {
                boot.addView(TextView(this).apply {
                    text = "Auto-open needs “Display over other apps”. Android blocks " +
                            "background activity starts without it — allow it above and reboot."
                    setTextColor(C_DANGER)
                    textSize = 12f
                    setPadding(0, dp(10), 0, 0)
                })
            }
            boot.addView(divider())
            boot.addView(settingRow(
                "Welcome video when carx opens",
                "Full-screen video every time the app is opened.",
                statusPill(videoReady())
            ))
            boot.addView(divider())
            boot.addView(infoText(
                "• Starts the GPS service automatically on boot.\n" +
                        "• Opens the dashboard on boot and screen wake without changing the launcher.\n" +
                        "• Retries a few times after boot if the system is still busy.\n" +
                        "• Shows an amber “You have entered <district> District” splash at a district border.\n" +
                        "• Shows a teal “Welcome to <town>” splash when you reach a town (about 1 km).\n" +
                        "• Plays the welcome video when carx opens (not directly on reboot).\n" +
                        "• Restarts itself if the system stops it."
            ))
            addButton(boot, "Restart background service", primary = true) { startServiceSafely() }
            addButton(boot, "Open app settings") { openAppSettings() }
            addButton(boot, "Open Android home settings") {
                try {
                    startActivity(Intent(Settings.ACTION_HOME_SETTINGS))
                } catch (_: Exception) {
                    openAppSettings()
                }
            }
            boot.addView(infoText(
                "Open the app once after installing and allow “Display over other apps”. " +
                        "Auto wake after restart opens the dashboard without changing your home screen. " +
                        "Some head units also need “Auto start” or “Startup manager” allowed in device settings."
            ))
            boot.addView(divider())
            boot.addView(infoText(
                "Offline place data: © OpenStreetMap contributors (ODbL 1.0). " +
                        "District boundaries: geoBoundaries India ADM2 (ODbL 1.0), " +
                        "state labels from ADM1 (CC BY 2.5 IN)."
            ))
            addCard(list, boot)
        }
    }

    /** Shared guard for every manual banner preview button. */
    private fun previewBanner(show: () -> Boolean) {
        if (!Settings.canDrawOverlays(this)) {
            toast("Allow “Display over other apps” first")
            openOverlaySettings()
            return
        }
        if (!show()) toast("Could not show the banner")
    }

    // ---------- Page 5: log ----------
    private fun logPage(): View {
        return page { list ->
            val log = card(
                "EVENT LOG",
                "Today’s events only. Everything is replaced at 12:00 AM local time."
            )
            val buttons = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(12), 0, 0)
            }
            buttons.addView(button("Refresh") { select(5) }, LinearLayout.LayoutParams(
                0, WRAP_CONTENT, 1f
            ))
            buttons.addView(button("Clear") {
                Prefs.sp(this@MainActivity).edit().remove("log").apply()
                select(5)
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                marginStart = dp(10)
            })
            log.addView(buttons)

            val text = readLog(this)
            log.addView(TextView(this).apply {
                this.text = text.ifBlank { "No events today (since 12:00 AM)." }
                setTextColor(C_TEXT)
                textSize = 12f
                typeface = Typeface.MONOSPACE
                setPadding(dp(14), dp(14), dp(14), dp(14))
                background = rounded(C_INPUT, 14, C_INPUT_STROKE)
                setTextIsSelectable(true)
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                topMargin = dp(12)
            })
            addCard(list, log)
        }
    }

    // ---------- Permissions / system ----------
    private fun hasFineLocation(): Boolean =
        checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED

    private fun hasBackgroundLocation(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
                checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) ==
                PackageManager.PERMISSION_GRANTED

    private fun videoReady(): Boolean {
        val sp = Prefs.sp(this)
        return sp.getBoolean("video_on_open", true) &&
                sp.getString("video_uri", null) != null
    }

    private fun askLocation() {
        when {
            !hasFineLocation() ->
                requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION), REQ_LOC)

            !hasBackgroundLocation() -> {
                toast("Open Permissions → Location → Allow all the time")
                openAppSettings()
            }

            else -> toast("Location is already allowed all the time")
        }
    }

    private fun openOverlaySettings() {
        startActivity(
            Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
        )
    }

    private fun openAppSettings() {
        startActivity(
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:$packageName")
            )
        )
    }

    // ---------- Optional launcher entry ----------
    private fun homeAliasEnabled(): Boolean =
        Prefs.sp(this).getBoolean("home_alias", false)

    /** Keeps the manifest alias in sync with the saved choice (also after updates). */
    private fun applyHomeAlias() {
        try {
            packageManager.setComponentEnabledSetting(
                HOME_ALIAS,
                if (homeAliasEnabled()) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP
            )
        } catch (_: Exception) { }
    }

    private fun setHomeAlias(on: Boolean) {
        Prefs.sp(this).edit().putBoolean("home_alias", on).apply()
        applyHomeAlias()
        if (on) {
            toast("Choose CARX and “Always” so it starts itself")
            try {
                startActivity(Intent(Settings.ACTION_HOME_SETTINGS))
            } catch (_: Exception) {
                openAppSettings()
            }
        } else {
            toast("Home-screen entry disabled")
        }
    }

    private fun isIgnoringBattery(): Boolean =
        getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)

    private fun requestIgnoreBattery() {
        if (isIgnoringBattery()) {
            toast("Battery optimization is already disabled")
            return
        }
        try {
            startActivity(
                Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:$packageName")
                )
            )
        } catch (e: Exception) {
            openAppSettings()
        }
    }

    private fun startServiceSafely() {
        startServiceSafely(Intent(this, TripService::class.java))
    }

    private fun startServiceSafely(intent: Intent) {
        try {
            startTripService(intent)
        } catch (e: Exception) {
            toast("Could not start service: ${e.javaClass.simpleName}")
        }
    }

    override fun onRequestPermissionsResult(
        code: Int,
        permissions: Array<out String>,
        results: IntArray
    ) {
        super.onRequestPermissionsResult(code, permissions, results)
        if (code == REQ_LOC) {
            if (hasFineLocation() && !hasBackgroundLocation()) {
                toast("Open Permissions → Location → Allow all the time")
                openAppSettings()
            } else if (hasFineLocation()) {
                startServiceSafely()
            }
        }
        select(selected)
    }

    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        super.onActivityResult(req, res, data)
        if (req == PICK_VIDEO && res == RESULT_OK && data?.data != null) {
            val uri = data.data!!
            try {
                contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: Exception) { }
            importVideo(uri)
        }
    }

    /**
     * Copies the chosen clip into app-private storage. A gallery or USB document
     * URI can stop resolving after a reboot (or when the stick is unplugged), and
     * that is the most common reason the startup video "does not play" on a real
     * head unit. The private copy always plays.
     */
    private fun importVideo(uri: Uri) {
        toast("Saving video…")
        val name = queryDisplayName(uri)
        Thread {
            val dest = File(filesDir, "welcome_video" + extensionOf(name))
            val ok = try {
                contentResolver.openInputStream(uri)?.use { input ->
                    dest.outputStream().use { output -> input.copyTo(output) }
                } != null && dest.length() > 0L
            } catch (e: Exception) {
                logEvent(this, "VIDEO import failed: ${e.javaClass.simpleName}")
                false
            }
            ui.post {
                val sp = Prefs.sp(this)
                if (ok) {
                    filesDir.listFiles()?.forEach { f ->
                        if (f.isFile && f.name.startsWith("welcome_video") && f != dest) {
                            f.delete()
                        }
                    }
                    sp.edit()
                        .putString("video_uri", Uri.fromFile(dest).toString())
                        .putString("video_label", name ?: dest.name)
                        .apply()
                    logEvent(this, "VIDEO saved (${dest.length() / 1024} KB)")
                    toast("Video saved — it will play at startup")
                } else {
                    // Keep the document URI rather than losing the driver's choice.
                    sp.edit()
                        .putString("video_uri", uri.toString())
                        .putString("video_label", name)
                        .apply()
                    toast("Could not copy the video — using the picked file")
                }
                select(3)
            }
        }.start()
    }

    private fun queryDisplayName(uri: Uri): String? = try {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    } catch (_: Exception) {
        null
    }

    private fun extensionOf(name: String?): String {
        val ext = name?.substringAfterLast('.', "")?.lowercase(Locale.US) ?: ""
        return if (ext in setOf("mp4", "mkv", "webm", "3gp", "ts", "avi", "mov")) ".$ext" else ".mp4"
    }
}
