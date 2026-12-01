package com.example.carxx

import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Locale
import kotlin.math.roundToInt

/** Shared preference key for the floating mini dashboard switch. */
const val PREF_MINI_DASHBOARD = "mini_dashboard"

/** Runtime-only: × hides the strip until carx is opened again, without changing the setting. */
private const val PREF_MINI_DISMISSED = "mini_dismissed_until_app_open"

/**
 * Header-style always-on-top mini dashboard shown over other apps (for example a
 * map or the home screen). It stretches left to right across the top like a slim
 * status bar and shows the current place, speed, driving time, distance and
 * average speed.
 *
 * The overlay is only visible while another app is in front — it steps aside for
 * the carx dashboard and for the welcome video. Drag it vertically, double-tap to
 * reopen carx, or tap × to hide it until carx is opened again. Tapping × never
 * changes the "Show over other apps" setting.
 */
class MiniDashboard(context: Context) {

    private val ctx = context.applicationContext
    private val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val handler = Handler(Looper.getMainLooper())
    private val sp = Prefs.sp(ctx)

    /** Survives a service restart but is cleared as soon as carx is opened again. */
    private var dismissedUntilAppOpen: Boolean
        get() = sp.getBoolean(PREF_MINI_DISMISSED, false)
        set(value) { sp.edit().putBoolean(PREF_MINI_DISMISSED, value).apply() }

    private var root: LinearLayout? = null
    private var lp: WindowManager.LayoutParams? = null
    private var enabled = false
    private var permissionWarned = false

    private var speedText: TextView? = null
    private var unitText: TextView? = null
    private var placeText: TextView? = null
    private var contextText: TextView? = null
    private var timeText: TextView? = null
    private var distText: TextView? = null
    private var avgText: TextView? = null
    private var gpsText: TextView? = null

    private var dragStartY = 0
    private var dragRawY = 0f
    private var dragging = false
    private var lastTapAt = 0L

    private val ticker = object : Runnable {
        override fun run() {
            if (!enabled) return
            updateContent()
            syncVisibility()
            handler.postDelayed(this, 1000L)
        }
    }

    fun setEnabled(on: Boolean) {
        // A × dismissal lasts until carx is opened again — service restarts and
        // the 15-minute keep-alive must not bring the strip back in the meantime.
        enabled = on && !dismissedUntilAppOpen
        handler.removeCallbacks(ticker)
        if (!enabled) {
            removeView()
            return
        }
        updateContent()
        syncVisibility()
        handler.postDelayed(ticker, 1000L)
    }

    fun hide() {
        enabled = false
        handler.removeCallbacks(ticker)
        removeView()
    }

    /** Called by the × button: hide once, keeping the user's setting switched on. */
    fun hideUntilAppOpen() {
        dismissedUntilAppOpen = true
        hide()
    }

    /** Called when carx opens: allow the strip to show again on the next apply. */
    fun resumeAfterAppOpen() {
        if (!dismissedUntilAppOpen) return
        dismissedUntilAppOpen = false
        logEvent(ctx, "MINI ready after app open")
    }

    /** Puts the strip back to the top of the screen. */
    fun resetPosition() {
        sp.edit().remove("mini_y").apply()
        val view = root ?: return
        val params = lp ?: return
        params.y = 0
        clamp(params)
        try { wm.updateViewLayout(view, params) } catch (_: Exception) { }
    }

    private fun syncVisibility() {
        if (!enabled) {
            removeView()
            return
        }
        // The mini strip is for other apps/home. Hide it while carx itself (or the
        // welcome video, or the full-screen city welcome) owns the screen.
        val wanted = !DriveState.dashboardVisible &&
                !DriveState.welcomeVisible &&
                !DriveState.citySplashVisible
        if (wanted) {
            if (root == null) ensureView()
        } else {
            removeView()
        }
    }

