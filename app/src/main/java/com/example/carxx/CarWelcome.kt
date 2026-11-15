package com.example.carxx

import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
import android.app.*
import android.content.*
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.*
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.min

// ---------- Settings storage ----------
object Prefs {
    fun sp(c: Context): SharedPreferences = c.getSharedPreferences("car", Context.MODE_PRIVATE)
}

// ---------- Version-safe service start (API 23+) ----------
fun Context.startTripService(intent: Intent) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        startForegroundService(intent)
    } else {
        startService(intent)
    }
}

// ---------- How often the welcome video may play again ----------
val WELCOME_INTERVALS = listOf(
    0 to "Every time",
    1 to "1 minute",
    5 to "5 minutes",
    15 to "15 minutes",
    30 to "30 minutes",
    60 to "1 hour",
    120 to "2 hours",
    240 to "4 hours",
    480 to "8 hours",
    720 to "12 hours",
    1440 to "24 hours"
)
const val DEFAULT_WELCOME_INTERVAL_MIN = 480

/**
 * How long after switching the unit on the startup video is still considered due.
 * Some head units start carx themselves instead of sending BOOT_COMPLETED, and the
 * elapsed-realtime check covers that case (uptime starts again at power-on).
 */
private const val POWER_ON_WINDOW_MS = 15 * 60_000L

// ---------- Event log (rolling 24-hour window) ----------
const val RETENTION_MS = 24 * 60 * 60 * 1000L

fun logEvent(c: Context, text: String) {
    // Also mirrored to logcat so the behaviour can be checked from adb without a UI.
    Log.i("carx", text)
    val sp = Prefs.sp(c)
    val now = System.currentTimeMillis()
    // Entries are stored as "<epochMillis>|<text>" so old ones can be replaced after 24 h.
    val lines = pruneLogEntries(sp.getString("log", "") ?: "", now - RETENTION_MS)
    val out = (lines + "$now|$text").takeLast(60).joinToString("\n")
    sp.edit().putString("log", out).apply()
}

/** Keeps only log lines newer than [cutoffMs]; drops legacy lines that have no timestamp. */
fun pruneLogEntries(raw: String, cutoffMs: Long): List<String> =
    raw.split("\n")
        .filter { it.isNotBlank() }
        .filter { line -> (line.substringBefore('|').toLongOrNull() ?: 0L) >= cutoffMs }

/** Readable log text with anything older than 24 hours already dropped. */
fun readLog(c: Context): String {
    val cutoff = System.currentTimeMillis() - RETENTION_MS
    val fmt = SimpleDateFormat("dd MMM HH:mm:ss", Locale.US)
    return pruneLogEntries(Prefs.sp(c).getString("log", "") ?: "", cutoff)
        .map { line ->
            val at = line.substringBefore('|').toLongOrNull() ?: 0L
            fmt.format(Date(at)) + "  " + line.substringAfter('|')
        }
        .joinToString("\n")
}

// ---------- Welcome video ----------
/** Private copy of the chosen video, so playback survives reboots and unplugged USB drives. */
fun internalVideoFile(c: Context): File? =
    c.filesDir.listFiles()
        ?.filter { it.isFile && it.name.startsWith("welcome_video") }
        ?.maxByOrNull { it.lastModified() }

/**
 * Opens the full-screen welcome video right away.
 *
 * [token] identifies this particular request: [WelcomeActivity] records the token it
 * was opened with, so a retry alarm can tell whether the video already reached the
 * screen instead of launching a second copy.
 */
fun startWelcomeActivity(c: Context, source: String, token: Long): Boolean {
    if (Prefs.sp(c).getString("video_uri", null) == null) {
        logEvent(c, "VIDEO $source -> skipped (no video)")
        return false
    }
    return try {
        c.startActivity(
            Intent(c, WelcomeActivity::class.java)
                .putExtra("welcome_token", token)
                .addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_CLEAR_TOP or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP
                )
        )
        logEvent(c, "VIDEO open ($source)")
        true
    } catch (e: Exception) {
        logEvent(c, "VIDEO start blocked: ${e.javaClass.simpleName}")
        false
    }
}

/**
 * Plays the welcome video if the matching trigger is enabled.
 *
 * [requireAppOpenToggle] uses "Play when carx opens", [requireBootToggle]
 * uses "Play on system start" and the default uses the ignition/wake toggle,
 * so switching one off does not silently disable another.
 */
fun launchWelcome(
    c: Context,
    source: String,
    force: Boolean = false,
    requireBootToggle: Boolean = false,
    requireAppOpenToggle: Boolean = false
) {
    val sp = Prefs.sp(c)
    val allowed = when {
        requireAppOpenToggle -> sp.getBoolean("video_on_open", true)
        requireBootToggle || force -> sp.getBoolean("video_on_boot", true)
        else -> sp.getBoolean("video_enabled", true)
    }
    if (!allowed) {
        logEvent(c, "$source -> skipped (disabled)")
        return
    }
    if (sp.getString("video_uri", null) == null) {
        logEvent(c, "$source -> skipped (no video)")
        return
    }

    val intervalMin = sp.getInt("welcome_interval_min", DEFAULT_WELCOME_INTERVAL_MIN)
        .coerceAtLeast(0)
    val now = System.currentTimeMillis()
    val last = sp.getLong("last_welcome", 0L)

    if (!force && intervalMin > 0 && now - last < intervalMin * 60_000L) {
        val minsAgo = ((now - last) / 60_000L).coerceAtLeast(0)
        logEvent(c, "$source -> skipped (played ${minsAgo}m ago, repeat every ${intervalMin}m)")
        return
    }
    sp.edit()
        .putLong("last_welcome", now)
        .putLong("welcome_token", now)
        .putBoolean("welcome_pending", true)
        .putLong("welcome_attempt_at", now)
        .putString("welcome_source", source)
        .apply()
    logEvent(c, "$source -> PLAYING video")

    // Start immediately: the activity comes to the front even while the dashboard
    // is still booting, and no user tap is needed.
    startWelcomeActivity(c, source, now)
    // Android 10+ may swallow the start until the app is allowed to draw overlays,
    // so try again a few seconds later.
    scheduleWelcomeRetry(c, 3_500L, 0)
}

