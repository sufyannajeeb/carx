package com.example.carxx

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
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
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

// ---------- Dark palette ----------
private val C_BG_TOP = 0xFF071018.toInt()
private val C_BG_MID = 0xFF0B1B28.toInt()
private val C_BG_BOTTOM = 0xFF050B12.toInt()
private val C_CARD_TOP = 0xFF152134.toInt()
private val C_CARD_BOTTOM = 0xFF0F1826.toInt()
private val C_CARD_STROKE = 0xFF243550.toInt()
private val C_TEAL = 0xFF35E0C4.toInt()
private val C_BLUE = 0xFF3B82F6.toInt()
private val C_TEXT = 0xFFE8F6F4.toInt()
private val C_MUTED = 0xFF8FA6BF.toInt()
private val C_DANGER = 0xFFFF8A8A.toInt()
private val C_INPUT = 0xFF0B1522.toInt()
private val C_INPUT_STROKE = 0xFF2A4058.toInt()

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

    /** True between onStart and onStop — a real app-open, not a dialog resume. */
    private var foregroundEntry = false

    /** Set when the video was just launched so returning from it does not replay. */
    private var skipVideoOnNextResume = false

    private val ui = Handler(Looper.getMainLooper())
    private var gauge: SpeedGaugeView? = null
    private var compass: CompassView? = null
    private var azimuthDeg = 0f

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
    private var tripWindowValue: TextView? = null
    private var majorCityValue: TextView? = null

    // Mileage page
    private var litresInput: EditText? = null
    private var kmInput: EditText? = null
    private var mileageResult: TextView? = null
    private var mileagePendingValue: TextView? = null
    private var lastSavedResult: String? = null

    private val sensorManager by lazy { getSystemService(SensorManager::class.java) }
    private var accelValues: FloatArray? = null
    private var magValues: FloatArray? = null

    private val sensorListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            when (event.sensor.type) {
                Sensor.TYPE_ACCELEROMETER -> accelValues = event.values.clone()
                Sensor.TYPE_MAGNETIC_FIELD -> magValues = event.values.clone()
            }
            val a = accelValues ?: return
            val m = magValues ?: return
            val r = FloatArray(9)
            val i = FloatArray(9)
            if (SensorManager.getRotationMatrix(r, i, a, m)) {
                val o = FloatArray(3)
                SensorManager.getOrientation(r, o)
                azimuthDeg = ((Math.toDegrees(o[0].toDouble()) + 360.0) % 360.0).toFloat()
                compass?.azimuth = azimuthDeg
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) { }
    }

    private val ticker = object : Runnable {
        override fun run() {
            updateLiveViews()
            ui.postDelayed(this, 500)
        }
    }

    private fun updateLiveViews() {
        gauge?.speedKmh = DriveState.speedKmh
        compass?.azimuth = azimuthDeg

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

    /** "Near Changanassery • Kottayam district", always title case for readability. */
    private fun localityContext(): String {
        val city = DriveState.currentCity ?: return when {
            DriveState.currentPlace != null -> "Local area • offline GPS"
            else -> "Detecting place offline from GPS"
        }
        val place = DriveState.currentPlace
        val homeTown = if (city.name == HOMETOWN) " • Home town" else ""
        return if (place != null && !place.name.equals(city.name, ignoreCase = true)) {
            "Near ${city.name} • ${city.district} district$homeTown"
        } else {
            "${city.district} district$homeTown"
        }
    }

    /** Avoids needless re-layout and accessibility churn on a 500 ms tick. */
    private fun TextView.setIfChanged(value: String) {
        if (text?.toString() != value) text = value
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(C_BG_TOP, C_BG_MID, C_BG_BOTTOM)
            )
        }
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

        root.addView(buildHeader(), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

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

        applyHomeAlias()
        buildNav()
        select(0)
    }

    override fun onResume() {
        super.onResume()
        if (!::content.isInitialized) return
        DriveState.dashboardVisible = true
        // Play the welcome video whenever the app comes to the foreground. The
        // saved repeat interval decides whether it is actually due, and the skip
        // flag stops the return from the video itself from starting it again.
        if (foregroundEntry && !skipVideoOnNextResume) {
            skipVideoOnNextResume = welcomeOnDashboardOpen(this, firstOpen = true)
        } else {
            skipVideoOnNextResume = false
        }
        foregroundEntry = false
        select(selected)
        startServiceSafely()
        registerSensors()
        ui.removeCallbacks(ticker)
        ui.post(ticker)
    }

    override fun onStart() {
        super.onStart()
        foregroundEntry = true
    }

    override fun onStop() {
        foregroundEntry = false
        super.onStop()
    }

    override fun onPause() {
        DriveState.dashboardVisible = false
        ui.removeCallbacks(ticker)
        try { sensorManager.unregisterListener(sensorListener) } catch (_: Exception) { }
        super.onPause()
    }

    private fun registerSensors() {
        try {
            sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let {
                sensorManager.registerListener(sensorListener, it, SensorManager.SENSOR_DELAY_UI)
            }
            sensorManager.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)?.let {
                sensorManager.registerListener(sensorListener, it, SensorManager.SENSOR_DELAY_UI)
            }
        } catch (_: Exception) { }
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
            setTextColor(0xFF04121A.toInt())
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
            setTextColor(Color.WHITE)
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
                        intArrayOf(0xFF153A44.toInt(), 0xFF102C3A.toInt())
                    ).apply {
                        cornerRadius = dp(16).toFloat()
                        setStroke(dp(1), 0xFF2E7D75.toInt())
                    }
                } else {
                    rounded(0x00000000, 16)
                }
                isClickable = true
                isFocusable = true
                setOnClickListener { select(index) }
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
                setTextColor(if (active) 0xFF9AD9CE.toInt() else 0xFF6E8399.toInt())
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
            setTextColor(0xFF566B80.toInt())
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
            setTextColor(0xFF6FE9D2.toInt())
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
                intArrayOf(C_INPUT_STROKE, 0xFF1E7F72.toInt())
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
            if (ok) 0x1A35E0C4 else 0x1AFF6B6B,
            20,
            if (ok) 0x5535E0C4 else 0x55FF6B6B
        )
    }

    private fun pill(text: String): TextView = TextView(this).apply {
        this.text = text
        setTextColor(C_TEAL)
        textSize = 10f
        letterSpacing = 0.12f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setPadding(dp(12), dp(7), dp(12), dp(7))
        background = rounded(0x1A35E0C4, 20, 0x5535E0C4)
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
        setBackgroundColor(0x1A8FA6BF)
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
            setTextColor(if (primary) 0xFF04121A.toInt() else 0xFFCFE8E2.toInt())
            background = if (primary) {
                GradientDrawable(
                    GradientDrawable.Orientation.TL_BR,
                    intArrayOf(C_TEAL, C_BLUE)
                ).apply { cornerRadius = dp(14).toFloat() }
            } else {
                rounded(0x00000000, 14, 0xFF2E4A5E.toInt())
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

    private fun formatDuration(seconds: Long): String = formatClock(seconds)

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
            setPadding(dp(pad), dp(if (compact) 8 else 14), dp(pad), dp(if (compact) 8 else 14))
            background = rounded(C_INPUT, 16, 0xFF1E2F45.toInt())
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
            setTextColor(Color.WHITE)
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
        dashCityValue = TextView(this).apply {
            text = "SEARCHING…"
            setTextColor(Color.WHITE)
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
        here.addView(dashCityValue)
        dashDistrictValue = TextView(this).apply {
            text = "Detecting place offline from GPS"
            setTextColor(0xFF8FE9D8.toInt())
            textSize = 13f
            letterSpacing = 0.02f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(0, dp(1), 0, 0)
        }
        here.addView(dashDistrictValue)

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
        durationValue = statTile(stats, "DRIVING TIME", "0:00", "", 1.15f, compact = true)
        avgValue = statTile(stats, "AVERAGE", "0", "km/h", 1f, compact = true)
        root.addView(stats, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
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
            text = "Trip resets in 24 h"
            setTextColor(C_MUTED)
            textSize = 10f
            setPadding(0, dp(1), 0, 0)
        }
        footerTexts.addView(tripWindowValue)
        footer.addView(footerTexts, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))

        val reset = button("Reset trip") { resetTrip() }.apply {
            textSize = 13f
            minimumHeight = dp(38)
            minHeight = dp(38)
            setPadding(dp(14), dp(6), dp(14), dp(6))
        }
        footer.addView(reset, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        root.addView(footer, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            topMargin = dp(6)
        })

        return root
    }

    private fun resetTrip() {
        DriveState.resetTrip()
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
                                setTextColor(Color.WHITE)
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
            setHintTextColor(0xFF566B80.toInt())
            setText(initial)
            setTextColor(Color.WHITE)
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
                setTextColor(Color.WHITE)
                textSize = 38f
                letterSpacing = 0.02f
                typeface = Typeface.create("sans-serif-black", Typeface.NORMAL)
                setPadding(0, dp(10), 0, 0)
            }
            current.addView(cityValue)
            districtValue = TextView(this).apply {
                text = "Detecting place offline from GPS"
                setTextColor(0xFF8FE9D8.toInt())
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
                "A green banner appears as soon as you are within 10 m of home, from any direction.",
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
                "Plays when you open carx, and at most once per chosen interval."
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
                "Choose “Every time” to play whenever carx opens. " +
                        "Preview always plays. Reset timer allows the next app open to play it."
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
                tv.setTextColor(Color.WHITE)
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
                tv.setTextColor(0xFFE6F7F4.toInt())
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
            setPopupBackgroundDrawable(rounded(0xFF101A29.toInt(), 14, C_INPUT_STROKE))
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
                "Required for the full-screen city welcome and the mini dashboard.",
                statusPill(Settings.canDrawOverlays(this@MainActivity))
            ))
            addButton(setup, "Allow display over other apps") { openOverlaySettings() }
            addButton(setup, "Preview town welcome (1 km arrival)") {
                if (!Settings.canDrawOverlays(this)) {
                    toast("Allow “Display over other apps” first")
                    openOverlaySettings()
                } else {
                    val city = DriveState.currentCity
                        ?: CITIES.first { it.name == HOMETOWN }
                    PlaceBanner(this).showTown(city)
                }
            }
            addButton(setup, "Preview district welcome") {
                if (!Settings.canDrawOverlays(this)) {
                    toast("Allow “Display over other apps” first")
                    openOverlaySettings()
                } else {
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

            if (Build.VERSION.SDK_INT >= 33) {
                setup.addView(divider())
                setup.addView(settingRow(
                    "Notifications",
                    "Shows the “carx running” status notification.",
                    statusPill(hasNotifications())
                ))
                addButton(setup, "Allow notifications") {
                    requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIF)
                }
            }
            addCard(list, setup)

            val miniCard = card(
                "MINI DASHBOARD",
                "A small floating card over maps, music and other apps — speed, place, " +
                        "driving time, distance and average speed. Drag it anywhere, tap × to hide."
            )
            miniCard.addView(settingRow(
                "Show over other apps",
                "Stays visible while another app is in front. It hides when carx opens.",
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
                            "full-screen city welcome."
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
                "Open carx automatically after restart",
                "Shows this dashboard by itself when Android powers on.",
                toggle(Prefs.sp(this).getBoolean("open_on_boot", true)) { on ->
                    Prefs.sp(this).edit().putBoolean("open_on_boot", on).apply()
                }
            ))
            boot.addView(divider())
            boot.addView(settingRow(
                "Open when the screen wakes",
                "Ignition / wake opens the dashboard on head units that only suspend.",
                toggle(Prefs.sp(this).getBoolean("open_on_wake", true)) { on ->
                    Prefs.sp(this).edit().putBoolean("open_on_wake", on).apply()
                }
            ))
            boot.addView(divider())
            boot.addView(settingRow(
                "Use carx as the home screen",
                "Most reliable auto-start: Android treats carx as its launcher.",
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
                        "• Opens the dashboard again several times after boot if the launcher is slow.\n" +
                        "• Shows a full-screen “Welcome to <city>” splash.\n" +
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
                "Open the app once after installing and restart the unit. If the head unit " +
                        "shows another launcher when it powers on, switch on “Use carx as the home " +
                        "screen” above — that is the only 100% reliable auto-start. Some units " +
                        "also need “Auto start” or “Startup manager” allowed in device settings."
            ))
            addCard(list, boot)
        }
    }

    // ---------- Page 5: log ----------
    private fun logPage(): View {
        return page { list ->
            val log = card(
                "EVENT LOG",
                "Rolling 24-hour history. Older entries are replaced automatically."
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
                this.text = text.ifBlank { "No events in the last 24 hours." }
                setTextColor(0xFFB8F3E8.toInt())
                textSize = 12f
                typeface = Typeface.MONOSPACE
                setPadding(dp(14), dp(14), dp(14), dp(14))
                background = rounded(0xFF0B1320.toInt(), 14, 0xFF1E2F45.toInt())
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

    private fun hasNotifications(): Boolean =
        Build.VERSION.SDK_INT < 33 ||
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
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