    private fun ensureView() {
        if (root != null) return
        if (!Settings.canDrawOverlays(ctx)) {
            if (!permissionWarned) {
                permissionWarned = true
                logEvent(ctx, "MINI blocked: overlay permission missing")
            }
            return
        }
        val strip = build()
        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = sp.getInt("mini_y", 0)
        }
        clamp(params)
        try {
            wm.addView(strip, params)
        } catch (e: Exception) {
            logEvent(ctx, "MINI error: ${e.javaClass.simpleName}")
            return
        }
        root = strip
        lp = params
        updateContent()
        strip.alpha = 0f
        strip.animate().alpha(1f).setDuration(220).start()
        logEvent(ctx, "MINI shown")
    }

    private fun removeView() {
        val view = root ?: return
        root = null
        lp = null
        try { wm.removeView(view) } catch (_: Exception) { }
    }

    private fun clamp(params: WindowManager.LayoutParams) {
        val screenH = ctx.resources.displayMetrics.heightPixels
        params.x = 0
        params.y = params.y.coerceIn(0, (screenH - dp(48)).coerceAtLeast(0))
    }

    private fun dp(v: Int) = (v * ctx.resources.displayMetrics.density).toInt()

    private fun build(): LinearLayout {
        val theme = activeTheme()
        val strip = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(12), dp(14), dp(12))
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(
                    alphaColor(theme.bgTop, 0xF0),
                    alphaColor(theme.bgMid, 0xF0),
                    alphaColor(theme.bgTop, 0xF0)
                )
            ).apply {
                setStroke(dp(1), alphaColor(theme.accent, 0x55))
            }
        }

        // Close
        strip.addView(TextView(ctx).apply {
            text = "×"
            setTextColor(theme.muted)
            textSize = 20f
            gravity = Gravity.CENTER
            setPadding(dp(4), 0, dp(10), 0)
            setOnClickListener {
                logEvent(ctx, "MINI hidden until app opens")
                hideUntilAppOpen()
            }
        })

        // Speed block
        val speedBlock = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
        }
        speedText = TextView(ctx).apply {
            text = "0"
            setTextColor(theme.text)
            textSize = 34f
            includeFontPadding = false
            typeface = Typeface.create("sans-serif-black", Typeface.NORMAL)
        }
        speedBlock.addView(speedText)
        unitText = TextView(ctx).apply {
            text = "km/h"
            setTextColor(theme.muted)
            textSize = 13f
            setPadding(dp(4), 0, 0, dp(4))
        }
        speedBlock.addView(unitText)
        strip.addView(speedBlock, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { marginEnd = dp(12) })

        // Place + context (takes remaining space)
        val placeCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
        }
        placeText = TextView(ctx).apply {
            text = "SEARCHING…"
            setTextColor(theme.accent)
            textSize = 18f
            letterSpacing = 0.02f
            typeface = Typeface.create("sans-serif-black", Typeface.NORMAL)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        placeCol.addView(placeText)
        contextText = TextView(ctx).apply {
            text = "Detecting place from GPS"
            setTextColor(theme.muted)
            textSize = 12f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        placeCol.addView(contextText)
        strip.addView(placeCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(10)
        })

        // Stats in a row
        timeText = headerStat(strip, "DRIVING TIME", "0:00")
        distText = headerStat(strip, "DIST", "0.0 km")
        avgText = headerStat(strip, "AVG", "0 km/h")

        // GPS/status
        gpsText = TextView(ctx).apply {
            text = "GPS…"
            setTextColor(theme.muted)
            textSize = 12f
            maxLines = 1
            setPadding(dp(8), 0, 0, 0)
        }
        strip.addView(gpsText, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ))

        // Drag vertically anywhere on the strip (× keeps its own click).
        strip.setOnTouchListener { view, event ->
            val params = lp ?: return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dragStartY = params.y
                    dragRawY = event.rawY
                    dragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dy = (event.rawY - dragRawY).toInt()
                    if (kotlin.math.abs(dy) > dp(3)) dragging = true
                    if (dragging) {
                        lastTapAt = 0L
                        params.y = dragStartY + dy
                        clamp(params)
                        try { wm.updateViewLayout(view, params) } catch (_: Exception) { }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragging) {
                        sp.edit().putInt("mini_y", params.y).apply()
                    } else if (event.actionMasked == MotionEvent.ACTION_UP) {
                        val now = SystemClock.uptimeMillis()
                        if (now - lastTapAt <= 350L) {
                            openCarxFromOverlay(ctx, "MINI double tap")
                            lastTapAt = 0L
                        } else {
                            lastTapAt = now
                        }
                    }
                    dragging = false
                    true
                }
                else -> false
            }
        }
        return strip
    }

    private fun headerStat(parent: LinearLayout, label: String, initial: String): TextView {
        val theme = activeTheme()
        val column = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(8), 0, dp(8), 0)
        }
        column.addView(TextView(ctx).apply {
            text = label
            setTextColor(theme.muted)
            textSize = if (label.length > 6) 8.5f else 10f
            letterSpacing = if (label.length > 6) 0.05f else 0.12f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            maxLines = 1
        })
        val value = TextView(ctx).apply {
            text = initial
            setTextColor(theme.text)
            textSize = 15f
            typeface = Typeface.create("sans-serif-black", Typeface.NORMAL)
            setPadding(0, dp(1), 0, 0)
        }
        column.addView(value)
        parent.addView(column, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        return value
    }

    private fun updateContent() {
        val speed = DriveState.speedKmh.roundToInt().coerceAtLeast(0)
        speedText?.text = speed.toString()
        unitText?.text = "km/h"
        placeText?.text = (DriveState.currentPlace?.name ?: DriveState.currentCity?.name
            ?: "SEARCHING…").uppercase()

        contextText?.text = buildString {
            val city = DriveState.currentCity
            val place = DriveState.currentPlace
            val district = DriveState.currentDistrict ?: city?.district
            val state = DriveState.currentState
            when {
                city == null && place == null -> append("Detecting place from GPS")
                city == null -> append("Offline GPS • local area")
                place != null && !place.name.equals(city.name, ignoreCase = true) ->
                    append("Near ${city.name} • ${district ?: "local area"}")
                else -> append("${district ?: "Local"} district")
            }
            if (!state.isNullOrBlank()) append(" • $state")
            if (DriveState.homeDistanceM >= 0) {
                append(" • home ")
                append(formatKm(DriveState.homeDistanceM / 1000.0))
            }
        }

        timeText?.text = formatClock(DriveState.tripSeconds)
        distText?.text = String.format(Locale.US, "%.1f km", DriveState.tripKm)
        avgText?.text = String.format(Locale.US, "%.0f km/h", DriveState.avgKmh)

        gpsText?.text = when {
            !DriveState.hasFix -> "GPS…"
            DriveState.accuracyM > 0f ->
                "GPS ±${DriveState.accuracyM.roundToInt()}m"
            else -> "GPS ok"
        }
    }
}