/**
 * Retries a welcome video that never reached the screen. The alarm fires
 * [StartupReceiver] with `welcome_retry = true`.
 */
fun scheduleWelcomeRetry(c: Context, delayMs: Long, attempt: Int) {
    try {
        val am = c.getSystemService(AlarmManager::class.java)
        val pi = PendingIntent.getBroadcast(
            c, 300 + attempt,
            Intent(c, StartupReceiver::class.java)
                .putExtra("welcome_retry", true)
                .putExtra("attempt", attempt),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val at = System.currentTimeMillis() + delayMs
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        } else {
            am.set(AlarmManager.RTC_WAKEUP, at, pi)
        }
    } catch (e: Exception) {
        logEvent(c, "VIDEO retry not scheduled: ${e.javaClass.simpleName}")
    }
}

fun retryWelcome(c: Context, attempt: Int) {
    val sp = Prefs.sp(c)
    val token = sp.getLong("welcome_token", 0L)
    if (token <= 0L) return
    val alreadyShown = sp.getLong("welcome_seen_token", -1L) == token
    if (alreadyShown || !sp.getBoolean("welcome_pending", false)) {
        logEvent(c, "VIDEO retry #${attempt + 1} -> already on screen")
        return
    }
    logEvent(c, "VIDEO retry #${attempt + 1}")
    val started = startWelcomeActivity(c, "RETRY#${attempt + 1}", token)
    if (!started) notifyWelcomeReady(c, token)
    if (attempt < 2) {
        scheduleWelcomeRetry(c, 4_000L, attempt + 1)
    } else {
        // Keep "pending" set instead of giving up. The next time the dashboard is
        // opened the video starts from the foreground, which Android never blocks.
        logEvent(c, "VIDEO still pending (will play when carx opens)")
        notifyWelcomeReady(c, token)
    }
}

/** Records the moment the unit was switched on (even when no boot broadcast arrives). */
fun markPowerOn(c: Context, source: String) {
    Prefs.sp(c).edit().putLong("power_on_at", System.currentTimeMillis()).apply()
    recordBootCount(c)
    logEvent(c, "POWER ON ($source)")
}

/**
 * Android's boot counter. It changes only on a real system reboot — not on
 * screen-off or suspend — so it also proves a power-on on units that never
 * deliver BOOT_COMPLETED to third-party apps.
 */
fun bootCount(c: Context): Int = try {
    Settings.Global.getInt(c.contentResolver, Settings.Global.BOOT_COUNT, -1)
} catch (_: Exception) {
    -1
}

fun recordBootCount(c: Context) {
    val n = bootCount(c)
    if (n > 0) Prefs.sp(c).edit().putInt("boot_count_seen", n).apply()
}

/** True when this process started close enough to power-on that the video is still due. */
fun poweredOnRecently(c: Context): Boolean {
    val sp = Prefs.sp(c)
    val powerAt = sp.getLong("power_on_at", 0L)
    if (powerAt > 0L && System.currentTimeMillis() - powerAt < POWER_ON_WINDOW_MS) return true
    val n = bootCount(c)
    val seen = sp.getInt("boot_count_seen", -1)
    if (n > 0 && seen > 0 && n != seen) return true
    // No broadcast at all: many head units just start their home app. The Linux
    // uptime is still small right after a cold power-on.
    return SystemClock.elapsedRealtime() < POWER_ON_WINDOW_MS
}

/**
 * Plays the welcome video when carx comes to the foreground.
 *
 * Opening the app is now the trigger — a reboot does not start the video by
 * itself. Because the dashboard is visible, Android never blocks this start.
 * The saved repeat interval still prevents the video from playing on every
 * resume.
 *
 * [firstOpen] is true for the first resume after the app was opened from the
 * launcher / home screen (or brought back from the background).
 */
fun welcomeOnDashboardOpen(c: Context, firstOpen: Boolean): Boolean {
    val sp = Prefs.sp(c)
    if (DriveState.welcomeVisible) return false
    if (sp.getString("video_uri", null) == null) return false

    if (sp.getBoolean("welcome_pending", false)) {
        // A previous start request could not reach the screen. Finish it now
        // that the app is in the foreground.
        var token = sp.getLong("welcome_token", 0L)
        if (token <= 0L) {
            token = System.currentTimeMillis()
            sp.edit().putLong("welcome_token", token).apply()
        }
        logEvent(c, "VIDEO app open -> pending")
        return startWelcomeActivity(c, "APP OPEN", token)
    }

    if (!firstOpen) return false
    if (!sp.getBoolean("video_on_open", true)) {
        logEvent(c, "VIDEO app open -> skipped (disabled)")
        return false
    }
    logEvent(c, "VIDEO app open")
    launchWelcome(c, "APP OPEN", requireAppOpenToggle = true)
    return true
}

/**
 * Fallback for units that refuse background activity starts: a full-screen intent
 * notification opens the video without the driver hunting for the app.
 */
fun notifyWelcomeReady(c: Context, token: Long) {
    val sp = Prefs.sp(c)
    if (sp.getLong("welcome_seen_token", -1L) == token) return
    try {
        val nm = c.getSystemService(NotificationManager::class.java)
        val pi = PendingIntent.getActivity(
            c, 11,
            Intent(c, WelcomeActivity::class.java)
                .putExtra("welcome_token", token)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(
                    "welcome", "carx welcome video", NotificationManager.IMPORTANCE_HIGH
                )
            )
            Notification.Builder(c, "welcome")
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(c)
        }
        builder.setContentTitle("carx welcome video")
            .setContentText("Tap to play the welcome video")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentIntent(pi)
            .setFullScreenIntent(pi, true)
            .setAutoCancel(true)
            .setPriority(Notification.PRIORITY_HIGH)
        nm.notify(11, builder.build())
        logEvent(c, "VIDEO fallback notification")
    } catch (e: Exception) {
        logEvent(c, "VIDEO notification failed: ${e.javaClass.simpleName}")
    }
}

