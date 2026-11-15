package com.example.carxx

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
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

/**
 * Small always-on-top dashboard shown over other apps (for example a map or
 * music player). It shows the current place, speed, driving time, trip distance
 * and average speed.
 *
 * The overlay is only visible while another app is in front — it steps aside for
 * the carx dashboard and for the welcome video. Drag it anywhere; tap × to hide.
 */
class MiniDashboard(context: Context) {

    private val ctx = context.applicationContext
    private val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val handler = Handler(Looper.getMainLooper())
    private val sp = Prefs.sp(ctx)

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

    private var dragStartX = 0
    private var dragStartY = 0
    private var dragRawX = 0f
    private var dragRawY = 0f
    private var dragging = false

    private val ticker = object : Runnable {
        override fun run() {
            if (!enabled) return
            updateContent()
            syncVisibility()
            handler.postDelayed(this, 1000L)
        }
    }

    fun setEnabled(on: Boolean) {
        enabled = on
        handler.removeCallbacks(ticker)
        if (!on) {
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

    /** Puts the card back in its default top-right corner. */
    fun resetPosition() {
        sp.edit().remove("mini_x").remove("mini_y").apply()
        val view = root ?: return
        val params = lp ?: return
        val width = view.width.takeIf { it > 0 } ?: dp(292)
        params.x = (ctx.resources.displayMetrics.widthPixels - width - dp(16)).coerceAtLeast(0)
        params.y = dp(64)
        clamp(params, width)
        try { wm.updateViewLayout(view, params) } catch (_: Exception) { }
    }

    private fun syncVisibility() {
        if (!enabled) {
            removeView()
            return
        }
        // The mini card is for other apps. Hide it while carx itself (or the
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
        val card = build()
        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_SYSTEM_ALERT
        }
        val width = dp(292)
        val screenW = ctx.resources.displayMetrics.widthPixels
        val params = WindowManager.LayoutParams(
            width,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = sp.getInt("mini_x", (screenW - width - dp(16)).coerceAtLeast(0))
            y = sp.getInt("mini_y", dp(64))
        }
        clamp(params, width)
        try {
            wm.addView(card, params)
        } catch (e: Exception) {
            logEvent(ctx, "MINI error: ${e.javaClass.simpleName}")
            return
        }
        root = card
        lp = params
        updateContent()
        card.alpha = 0f
        card.animate().alpha(1f).setDuration(220).start()
        logEvent(ctx, "MINI shown")
    }

    private fun removeView() {
        val view = root ?: return
        root = null
        lp = null
        try { wm.removeView(view) } catch (_: Exception) { }
    }

    private fun clamp(params: WindowManager.LayoutParams, width: Int) {
        val screenW = ctx.resources.displayMetrics.widthPixels
        val screenH = ctx.resources.displayMetrics.heightPixels
        val maxX = (screenW - width).coerceAtLeast(0)
        params.x = params.x.coerceIn(0, maxX)
        params.y = params.y.coerceIn(0, (screenH - dp(60)).coerceAtLeast(0))
    }

    private fun dp(v: Int) = (v * ctx.resources.displayMetrics.density).toInt()

    private fun build(): LinearLayout {
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(11), dp(14), dp(12))
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(0xF00B1B28.toInt(), 0xF00F2433.toInt())
            ).apply {
                cornerRadius = dp(18).toFloat()
                setStroke(dp(1), 0x556FE9D2)
            }
        }

        // ---- header: drag handle, live tag, close ----
        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(TextView(ctx).apply {
            text = "⋮⋮"
            setTextColor(0xFF566B80.toInt())
            textSize = 12f
            setPadding(0, 0, dp(8), 0)
        })
        val live = TextView(ctx).apply {
            text = "CARX  LIVE"
            setTextColor(0xFF35E0C4.toInt())
            textSize = 9f
            letterSpacing = 0.16f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        header.addView(live, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(TextView(ctx).apply {
            text = "×"
            setTextColor(0xFF8FA6BF.toInt())
            textSize = 20f
            gravity = Gravity.CENTER
            setPadding(dp(8), 0, dp(2), dp(2))
            setOnClickListener {
                Prefs.sp(ctx).edit().putBoolean(PREF_MINI_DASHBOARD, false).apply()
                logEvent(ctx, "MINI hidden by user")
                hide()
            }
        })
        card.addView(header)

        // ---- speed + unit ----
        val speedRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
            setPadding(0, dp(3), 0, 0)
        }
        speedText = TextView(ctx).apply {
            text = "0"
            setTextColor(Color.WHITE)
            textSize = 40f
            typeface = Typeface.create("sans-serif-black", Typeface.NORMAL)
        }
        speedRow.addView(speedText)
        unitText = TextView(ctx).apply {
            text = "km/h"
            setTextColor(0xFF8FA6BF.toInt())
            textSize = 12f
            setPadding(dp(6), 0, 0, dp(6))
        }
        speedRow.addView(unitText)
        card.addView(speedRow)

        // ---- current place ----
        placeText = TextView(ctx).apply {
            text = "SEARCHING…"
            setTextColor(0xFF6FE9D2.toInt())
            textSize = 17f
            letterSpacing = 0.02f
            typeface = Typeface.create("sans-serif-black", Typeface.NORMAL)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(0, dp(1), 0, 0)
        }
        card.addView(placeText)

        contextText = TextView(ctx).apply {
            text = "Detecting place from GPS"
            setTextColor(0xFF8FA6BF.toInt())
            textSize = 10f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(0, dp(1), 0, 0)
        }
        card.addView(contextText)

        // ---- time / distance / average ----
        val stats = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, 0)
        }
        timeText = miniStat(stats, "TIME", "0:00")
        distText = miniStat(stats, "DISTANCE", "0.0 km")
        avgText = miniStat(stats, "AVERAGE", "0 km/h")
        card.addView(stats)

        // ---- GPS / home footer ----
        gpsText = TextView(ctx).apply {
            text = "Waiting for GPS fix"
            setTextColor(0xFF566B80.toInt())
            textSize = 9f
            setPadding(0, dp(8), 0, 0)
        }
        card.addView(gpsText)

        // Drag from anywhere on the card (the × keeps its own click).
        card.setOnTouchListener { view, event ->
            val params = lp ?: return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dragStartX = params.x
                    dragStartY = params.y
                    dragRawX = event.rawX
                    dragRawY = event.rawY
                    dragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - dragRawX).toInt()
                    val dy = (event.rawY - dragRawY).toInt()
                    if (kotlin.math.abs(dx) > dp(3) || kotlin.math.abs(dy) > dp(3)) dragging = true
                    if (dragging) {
                        params.x = dragStartX + dx
                        params.y = dragStartY + dy
                        clamp(params, view.width.takeIf { it > 0 } ?: dp(292))
                        try { wm.updateViewLayout(view, params) } catch (_: Exception) { }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragging) {
                        Prefs.sp(ctx).edit()
                            .putInt("mini_x", params.x)
                            .putInt("mini_y", params.y)
                            .apply()
                    }
                    dragging = false
                    true
                }
                else -> false
            }
        }
        return card
    }

    private fun miniStat(parent: LinearLayout, label: String, initial: String): TextView {
        val column = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
        }
        column.addView(TextView(ctx).apply {
            text = label
            setTextColor(0xFF566B80.toInt())
            textSize = 8f
            letterSpacing = 0.12f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        })
        val value = TextView(ctx).apply {
            text = initial
            setTextColor(0xFFE8F6F4.toInt())
            textSize = 15f
            typeface = Typeface.create("sans-serif-black", Typeface.NORMAL)
            setPadding(0, dp(1), 0, 0)
        }
        column.addView(value)
        parent.addView(column, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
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
            when {
                city == null && place == null -> append("Detecting place from GPS")
                city == null -> append("Offline GPS • local area")
                place != null && !place.name.equals(city.name, ignoreCase = true) ->
                    append("Near ${city.name} • ${city.district} district")
                else -> append("${city.district} district")
            }
            if (DriveState.homeDistanceM >= 0) {
                append(" • home ")
                append(formatKm(DriveState.homeDistanceM / 1000.0))
            }
        }

        timeText?.text = formatClock(DriveState.tripSeconds)
        distText?.text = String.format(Locale.US, "%.1f km", DriveState.tripKm)
        avgText?.text = String.format(Locale.US, "%.0f km/h", DriveState.avgKmh)

        gpsText?.text = when {
            !DriveState.hasFix -> "Waiting for GPS fix"
            DriveState.accuracyM > 0f ->
                "GPS fixed • ±${DriveState.accuracyM.roundToInt()} m"
            else -> "GPS fixed"
        }
    }
}