// ---------- Open the dashboard automatically ----------
/**
 * Brings the dashboard to the front. Android 10+ blocks activity starts from the
 * background unless the app holds "Display over other apps" — which carx already
 * needs for its city banners. The SYSTEM page asks for that permission.
 */
fun launchDashboard(c: Context, source: String): Boolean {
    if (DriveState.welcomeVisible) {
        // Never cover the welcome video with the dashboard.
        logEvent(c, "$source -> dashboard deferred (welcome video)")
        return false
    }
    return try {
        c.startActivity(
            Intent(c, MainActivity::class.java).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
        )
        logEvent(c, "$source -> OPEN dashboard")
        true
    } catch (e: Exception) {
        logEvent(c, "$source -> dashboard blocked (${e.javaClass.simpleName})")
        false
    }
}

/**
 * The boot broadcast can arrive before the launcher is ready (and some head
 * units only send it late), so the dashboard is opened again a few times.
 */
fun scheduleStartupRetry(c: Context, delayMs: Long = 6_000L, attempt: Int = 0) {
    try {
        val am = c.getSystemService(AlarmManager::class.java)
        val pi = PendingIntent.getBroadcast(
            c, 200 + attempt,
            Intent(c, StartupReceiver::class.java).putExtra("attempt", attempt),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val at = System.currentTimeMillis() + delayMs
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        } else {
            am.set(AlarmManager.RTC_WAKEUP, at, pi)
        }
    } catch (e: Exception) {
        logEvent(c, "STARTUP retry not scheduled: ${e.javaClass.simpleName}")
    }
}

class StartupReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.getBooleanExtra("welcome_retry", false)) {
            retryWelcome(c, i.getIntExtra("attempt", 0))
            return
        }
        val attempt = i.getIntExtra("attempt", 0)
        logEvent(c, "STARTUP retry #${attempt + 1}")
        try { c.startTripService(Intent(c, TripService::class.java)) } catch (_: Exception) { }
        if (Prefs.sp(c).getBoolean("open_on_boot", true)) {
            launchDashboard(c, "RETRY#${attempt + 1}")
            if (!Settings.canDrawOverlays(c)) notifyDashboardReady(c)
        }
        if (attempt < 4) {
            // Head units take a long time to finish booting. Keep trying for a
            // couple of minutes so the dashboard eventually comes to the front.
            val nextDelay = when (attempt) {
                0 -> 10_000L
                1 -> 20_000L
                2 -> 30_000L
                else -> 45_000L
            }
            scheduleStartupRetry(c, nextDelay, attempt + 1)
        }
    }
}

/** Last-resort fallback: a heads-up notification the driver can tap. */
fun notifyDashboardReady(c: Context) {
    try {
        val nm = c.getSystemService(NotificationManager::class.java)
        val pi = PendingIntent.getActivity(
            c, 9,
            Intent(c, MainActivity::class.java).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            ),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel("startup", "carx startup", NotificationManager.IMPORTANCE_HIGH)
            )
            Notification.Builder(c, "startup")
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(c)
        }
        builder.setContentTitle("carx is ready")
            .setContentText("Tap to open the dashboard")
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentIntent(pi)
            .setFullScreenIntent(pi, true)
            .setAutoCancel(true)
            .setPriority(Notification.PRIORITY_HIGH)
        nm.notify(9, builder.build())
    } catch (e: Exception) {
        logEvent(c, "startup notification failed: ${e.javaClass.simpleName}")
    }
}

// ---------- Animated, silent banner drawn over any app ----------
class PlaceBanner(context: Context) {

    private val ctx = context.applicationContext
    private val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val handler = Handler(Looper.getMainLooper())
    private var current: View? = null
    private var pulse: ObjectAnimator? = null
    private var dismissTask: Runnable? = null

    private fun dp(v: Int) = (v * ctx.resources.displayMetrics.density).toInt()

    fun showCity(city: City, boot: Boolean): Boolean {
        val title = if (boot) "YOU ARE IN" else "WELCOME TO"
        val sub = when {
            city.name == HOMETOWN -> "HOME TOWN • ${city.district.uppercase()} DISTRICT"
            boot -> "HAVE A SAFE JOURNEY\n${city.district.uppercase()} DISTRICT"
            else -> "${city.district.uppercase()} DISTRICT"
        }
        return showSplash(title, city.name, sub, SplashStyle.CITY)
    }

    /**
     * Town-centre greeting: shown only when the vehicle actually reaches the town
     * (about 1 km around its centre), not merely when the district changes. It uses
     * the teal city style so it is clearly different from the amber district splash.
     */
    fun showTown(city: City): Boolean =
        showSplash(
            "WELCOME TO",
            city.name,
            "${city.district.uppercase()} DISTRICT • TOWN CENTRE\nDRIVE SAFE",
            SplashStyle.TOWN
        )

    /**
     * District-border greeting: a separate, amber-styled splash. Entering a new
     * district can fire this, and reaching the town inside it can fire [showTown]
     * later — the two are independent so the town greeting is never suppressed.
     */
    fun showDistrict(district: String): Boolean =
        showSplash(
            "YOU HAVE ENTERED",
            "${district.uppercase()} DISTRICT",
            "NEW DISTRICT • DRIVE SAFE",
            SplashStyle.DISTRICT
        )

    fun showHome(): Boolean =
        show("YOU HAVE REACHED", "HOME", "SAFELY • KEEP THE VEHICLE IN IDLE\nBEFORE TURNING OFF", homeStyle = true)

    private fun show(title: String, name: String, sub: String, homeStyle: Boolean): Boolean {
        if (!Settings.canDrawOverlays(ctx)) {
            logEvent(ctx, "BANNER blocked: overlay permission missing")
            return false
        }
        handler.post { build(title, name, sub, homeStyle) }
        return true
    }

    private enum class SplashStyle { CITY, TOWN, DISTRICT }

    /** Full-screen "WELCOME TO <city>" splash, drawn over whatever app is in front. */
    private fun showSplash(
        title: String,
        name: String,
        sub: String,
        style: SplashStyle
    ): Boolean {
        if (!Settings.canDrawOverlays(ctx)) {
            logEvent(ctx, "SPLASH blocked: overlay permission missing")
            return false
        }
        handler.post { buildSplash(title, name, sub, style) }
        return true
    }

    private fun remove() {
        dismissTask?.let { handler.removeCallbacks(it) }
        pulse?.cancel()
        pulse = null
        current?.let { try { wm.removeView(it) } catch (_: Exception) { } }
        current = null
        DriveState.citySplashVisible = false
    }

    private fun build(title: String, name: String, sub: String, homeStyle: Boolean) {
        remove()

        val screenDp = (ctx.resources.displayMetrics.widthPixels / ctx.resources.displayMetrics.density).toInt()
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            minimumWidth = dp(min(460, screenDp - 40))
            setPadding(dp(40), dp(26), dp(40), dp(26))
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                if (homeStyle) {
                    intArrayOf(0xEE072A20.toInt(), 0xEE0E5A3B.toInt(), 0xEE12A35F.toInt())
                } else {
                    intArrayOf(0xEE0B1F3A.toInt(), 0xEE0E5A6B.toInt(), 0xEE12A38F.toInt())
                }
            ).apply {
                cornerRadius = dp(32).toFloat()
                setStroke(dp(2), 0x66FFFFFF)
            }
            alpha = 0f
            translationY = -dp(220).toFloat()
        }

        card.addView(TextView(ctx).apply {
            text = title
            setTextColor(0xFFA8F0E4.toInt())
            textSize = 15f
            letterSpacing = 0.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        })

        val nameSize = when {
            name.length > 14 -> 30f
            name.length > 10 -> 36f
            else -> 46f
        }

        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(6), 0, dp(6))
        }
        val letters = name.uppercase().map { ch ->
            TextView(ctx).apply {
                text = ch.toString()
                textSize = nameSize
                setTextColor(Color.WHITE)
                typeface = Typeface.create("sans-serif-black", Typeface.NORMAL)
                letterSpacing = 0.08f
                setShadowLayer(18f, 0f, 0f, if (homeStyle) 0xFF4ADE80.toInt() else 0xFF35E0C4.toInt())
                alpha = 0f
                translationY = -dp(30).toFloat()
            }.also { row.addView(it) }
        }
        card.addView(row)

        val line = View(ctx).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                if (homeStyle) {
                    intArrayOf(0x004ADE80, 0xFF4ADE80.toInt(), 0x004ADE80)
                } else {
                    intArrayOf(0x0035E0C4, 0xFF35E0C4.toInt(), 0x0035E0C4)
                }
            )
            scaleX = 0f
        }
        card.addView(line, LinearLayout.LayoutParams(MATCH_PARENT, dp(3)))

        val subView = TextView(ctx).apply {
            text = sub
            setTextColor(0xFFD6FFF7.toInt())
            textSize = 13f
            letterSpacing = 0.25f
            gravity = Gravity.CENTER
            setPadding(0, dp(10), 0, 0)
            alpha = 0f
        }
        card.addView(subView)

        @Suppress("DEPRECATION")
        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            WindowManager.LayoutParams.TYPE_SYSTEM_ALERT
        }
        val lp = WindowManager.LayoutParams(
            WRAP_CONTENT, WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(36)
        }
        try {
            wm.addView(card, lp)
        } catch (e: Exception) {
            logEvent(ctx, "BANNER error: ${e.javaClass.simpleName}")
            return
        }
        current = card

        ObjectAnimator.ofFloat(card, View.TRANSLATION_Y, -dp(220).toFloat(), 0f).apply {
            duration = 700
            interpolator = OvershootInterpolator(1.0f)
            start()
        }
        ObjectAnimator.ofFloat(card, View.ALPHA, 0f, 1f).setDuration(500).start()

        letters.forEachIndexed { i, tv ->
            tv.animate().alpha(1f).translationY(0f)
                .setStartDelay(500L + i * 65L).setDuration(360)
                .setInterpolator(DecelerateInterpolator()).start()
        }

        val lineStart = 500L + letters.size * 65L
        line.animate().scaleX(1f).setStartDelay(lineStart).setDuration(600)
            .withEndAction {
                line.pivotX = 0f
                line.animate().scaleX(0f).setStartDelay(0).setDuration(4200)
                    .setInterpolator(LinearInterpolator()).start()
            }.start()

        subView.animate().alpha(1f).setStartDelay(lineStart + 200).setDuration(500).start()

        pulse = ObjectAnimator.ofPropertyValuesHolder(
            card,
            PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, 1.03f),
            PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, 1.03f)
        ).apply {
            duration = 1400
            startDelay = 900
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            start()
        }

        val total = lineStart + 600 + 4200 + 300
        dismissTask = Runnable {
            pulse?.cancel()
            card.animate().translationY(-dp(220).toFloat()).alpha(0f).setDuration(500)
                .withEndAction { if (current === card) remove() }.start()
        }
        handler.postDelayed(dismissTask!!, total)
    }

    /**
     * Full-screen welcome card: a dark gradient fills the whole display, the city
     * name animates in letter by letter, then the splash fades away by itself.
     */
    private fun buildSplash(title: String, name: String, sub: String, style: SplashStyle) {
        remove()

        val district = style == SplashStyle.DISTRICT
        val density = ctx.resources.displayMetrics.density
        val screenDp = (ctx.resources.displayMetrics.widthPixels / density).toInt()
        val available = (screenDp - 96).coerceAtLeast(240)
        val desired = when {
            name.length > 16 -> 40f
            name.length > 12 -> 48f
            name.length > 9 -> 56f
            else -> 64f
        }
        // Keep the whole name on one line without making it tiny.
        val fitted = (available / (name.length * 0.72f)).coerceAtLeast(24f)
        val nameSize = min(desired, fitted)

        val accent = if (district) 0xFFFFC66D.toInt() else 0xFF35E0C4.toInt()
        val accentSoft = if (district) 0xFFFFE3AE.toInt() else 0xFFA8F0E4.toInt()

        val root = FrameLayout(ctx).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                if (district) {
                    intArrayOf(0xF60D0B06.toInt(), 0xF61C1408.toInt(), 0xF63A2408.toInt())
                } else {
                    intArrayOf(0xF6071018.toInt(), 0xF60A2530.toInt(), 0xF6073A31.toInt())
                }
            )
            alpha = 0f
        }

        // Soft halo behind the name.
        val glow = View(ctx).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                gradientType = GradientDrawable.RADIAL_GRADIENT
                colors = if (district) {
                    intArrayOf(0x40FFC66D, 0x00FFC66D)
                } else {
                    intArrayOf(0x4035E0C4, 0x0035E0C4)
                }
                gradientRadius = dp(340).toFloat()
            }
            alpha = 0.55f
        }
        root.addView(glow, FrameLayout.LayoutParams(dp(620), dp(620), Gravity.CENTER))

        val content = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(36), dp(20), dp(36), dp(20))
        }

        content.addView(TextView(ctx).apply {
            text = "CARX"
            setTextColor(if (district) 0x80FFC66D.toInt() else 0x8035E0C4.toInt())
            textSize = 11f
            letterSpacing = 0.45f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        })

        content.addView(TextView(ctx).apply {
            text = title
            setTextColor(accentSoft)
            textSize = 14f
            letterSpacing = 0.32f
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(0, dp(14), 0, dp(4))
        })

        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(2), 0, dp(3))
        }
        val letters = name.uppercase().map { ch ->
            TextView(ctx).apply {
                text = ch.toString()
                textSize = nameSize
                setTextColor(Color.WHITE)
                typeface = Typeface.create("sans-serif-black", Typeface.NORMAL)
                letterSpacing = 0.05f
                setShadowLayer(22f, 0f, 0f, accent)
                alpha = 0f
                translationY = -dp(36).toFloat()
            }.also { row.addView(it) }
        }
        content.addView(row)

        val line = View(ctx).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(0x00FFFFFF, accent, 0x00FFFFFF)
            )
            scaleX = 0f
        }
        content.addView(line, LinearLayout.LayoutParams(MATCH_PARENT, dp(2)).apply {
            topMargin = dp(2)
        })

        val subView = TextView(ctx).apply {
            text = sub
            setTextColor(0xFFD6FFF7.toInt())
            textSize = 14f
            letterSpacing = 0.22f
            gravity = Gravity.CENTER
            setPadding(dp(20), dp(12), dp(20), 0)
            alpha = 0f
        }
        content.addView(subView)

        root.addView(content, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER))

        @Suppress("DEPRECATION")
        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            WindowManager.LayoutParams.TYPE_SYSTEM_ALERT
        }
        val lp = WindowManager.LayoutParams(
            MATCH_PARENT, MATCH_PARENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            // Cover the system bars where the ROM allows it.
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                @Suppress("DEPRECATION")
                systemUiVisibility = (
                        View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        )
            }
        }
        try {
            wm.addView(root, lp)
        } catch (e: Exception) {
            logEvent(ctx, "SPLASH error: ${e.javaClass.simpleName}")
            return
        }
        current = root
        DriveState.citySplashVisible = true

        root.animate().alpha(1f).setDuration(260).start()
        content.scaleX = 0.94f
        content.scaleY = 0.94f
        content.animate().scaleX(1f).scaleY(1f)
            .setDuration(700).setInterpolator(OvershootInterpolator(0.8f)).start()

        letters.forEachIndexed { i, tv ->
            tv.animate().alpha(1f).translationY(0f)
                .setStartDelay(260L + i * 48L).setDuration(360)
                .setInterpolator(DecelerateInterpolator()).start()
        }

        val lineStart = 260L + letters.size * 48L
        line.pivotX = 0f
        line.animate().scaleX(1f).setStartDelay(lineStart).setDuration(650)
            .setInterpolator(DecelerateInterpolator()).start()
        subView.animate().alpha(1f).setStartDelay(lineStart + 220).setDuration(480).start()

        pulse = ObjectAnimator.ofFloat(glow, View.ALPHA, 0.35f, 0.75f).apply {
            duration = 1800
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            start()
        }

        // Hold long enough to read the name, then fade the whole screen away.
        val dismissAt = lineStart + 650 + 3_600
        dismissTask = Runnable {
            pulse?.cancel()
            pulse = null
            root.animate().alpha(0f).setDuration(500)
                .withEndAction { if (current === root) remove() }.start()
        }
        handler.postDelayed(dismissTask!!, dismissAt)
    }
}

// ---------- Keep the service alive: 15-minute watchdog ----------
fun scheduleKeepAlive(c: Context) {
    try {
        val am = c.getSystemService(AlarmManager::class.java)
        val pi = PendingIntent.getBroadcast(
            c, 42,
            Intent(c, KeepAliveReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        am.setInexactRepeating(
            AlarmManager.RTC_WAKEUP,
            System.currentTimeMillis() + 15 * 60_000L,
            15 * 60_000L,
            pi
        )
    } catch (_: Exception) { }
}

class KeepAliveReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        c.startTripService(Intent(c, TripService::class.java))
        scheduleKeepAlive(c)
    }
}

// ---------- Boot / ignition ----------
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val action = i.action ?: "boot"
        // USER_UNLOCKED is the reliable "system is ready" moment on units that
        // start while the lock screen is still showing.
        val unlocked = action == Intent.ACTION_USER_UNLOCKED
        logEvent(c, "BROADCAST $action")
        scheduleKeepAlive(c)
        if (action != Intent.ACTION_MY_PACKAGE_REPLACED) markPowerOn(c, action)

        if (unlocked) {
            try { c.startTripService(Intent(c, TripService::class.java)) } catch (_: Exception) { }
        } else {
            try {
                val svc = Intent(c, TripService::class.java)
                    .putExtra("boot_greeting", true)
                c.startTripService(svc)
            } catch (e: Exception) {
                // Android 12+ may refuse a location foreground service during
                // boot. The dashboard must still open, so never let this stop
                // the receiver.
                logEvent(c, "SERVICE start blocked: ${e.javaClass.simpleName}")
            }
        }

        if (Prefs.sp(c).getBoolean("open_on_boot", true)) {
            launchDashboard(c, if (unlocked) "UNLOCKED" else "BOOT")
            if (!Settings.canDrawOverlays(c)) {
                // Background activity starts are blocked without this permission,
                // so leave a tappable notification as a fallback.
                logEvent(c, "AUTO-OPEN blocked: allow display over other apps")
                notifyDashboardReady(c)
            }
            // The launcher is often still busy at BOOT_COMPLETED, so try again
            // a few times until the dashboard is really in front.
            scheduleStartupRetry(c, 6_000L, 0)
        }
    }
}

// ---------- Background service: driving data + city + home detection ----------
class TripService : Service() {

    private lateinit var lm: LocationManager
    private lateinit var banner: PlaceBanner
    private lateinit var mini: MiniDashboard
    private var prefListener: SharedPreferences.OnSharedPreferenceChangeListener? = null
    private var receiverRegistered = false

    private var bootGreeting = false
    private var firstFix = true
    private var lastCityName: String? = null
    private var lastDistrictName: String? = null
    private var lastTownName: String? = null
    private var townArmed = true
    private var lastPlaceName: String? = null
    private var homeArmed = true

    private var lastFixElapsed = 0L
    private var lastLat = 0.0
    private var lastLng = 0.0

    private var tripKm = 0.0
    private var tripSeconds = 0.0
    private var tripStartedAt = 0L
    private var lastPersist = 0L

    private val powerReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val a = i.action ?: return
            logEvent(c, a.substringAfterLast('.'))
            if (a == Intent.ACTION_SCREEN_ON || a == Intent.ACTION_USER_PRESENT) {
                // On head units that suspend instead of rebooting, this is the real
                // "ignition on" moment — open the dashboard (the welcome video is
                // tied to the app opening, not to power-on).
                if (a == Intent.ACTION_SCREEN_ON) markPowerOn(c, "WAKE")
                if (Prefs.sp(c).getBoolean("open_on_wake", true) && !DriveState.dashboardVisible) {
                    Handler(Looper.getMainLooper()).postDelayed({
                        if (!DriveState.dashboardVisible) launchDashboard(c, "WAKE")
                    }, 900L)
                }
            }
        }
    }

    private val locListener = object : LocationListener {
        override fun onLocationChanged(loc: Location) = onLocation(loc)
        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) { }
        override fun onProviderEnabled(provider: String) { }
        override fun onProviderDisabled(provider: String) { }
    }

    override fun onCreate() {
        super.onCreate()
        banner = PlaceBanner(this)
        mini = MiniDashboard(this)
        lm = getSystemService(LocationManager::class.java)
        Localities.load(this)

        val sp = Prefs.sp(this)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == PREF_MINI_DASHBOARD) applyMiniDashboard()
        }
        sp.registerOnSharedPreferenceChangeListener(listener)
        prefListener = listener
        applyMiniDashboard()
        tripStartedAt = sp.getLong("trip_started_at", 0L)
        val tripExpired = tripStartedAt > 0L &&
                System.currentTimeMillis() - tripStartedAt > RETENTION_MS
        if (tripExpired) {
            logEvent(this, "TRIP reset (24h window ended)")
            tripKm = 0.0
            tripSeconds = 0.0
        } else {
            tripKm = sp.getLong("trip_m", 0L) / 1000.0
            tripSeconds = sp.getLong("trip_sec", 0L).toDouble()
        }
        // Start a fresh 24-hour window if this install has never had one.
        if (tripStartedAt == 0L) tripStartedAt = System.currentTimeMillis()
        sp.edit()
            .putLong("trip_m", (tripKm * 1000).toLong())
            .putLong("trip_sec", tripSeconds.toLong())
            .putLong("trip_started_at", tripStartedAt)
            .apply()
        DriveState.tripKm = tripKm
        DriveState.tripSeconds = tripSeconds.toLong()
        DriveState.tripStartedAt = tripStartedAt
        DriveState.serviceRunning = true

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(powerReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(powerReceiver, filter)
        }
        receiverRegistered = true

        val nm = getSystemService(NotificationManager::class.java)
        val notification = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel("car", "carx", NotificationManager.IMPORTANCE_LOW)
            )
            Notification.Builder(this, "car")
                .setContentTitle("carx running")
                .setContentText("GPS city alerts and driving data are active")
                .setSmallIcon(android.R.drawable.ic_menu_mylocation)
                .build()
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
                .setContentTitle("carx running")
                .setContentText("GPS city alerts and driving data are active")
                .setSmallIcon(android.R.drawable.ic_menu_mylocation)
                .build()
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
            } else {
                startForeground(1, notification)
            }
        } catch (e: SecurityException) {
            logEvent(this, "SERVICE stopped: location permission missing")
            DriveState.serviceRunning = false
            stopSelf()
            return
        }
        logEvent(this, "SERVICE started")

        scheduleKeepAlive(this)
        startLocationUpdates()

        // Extra safety net for a restart: if the boot broadcast was missed but
        // the unit has just powered on, bring the dashboard to the front once
        // the system is ready. This never runs during a normal drive.
        if (Prefs.sp(this).getBoolean("open_on_boot", true) &&
            poweredOnRecently(this) && !DriveState.dashboardVisible
        ) {
            Handler(Looper.getMainLooper()).postDelayed({
                if (!DriveState.dashboardVisible && !DriveState.welcomeVisible) {
                    launchDashboard(this, "SERVICE START")
                }
            }, 4_000L)
        }
    }

    private fun applyMiniDashboard() {
        val sp = Prefs.sp(this)
        val wanted = sp.getBoolean(PREF_MINI_DASHBOARD, false)
        val allowed = Settings.canDrawOverlays(this)
        if (wanted && !allowed) logEvent(this, "MINI waiting for overlay permission")
        mini.setEnabled(wanted && allowed)
    }

    private fun startLocationUpdates() {
        try {
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 3000L, 5f, locListener)
        } catch (e: SecurityException) {
            logEvent(this, "GPS: permission not granted")
        } catch (e: Exception) {
            logEvent(this, "GPS unavailable: ${e.javaClass.simpleName}")
        }
        try {
            lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 5000L, 15f, locListener)
        } catch (_: Exception) { }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.getBooleanExtra("boot_greeting", false) == true) {
            bootGreeting = true
            firstFix = true
        }
        if (intent?.getBooleanExtra("reset_trip", false) == true) {
            tripKm = 0.0
            tripSeconds = 0.0
            tripStartedAt = System.currentTimeMillis()
            DriveState.resetTrip()
            DriveState.tripStartedAt = tripStartedAt
            persistTrip()
        }
        // The user may have just granted the overlay permission in Settings.
        if (::mini.isInitialized) {
            applyMiniDashboard()
            if (intent?.getBooleanExtra("mini_reset", false) == true) mini.resetPosition()
        }
        return START_STICKY
    }

    private fun onLocation(loc: Location) {
        val sp = Prefs.sp(this)
        val nowElapsed = SystemClock.elapsedRealtime()

        // Replace trip data once the 24-hour window has elapsed, even if the service never stopped.
        if (tripStartedAt > 0L && System.currentTimeMillis() - tripStartedAt > RETENTION_MS) {
            logEvent(this, "TRIP reset (24h window ended)")
            tripKm = 0.0
            tripSeconds = 0.0
            tripStartedAt = System.currentTimeMillis()
            persistTrip()
        }

        val dt = if (lastFixElapsed > 0) (nowElapsed - lastFixElapsed) / 1000.0 else 0.0
        val distance = if (lastFixElapsed > 0) {
            distanceMeters(lastLat, lastLng, loc.latitude, loc.longitude)
        } else 0.0
        val rawSpeed = when {
            loc.hasSpeed() -> loc.speed
            dt > 0 -> (distance / dt).toFloat()
            else -> 0f
        }
        val movingNow = rawSpeed > 1.2f || distance > 8.0
        if (lastFixElapsed > 0 && dt in 0.1..60.0 && movingNow) {
            if (tripStartedAt == 0L) tripStartedAt = System.currentTimeMillis()
            tripKm += distance / 1000.0
            tripSeconds += dt
        }
        lastFixElapsed = nowElapsed
        lastLat = loc.latitude
        lastLng = loc.longitude

        DriveState.speedKmh = if (rawSpeed > 0.4f) rawSpeed * 3.6f else 0f
        DriveState.altitudeM = if (loc.hasAltitude()) loc.altitude else 0.0
        DriveState.lat = loc.latitude
        DriveState.lng = loc.longitude
        DriveState.accuracyM = if (loc.hasAccuracy()) loc.accuracy else 0f
        DriveState.bearingDeg = if (loc.hasBearing()) loc.bearing else 0f
        DriveState.hasFix = true
        DriveState.lastFixAt = System.currentTimeMillis()
        DriveState.tripKm = tripKm
        DriveState.tripSeconds = tripSeconds.toLong()
        DriveState.tripStartedAt = tripStartedAt
        DriveState.moving = movingNow

        if (nowElapsed - lastPersist > 30_000) persistTrip()

        // ---- city, district and town detection ----
        val city = nearestCity(loc.latitude, loc.longitude)
        DriveState.currentCity = city
        if (city != null && city.name != lastCityName) {
            lastCityName = city.name
            saveVisitedCity(this, city)
            logEvent(this, "CITY ${city.name} (${city.district})")
        }

        // Two independent greetings:
        //   1. crossing into a new district  -> amber "YOU HAVE ENTERED <DISTRICT> DISTRICT"
        //   2. reaching the town centre (1 km) -> teal "WELCOME TO <TOWN>"
        // Because they keep separate state, the town greeting is not suppressed by the
        // district greeting that fired earlier on the same drive.
        val insideTown = townAt(loc.latitude, loc.longitude)
        var greeted = false

        if (bootGreeting && city != null) {
            // The system boot broadcast can arrive after the first fix (for example when the
            // app was opened manually right after boot). Still greet the driver once.
            bootGreeting = false
            lastDistrictName = city.district
            logEvent(this, "BOOT GREETING ${city.name} (late)")
            if (!DriveState.welcomeVisible) banner.showCity(city, boot = true)
            greeted = true
        }

        if (!greeted && insideTown != null && townArmed) {
            townArmed = false
            lastTownName = insideTown.name
            lastDistrictName = insideTown.district
            logEvent(this, "TOWN ${insideTown.name} (${insideTown.district})")
            if (!DriveState.welcomeVisible) banner.showTown(insideTown)
            greeted = true
        }

        // Re-arm only after moving well clear of the town, so GPS jitter at the
        // 1 km boundary cannot replay the same splash.
        if (lastTownName != null && insideTown?.name != lastTownName) {
            val previous = CITIES.firstOrNull { it.name == lastTownName }
            if (previous == null ||
                distanceMeters(loc.latitude, loc.longitude, previous.lat, previous.lng) >
                TOWN_EXIT_RADIUS_M
            ) {
                lastTownName = null
                townArmed = true
            }
        }

        if (!greeted && city != null && city.district != lastDistrictName) {
            lastDistrictName = city.district
            logEvent(this, "DISTRICT ${city.district}")
            if (!DriveState.welcomeVisible) banner.showDistrict(city.district)
        }

        // ---- small locality detection (display only, never a banner) ----
        val place = Localities.nearest(loc.latitude, loc.longitude)
        DriveState.currentPlace = place
        if (place != null && place.name != lastPlaceName) {
            lastPlaceName = place.name
            logEvent(this, "LOCALITY ${place.name}")
        }

        // ---- home detection ----
        val homeDistance = distanceMeters(loc.latitude, loc.longitude, HOME_LAT, HOME_LNG)
        DriveState.homeDistanceM = homeDistance
        if (firstFix) {
            homeArmed = homeDistance > HOME_RADIUS_M
        } else if (homeArmed && homeDistance <= HOME_RADIUS_M) {
            homeArmed = false
            logEvent(this, "ARRIVED HOME")
            banner.showHome()
        } else if (!homeArmed && homeDistance > HOME_RADIUS_M * 2.5) {
            homeArmed = true
        }

        firstFix = false
    }

    private fun persistTrip() {
        lastPersist = SystemClock.elapsedRealtime()
        Prefs.sp(this).edit()
            .putLong("trip_m", (tripKm * 1000).toLong())
            .putLong("trip_sec", tripSeconds.toLong())
            .putLong("trip_started_at", tripStartedAt)
            .apply()
    }

    override fun onDestroy() {
        persistTrip()
        DriveState.serviceRunning = false
        prefListener?.let {
            try { Prefs.sp(this).unregisterOnSharedPreferenceChangeListener(it) } catch (_: Exception) { }
        }
        prefListener = null
        if (::mini.isInitialized) mini.hide()
        if (receiverRegistered) {
            try { unregisterReceiver(powerReceiver) } catch (_: Exception) { }
            receiverRegistered = false
        }
        if (::lm.isInitialized) lm.removeUpdates(locListener)
        super.onDestroy()
    }

    override fun onBind(i: Intent?): IBinder? = null
}

// ---------- Fullscreen welcome video ----------
class WelcomeActivity : Activity() {

    private var video: VideoView? = null
    private val ui = Handler(Looper.getMainLooper())
    private var started = false
    private var triedFallback = false

    /** Fires when the player never reports "prepared" (missing file, dead USB stick, …). */
    private val watchdog = Runnable {
        if (started) return@Runnable
        logEvent(this, "VIDEO watchdog: playback did not start")
        if (!playFallback()) finishVideo()
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                        WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            )
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val sp = Prefs.sp(this)
        val uri = sp.getString("video_uri", null)
        if (uri == null) { finish(); return }

        markOnScreen(intent.getLongExtra("welcome_token", sp.getLong("welcome_token", 0L)))

        val vv = VideoView(this)
        video = vv
        vv.setKeepScreenOn(true)
        vv.setOnPreparedListener { mp ->
            started = true
            ui.removeCallbacks(watchdog)
            logEvent(this, "VIDEO ready (${mp.duration / 1000}s)")
            vv.start()
        }
        vv.setOnCompletionListener { finishVideo() }
        vv.setOnErrorListener { _, _, _ ->
            logEvent(this, "VIDEO error (missing or unsupported file)")
            if (!playFallback()) finishVideo()
            true
        }
        setContentView(vv, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT, Gravity.CENTER))
        enterFullscreen()
        play(uri)
        ui.postDelayed(watchdog, 8_000L)
    }

    private fun play(uri: String) {
        val vv = video ?: return
        logEvent(this, "VIDEO loading")
        vv.setVideoURI(Uri.parse(uri))
        vv.requestFocus()
    }

    /**
     * Older installs may point at a file provider (USB stick / gallery). If that
     * source is gone, use the private copy made when the video was chosen.
     */
    private fun playFallback(): Boolean {
        if (triedFallback) return false
        triedFallback = true
        val copy = internalVideoFile(this) ?: return false
        logEvent(this, "VIDEO using internal copy")
        play(Uri.fromFile(copy).toString())
        ui.removeCallbacks(watchdog)
        ui.postDelayed(watchdog, 8_000L)
        return true
    }

    private fun finishVideo() {
        ui.removeCallbacks(watchdog)
        DriveState.welcomeVisible = false
        Prefs.sp(this).edit().putBoolean("welcome_pending", false).apply()
        finish()
        // The dashboard may not have opened behind the video (for example when
        // background app starts are restricted), so make sure it is next.
        if (!DriveState.dashboardVisible) launchDashboard(this, "VIDEO done")
    }

    /**
     * Hides the system bars. Must run after the content view exists: on Android 11+
     * `window.insetsController` touches the decor view and crashes when it is null.
     */
    private fun enterFullscreen() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.insetsController?.hide(WindowInsets.Type.systemBars())
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                            or View.SYSTEM_UI_FLAG_FULLSCREEN
                            or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    )
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) enterFullscreen()
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        val token = intent?.getLongExtra("welcome_token", 0L) ?: 0L
        if (token > 0L) markOnScreen(token)
        val vv = video ?: return
        if (!vv.isPlaying) vv.start()
    }

    /** Records that this video request reached the screen, so retries stop. */
    private fun markOnScreen(token: Long) {
        Prefs.sp(this).edit()
            .putLong("welcome_seen_token", token)
            .putBoolean("welcome_pending", false)
            .putInt("welcome_seen_boot", bootCount(this))
            .apply()
        recordBootCount(this)
        DriveState.welcomeVisible = true
    }

    override fun onDestroy() {
        ui.removeCallbacks(watchdog)
        DriveState.welcomeVisible = false
        Prefs.sp(this).edit().putBoolean("welcome_pending", false).apply()
        video = null
        super.onDestroy()
    }
}
