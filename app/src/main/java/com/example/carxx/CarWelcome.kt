package com.example.carxx

import android.animation.Animator
import android.animation.ArgbEvaluator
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
import android.util.TypedValue
import android.os.SystemClock
import android.provider.Settings
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.*
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.min

// ---------- Settings storage ----------
object Prefs {
    fun sp(c: Context): SharedPreferences = c.getSharedPreferences("car", Context.MODE_PRIVATE)
}

/**
 * Android 16 (targetSdk 36) uses predictive Back and no longer calls onBackPressed().
 * Registering this callback is what actually makes the car's Back button work.
 * Returns an unregister action for onDestroy().
 */
fun Activity.registerCarxBack(onBack: () -> Unit): (() -> Unit)? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
    val callback = OnBackInvokedCallback { onBack() }
    onBackInvokedDispatcher.registerOnBackInvokedCallback(
        OnBackInvokedDispatcher.PRIORITY_DEFAULT,
        callback
    )
    return { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(callback) }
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

// ---------- Local calendar day (12:00 AM to 12:00 AM) ----------
/** Start of the local calendar day (00:00:00.000) containing [ms]. */
fun startOfLocalDay(ms: Long): Long = Calendar.getInstance().apply {
    timeInMillis = ms
    set(Calendar.HOUR_OF_DAY, 0)
    set(Calendar.MINUTE, 0)
    set(Calendar.SECOND, 0)
    set(Calendar.MILLISECOND, 0)
}.timeInMillis

/** Start of the following local day. Uses Calendar so DST changes stay correct. */
fun nextLocalDay(ms: Long): Long = Calendar.getInstance().apply {
    timeInMillis = startOfLocalDay(ms)
    add(Calendar.DAY_OF_YEAR, 1)
}.timeInMillis

/** True when [nowMs] is on a different local day than [dayStartMs]. */
fun isDifferentLocalDay(dayStartMs: Long, nowMs: Long): Boolean =
    startOfLocalDay(dayStartMs) != startOfLocalDay(nowMs)

// ---------- Event log (current local day, replaced at midnight) ----------
/** Cutoff for log/trip data: everything from today's 12:00 AM onwards. */
fun dayCutoff(nowMs: Long = System.currentTimeMillis()): Long = startOfLocalDay(nowMs)

fun logEvent(c: Context, text: String) {
    // Also mirrored to logcat so the behaviour can be checked from adb without a UI.
    Log.i("carx", text)
    val sp = Prefs.sp(c)
    val now = System.currentTimeMillis()
    // Entries are stored as "<epochMillis>|<text>" so yesterday's lines can be
    // replaced as soon as the clock crosses 12:00 AM local time.
    val lines = pruneLogEntries(sp.getString("log", "") ?: "", dayCutoff(now))
    val out = (lines + "$now|$text").takeLast(60).joinToString("\n")
    sp.edit().putString("log", out).apply()
}

/** Keeps only log lines at or after [cutoffMs]; drops legacy lines with no timestamp. */
fun pruneLogEntries(raw: String, cutoffMs: Long): List<String> =
    raw.split("\n")
        .filter { it.isNotBlank() }
        .filter { line -> (line.substringBefore('|').toLongOrNull() ?: 0L) >= cutoffMs }

/** Readable log text with anything before today's 12:00 AM already dropped. */
fun readLog(c: Context): String {
    val fmt = SimpleDateFormat("dd MMM HH:mm:ss", Locale.US)
    return pruneLogEntries(Prefs.sp(c).getString("log", "") ?: "", dayCutoff())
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
    if (DriveState.userLeftApp) {
        logEvent(c, "VIDEO $source -> skipped (driver left app)")
        return false
    }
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
    if (DriveState.userLeftApp) {
        // Back/HOME means the driver left on purpose; do not pull them back.
        logEvent(c, "$source -> dashboard skipped (driver left app)")
        return false
    }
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
 * Explicit user gesture from an overlay or the mini strip. A double tap is a
 * deliberate request, so it overrides the Back/HOME "driver left" guard.
 */
fun openCarxFromOverlay(c: Context, source: String): Boolean {
    DriveState.userLeftApp = false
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
        logEvent(c, "$source -> blocked (${e.javaClass.simpleName})")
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
/** Every full-screen banner stays up for exactly this long. */
const val BANNER_DISPLAY_MS = 10_000L

/** Different looks for the home arrival banner. They rotate on each arrival. */
enum class HomeBannerStyle { NEON, MINIMAL, GOLD, TERMINAL }

/**
 * Shared home-banner state. Keeping it in prefs means the dashboard preview and
 * the background service agree on what "current" and "latest" mean.
 */
object HomeBannerCycle {
    private const val KEY_INDEX = "home_banner_index"
    private const val KEY_LATEST = "home_banner_latest"

    private fun styles() = HomeBannerStyle.values()

    /** The style that will be used on the next real home arrival. */
    fun next(c: Context): HomeBannerStyle {
        val all = styles()
        val index = Prefs.sp(c).getInt(KEY_INDEX, 0).coerceAtLeast(0)
        return all[index % all.size]
    }

    /** The most recent style shown on a real home arrival. */
    fun latest(c: Context): HomeBannerStyle {
        val saved = Prefs.sp(c).getString(KEY_LATEST, null)
        return styles().firstOrNull { it.name == saved } ?: styles()[0]
    }

    fun markShown(c: Context, style: HomeBannerStyle) {
        val index = Prefs.sp(c).getInt(KEY_INDEX, 0).coerceAtLeast(0) + 1
        Prefs.sp(c).edit()
            .putInt(KEY_INDEX, index)
            .putString(KEY_LATEST, style.name)
            .apply()
    }
}

/** Double-tap any full-screen overlay to return to the dashboard. */
private fun setDoubleTapToOpen(view: View, onDoubleTap: () -> Unit) {
    val listener = object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean = true
        override fun onDoubleTap(e: MotionEvent): Boolean {
            onDoubleTap()
            return true
        }
    }
    val detector = GestureDetector(view.context, listener).apply {
        setOnDoubleTapListener(listener)
    }
    view.isClickable = true
    view.setOnTouchListener { v, event -> detector.onTouchEvent(event) }
}

private data class HomePalette(
    val bgTop: String,
    val bgBottom: String,
    val driftTo: String,
    val glow: String,
    val accent: String,
    val soft: String
)

/** Full-screen animated "HOME" arrival banner (landscape head unit). */
class HomeBannerView(
    context: Context,
    private val style: HomeBannerStyle = HomeBannerStyle.NEON,
    private val onFinished: () -> Unit = {},
    private val onOpenApp: () -> Unit = {}
) : FrameLayout(context) {

    private val handler = Handler(Looper.getMainLooper())
    private val animators = mutableListOf<Animator>()

    private val pal = when (style) {
        HomeBannerStyle.NEON -> HomePalette("#001A0E", "#003D22", "#00130A", "#5500E676", "#00E676", "#B9F6CA")
        HomeBannerStyle.MINIMAL -> HomePalette("#05070A", "#121820", "#020305", "#3316A5A5", "#E8F1F5", "#FFFFFF")
        HomeBannerStyle.GOLD -> HomePalette("#1A1002", "#3D2604", "#120A01", "#66FFB300", "#FFC66D", "#FFE3AE")
        HomeBannerStyle.TERMINAL -> HomePalette("#000000", "#071A0A", "#000000", "#3300FF66", "#39FF88", "#C8FFD9")
    }
    private val accentColor = Color.parseColor(pal.accent)
    private val softColor = Color.parseColor(pal.soft)

    private fun dp(v: Float) =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)

    private val bg = GradientDrawable(
        GradientDrawable.Orientation.TL_BR,
        intArrayOf(Color.parseColor(pal.bgTop), Color.parseColor(pal.bgBottom))
    )
    private val glow = View(context)
    private val label = TextView(context)
    private val lettersRow = LinearLayout(context)
    private val accentLine = View(context)
    private val subtitle = TextView(context)
    private val scanline = View(context).apply {
        visibility = if (style == HomeBannerStyle.TERMINAL) View.VISIBLE else View.GONE
        val c = accentColor
        background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(
                Color.TRANSPARENT,
                Color.argb(0x33, Color.red(c), Color.green(c), Color.blue(c)),
                Color.TRANSPARENT
            )
        )
    }

    private val homeText = "HOME"
    private val labelText = "YOU HAVE REACHED"
    private val subText = "SAFELY • KEEP THE VEHICLE IN IDLE\nBEFORE TURNING OFF"

    init {
        background = bg
        // Single taps are swallowed; a double tap reopens the dashboard.
        setDoubleTapToOpen(this) { onOpenApp() }

        // Soft pulsing radial glow behind the text
        val size = dp(760f).toInt()
        glow.background = GradientDrawable().apply {
            gradientType = GradientDrawable.RADIAL_GRADIENT
            gradientRadius = dp(380f)
            colors = intArrayOf(Color.parseColor(pal.glow), Color.TRANSPARENT)
        }
        addView(glow, LayoutParams(size, size, Gravity.CENTER))
        addView(scanline, LayoutParams(MATCH_PARENT, dp(3f).toInt(), Gravity.TOP))

        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        addView(column, LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
            Gravity.CENTER
        ))

        label.apply {
            text = labelText
            alpha = 0f
            setTextSize(TypedValue.COMPLEX_UNIT_SP, when (style) {
                HomeBannerStyle.NEON -> 24f
                HomeBannerStyle.MINIMAL -> 18f
                HomeBannerStyle.GOLD -> 20f
                HomeBannerStyle.TERMINAL -> 16f
            })
            setTextColor(softColor)
            typeface = when (style) {
                HomeBannerStyle.GOLD -> Typeface.create("serif", Typeface.BOLD)
                HomeBannerStyle.TERMINAL -> Typeface.create("monospace", Typeface.BOLD)
                HomeBannerStyle.MINIMAL -> Typeface.create("sans-serif-light", Typeface.NORMAL)
                else -> Typeface.create("sans-serif-medium", Typeface.NORMAL)
            }
            letterSpacing = when (style) {
                HomeBannerStyle.MINIMAL -> 0.62f
                HomeBannerStyle.GOLD -> 0.28f
                HomeBannerStyle.TERMINAL -> 0.18f
                else -> 0.45f
            }
            gravity = Gravity.CENTER
        }
        column.addView(label)

        lettersRow.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        homeText.forEach { ch ->
            val tv = TextView(context).apply {
                text = ch.toString()
                setTextSize(TypedValue.COMPLEX_UNIT_SP, when (style) {
                    HomeBannerStyle.NEON -> 150f
                    HomeBannerStyle.MINIMAL -> 165f
                    HomeBannerStyle.GOLD -> 142f
                    HomeBannerStyle.TERMINAL -> 118f
                })
                setTextColor(if (style == HomeBannerStyle.GOLD) accentColor else Color.WHITE)
                typeface = when (style) {
                    HomeBannerStyle.MINIMAL -> Typeface.create("sans-serif-thin", Typeface.NORMAL)
                    HomeBannerStyle.GOLD -> Typeface.create("serif", Typeface.BOLD)
                    HomeBannerStyle.TERMINAL -> Typeface.create("monospace", Typeface.BOLD)
                    else -> Typeface.create("sans-serif-black", Typeface.BOLD)
                }
                letterSpacing = when (style) {
                    HomeBannerStyle.MINIMAL -> 0.14f
                    HomeBannerStyle.GOLD -> 0.04f
                    HomeBannerStyle.TERMINAL -> 0.02f
                    else -> 0.08f
                }
                setShadowLayer(if (style == HomeBannerStyle.MINIMAL) 0f else dp(24f),
                    0f, 0f, accentColor)
                alpha = 0f
                scaleX = when (style) {
                    HomeBannerStyle.NEON -> 2.2f
                    HomeBannerStyle.GOLD -> 0.6f
                    else -> 1f
                }
                scaleY = scaleX
                translationY = when (style) {
                    HomeBannerStyle.NEON -> -dp(60f)
                    HomeBannerStyle.MINIMAL -> dp(40f)
                    else -> 0f
                }
                rotationX = if (style == HomeBannerStyle.GOLD) -90f else 0f
            }
            lettersRow.addView(tv)
        }
        column.addView(lettersRow)

        accentLine.apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(Color.TRANSPARENT, accentColor, Color.TRANSPARENT)
            )
            scaleX = 0f
            pivotX = if (style == HomeBannerStyle.MINIMAL) 0f else 0.5f
        }
        column.addView(accentLine, LinearLayout.LayoutParams(
            dp(when (style) {
                HomeBannerStyle.MINIMAL -> 300f
                HomeBannerStyle.GOLD -> 380f
                HomeBannerStyle.TERMINAL -> 360f
                else -> 420f
            }).toInt(), dp(4f).toInt()
        ).apply {
            topMargin = dp(8f).toInt()
            bottomMargin = dp(20f).toInt()
        })

        subtitle.apply {
            text = subText
            alpha = 0f
            setTextSize(TypedValue.COMPLEX_UNIT_SP, when (style) {
                HomeBannerStyle.MINIMAL -> 20f
                HomeBannerStyle.GOLD -> 21f
                HomeBannerStyle.TERMINAL -> 18f
                else -> 22f
            })
            setTextColor(if (style == HomeBannerStyle.GOLD || style == HomeBannerStyle.TERMINAL) {
                accentColor
            } else Color.WHITE)
            typeface = when (style) {
                HomeBannerStyle.MINIMAL -> Typeface.create("serif", Typeface.ITALIC)
                HomeBannerStyle.GOLD -> Typeface.create("sans-serif-condensed", Typeface.NORMAL)
                HomeBannerStyle.TERMINAL -> Typeface.create("monospace", Typeface.NORMAL)
                else -> Typeface.create("sans-serif-medium", Typeface.NORMAL)
            }
            letterSpacing = when (style) {
                HomeBannerStyle.MINIMAL -> 0.2f
                HomeBannerStyle.TERMINAL -> 0.06f
                else -> 0.12f
            }
            gravity = Gravity.CENTER
            setLineSpacing(dp(6f), 1f)
        }
        column.addView(subtitle)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        start()
    }

    override fun onDetachedFromWindow() {
        handler.removeCallbacksAndMessages(null)
        animators.forEach { it.cancel() }
        animators.clear()
        super.onDetachedFromWindow()
    }

    private fun track(a: Animator) = a.also { animators.add(it) }

    private fun start() {
        // Every banner, whatever its style, disappears after the same 10 seconds.
        scheduleDismiss(BANNER_DISPLAY_MS)

        // 1) Background colour drift + pulsing glow (loop until dismissed)
        if (style != HomeBannerStyle.MINIMAL) {
            track(ValueAnimator.ofObject(
                ArgbEvaluator(), Color.parseColor(pal.bgBottom), Color.parseColor(pal.driftTo)
            ).apply {
                duration = if (style == HomeBannerStyle.GOLD) 4200L else 3500L
                repeatCount = ValueAnimator.INFINITE
                repeatMode = ValueAnimator.REVERSE
                addUpdateListener {
                    bg.colors = intArrayOf(Color.parseColor(pal.bgTop), it.animatedValue as Int)
                }
                start()
            })
        }
        track(ObjectAnimator.ofPropertyValuesHolder(
            glow,
            PropertyValuesHolder.ofFloat(View.SCALE_X, 0.85f, 1.15f),
            PropertyValuesHolder.ofFloat(View.SCALE_Y, 0.85f, 1.15f),
            PropertyValuesHolder.ofFloat(View.ALPHA, 0.6f, 1f)
        ).apply {
            duration = when (style) {
                HomeBannerStyle.MINIMAL -> 3200L
                HomeBannerStyle.GOLD -> 2600L
                HomeBannerStyle.TERMINAL -> 1400L
                else -> 2200L
            }
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            interpolator = if (style == HomeBannerStyle.TERMINAL) {
                LinearInterpolator()
            } else AccelerateDecelerateInterpolator()
            start()
        })
        if (style == HomeBannerStyle.TERMINAL) {
            // A scan line sweeps down the terminal screen.
            post {
                val bottom = (if (height > 0) height else dp(800f).toInt()) + dp(30f).toInt()
                track(ObjectAnimator.ofFloat(
                    scanline, View.TRANSLATION_Y, -dp(30f), bottom.toFloat()
                ).apply {
                    duration = 2600L
                    repeatCount = ValueAnimator.INFINITE
                    interpolator = LinearInterpolator()
                    start()
                })
            }
        }

        // 2) Label appears as one complete line
        handler.postDelayed({
            label.alpha = 0f
            label.translationY = if (style == HomeBannerStyle.MINIMAL) dp(12f) else -dp(10f)
            label.scaleX = if (style == HomeBannerStyle.GOLD) 0.9f else 1f
            label.scaleY = label.scaleX
            if (style == HomeBannerStyle.TERMINAL) {
                track(ObjectAnimator.ofFloat(label, View.ALPHA, 0f, 1f, 0.3f, 1f).apply {
                    duration = 520L
                    start()
                })
            } else {
                label.animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f)
                    .setDuration(when (style) {
                        HomeBannerStyle.MINIMAL -> 600L
                        HomeBannerStyle.GOLD -> 500L
                        else -> 400L
                    })
                    .setInterpolator(if (style == HomeBannerStyle.GOLD) {
                        OvershootInterpolator(0.8f)
                    } else DecelerateInterpolator())
                    .start()
            }
        }, 120L)

        // 3) Big HOME letters appear together — no one-by-one typing
        handler.postDelayed({
            when (style) {
                HomeBannerStyle.NEON -> animateLettersOvershoot()
                HomeBannerStyle.MINIMAL -> animateLettersSlide()
                HomeBannerStyle.GOLD -> animateLettersFlip()
                HomeBannerStyle.TERMINAL -> animateLettersFlash()
            }
        }, when (style) {
            HomeBannerStyle.NEON -> 600L
            HomeBannerStyle.MINIMAL -> 420L
            HomeBannerStyle.GOLD -> 760L
            HomeBannerStyle.TERMINAL -> 300L
        })

        // 4) Accent line sweep (the terminal style uses a steady blink instead)
        handler.postDelayed({
            if (style == HomeBannerStyle.TERMINAL) {
                track(ObjectAnimator.ofFloat(accentLine, View.ALPHA, 0.2f, 1f).apply {
                    duration = 420L
                    repeatCount = ValueAnimator.INFINITE
                    repeatMode = ValueAnimator.REVERSE
                    start()
                })
            } else {
                accentLine.animate().scaleX(1f)
                    .setDuration(if (style == HomeBannerStyle.MINIMAL) 900L else 600L)
                    .setInterpolator(AccelerateDecelerateInterpolator()).start()
            }
        }, when (style) {
            HomeBannerStyle.NEON -> 1700L
            HomeBannerStyle.MINIMAL -> 1300L
            HomeBannerStyle.GOLD -> 1800L
            HomeBannerStyle.TERMINAL -> 1100L
        })

        // 5) Subtitle appears as one block, holds, then fades out
        handler.postDelayed({
            subtitle.alpha = 0f
            subtitle.translationY = if (style == HomeBannerStyle.MINIMAL) dp(20f) else 0f
            subtitle.scaleX = if (style == HomeBannerStyle.GOLD) 0.92f else 1f
            subtitle.scaleY = subtitle.scaleX
            if (style == HomeBannerStyle.TERMINAL) {
                track(ObjectAnimator.ofFloat(subtitle, View.ALPHA, 0f, 1f, 0.4f, 1f).apply {
                    duration = 500L
                    start()
                })
            } else {
                subtitle.animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f)
                    .setDuration(when (style) {
                        HomeBannerStyle.MINIMAL -> 700L
                        HomeBannerStyle.GOLD -> 600L
                        else -> 480L
                    })
                    .setInterpolator(if (style == HomeBannerStyle.GOLD) {
                        OvershootInterpolator(0.7f)
                    } else DecelerateInterpolator())
                    .start()
            }
        }, when (style) {
            HomeBannerStyle.NEON -> 2300L
            HomeBannerStyle.MINIMAL -> 1700L
            HomeBannerStyle.GOLD -> 2600L
            HomeBannerStyle.TERMINAL -> 1500L
        })
    }

    private fun animateLettersOvershoot() {
        for (i in 0 until lettersRow.childCount) {
            lettersRow.getChildAt(i).animate()
                .alpha(1f).scaleX(1f).scaleY(1f).translationY(0f)
                .setDuration(650L)
                .setInterpolator(OvershootInterpolator(2.2f)).start()
        }
    }

    private fun animateLettersSlide() {
        for (i in 0 until lettersRow.childCount) {
            lettersRow.getChildAt(i).animate()
                .alpha(1f).translationY(0f)
                .setDuration(520L)
                .setInterpolator(DecelerateInterpolator()).start()
        }
    }

    private fun animateLettersFlip() {
        for (i in 0 until lettersRow.childCount) {
            lettersRow.getChildAt(i).animate()
                .alpha(1f).scaleX(1f).scaleY(1f).rotationX(0f)
                .setDuration(700L)
                .setInterpolator(OvershootInterpolator(1.1f)).start()
        }
    }

    /** All HOME letters flash in together; no glyph-by-glyph decode. */
    private fun animateLettersFlash() {
        for (i in 0 until lettersRow.childCount) {
            lettersRow.getChildAt(i).animate()
                .alpha(1f).scaleX(1f).scaleY(1f)
                .setDuration(400L)
                .setInterpolator(LinearInterpolator()).start()
        }
    }

    private fun scheduleDismiss(delay: Long) {
        handler.postDelayed({ dismiss() }, delay)
    }

    private fun dismiss() {
        animate().alpha(0f).setDuration(400).withEndAction {
            // Overlay views have no ViewGroup parent; PlaceBanner.remove() handles that.
            (parent as? ViewGroup)?.removeView(this)
            onFinished()
        }.start()
    }
}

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

    /** State-border greeting: its own violet palette, separate from the amber district splash. */
    fun showState(state: String): Boolean =
        showSplash(
            "YOU HAVE ENTERED",
            state.uppercase(),
            "NEW STATE • DRIVE SAFE",
            SplashStyle.STATE
        )

    /** Home arrival: animated full-screen banner, cycling through its styles. */
    fun showHome(): Boolean {
        val style = HomeBannerCycle.next(ctx)
        HomeBannerCycle.markShown(ctx, style)
        return showHomeStyle(style, "HOME BANNER")
    }

    /** Manual previews use the same code path but do not advance the rotation. */
    fun previewCurrentHome(): Boolean = previewHome(HomeBannerCycle.next(ctx))

    fun previewLatestHome(): Boolean = previewHome(HomeBannerCycle.latest(ctx))

    fun previewHome(style: HomeBannerStyle): Boolean =
        showHomeStyle(style, "HOME BANNER PREVIEW")

    private fun showHomeStyle(style: HomeBannerStyle, logTag: String): Boolean {
        if (!Settings.canDrawOverlays(ctx)) {
            logEvent(ctx, "SPLASH blocked: overlay permission missing")
            return false
        }
        logEvent(ctx, "$logTag ${style.name}")
        handler.post {
            remove()
            lateinit var banner: HomeBannerView
            banner = HomeBannerView(
                ctx,
                style,
                onFinished = { if (current === banner) remove() },
                onOpenApp = {
                    openCarxFromOverlay(ctx, "BANNER double tap")
                    handler.post { if (current === banner) remove() }
                }
            )
            try {
                wm.addView(banner, splashOverlayParams())
            } catch (e: Exception) {
                logEvent(ctx, "SPLASH error: ${e.javaClass.simpleName}")
                return@post
            }
            current = banner
            DriveState.citySplashVisible = true
        }
        return true
    }

    /** Each arrival type gets its own palette: district amber, places violet, etc. */
    private enum class SplashStyle { CITY, TOWN, DISTRICT, STATE, HOME, AIRPORT, SPOT }

    /** Airports and tourist spots share the violet palette — no video step for either. */
    fun showLandmark(landmark: Landmark): Boolean = showSplash(
        "WELCOME TO",
        landmark.name,
        landmark.subtitle,
        if (landmark.kind == LandmarkKind.AIRPORT) SplashStyle.AIRPORT else SplashStyle.SPOT
    )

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

    /** Shared full-screen overlay params for every splash, including the home banner. */
    @Suppress("DEPRECATION")
    private fun splashOverlayParams(): WindowManager.LayoutParams {
        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            WindowManager.LayoutParams.TYPE_SYSTEM_ALERT
        }
        return WindowManager.LayoutParams(
            MATCH_PARENT, MATCH_PARENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            // Cover the system bars where the ROM allows it.
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                systemUiVisibility = (
                        View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        )
            }
        }
    }

    /**
     * Full-screen splash: a dark gradient fills the whole display, the place name
     * animates in letter by letter, then the splash fades away by itself. The home
     * arrival uses the same full-screen treatment with a green palette.
     */
    private fun buildSplash(title: String, name: String, sub: String, style: SplashStyle) {
        remove()

        val home = style == SplashStyle.HOME
        val district = style == SplashStyle.DISTRICT
        val stateChange = style == SplashStyle.STATE
        val airport = style == SplashStyle.AIRPORT
        val spot = style == SplashStyle.SPOT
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

        val accent = when {
            home -> 0xFF4ADE80.toInt()
            district -> 0xFFFFC66D.toInt()
            stateChange || airport || spot -> 0xFFC084FC.toInt()
            else -> 0xFF35E0C4.toInt()
        }
        val accentSoft = when {
            home -> 0xFFBBF7D0.toInt()
            district -> 0xFFFFE3AE.toInt()
            stateChange || airport || spot -> 0xFFE9D5FF.toInt()
            else -> 0xFFA8F0E4.toInt()
        }

        val root = FrameLayout(ctx).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                when {
                    home -> intArrayOf(0xF6061710.toInt(), 0xF60A2E1C.toInt(), 0xF606492B.toInt())
                    district -> intArrayOf(0xF60D0B06.toInt(), 0xF61C1408.toInt(), 0xF63A2408.toInt())
                    stateChange || airport || spot ->
                        intArrayOf(0xF60B0716.toInt(), 0xF6180B33.toInt(), 0xF6330A5C.toInt())
                    else -> intArrayOf(0xF6071018.toInt(), 0xF60A2530.toInt(), 0xF6073A31.toInt())
                }
            )
            alpha = 0f
        }

        // Soft halo behind the name.
        val glow = View(ctx).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                gradientType = GradientDrawable.RADIAL_GRADIENT
                colors = when {
                    home -> intArrayOf(0x404ADE80, 0x004ADE80)
                    district -> intArrayOf(0x40FFC66D, 0x00FFC66D)
                    stateChange || airport || spot -> intArrayOf(0x40C084FC, 0x00C084FC)
                    else -> intArrayOf(0x4035E0C4, 0x0035E0C4)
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
            setTextColor(when {
                home -> 0x804ADE80.toInt()
                district -> 0x80FFC66D.toInt()
                stateChange || airport || spot -> 0x80C084FC.toInt()
                else -> 0x8035E0C4.toInt()
            })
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
            setTextColor(when {
                home -> 0xFFDFFFE9.toInt()
                stateChange || airport || spot -> 0xFFF3E8FF.toInt()
                else -> 0xFFD6FFF7.toInt()
            })
            textSize = 14f
            letterSpacing = 0.22f
            gravity = Gravity.CENTER
            setPadding(dp(20), dp(12), dp(20), 0)
            alpha = 0f
        }
        content.addView(subView)

        root.addView(content, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER))

        val lp = splashOverlayParams()
        try {
            wm.addView(root, lp)
        } catch (e: Exception) {
            logEvent(ctx, "SPLASH error: ${e.javaClass.simpleName}")
            return
        }
        current = root
        DriveState.citySplashVisible = true
        setDoubleTapToOpen(root) {
            openCarxFromOverlay(ctx, "SPLASH double tap")
            handler.post {
                dismissTask?.let { task -> handler.removeCallbacks(task) }
                if (current === root) remove()
            }
        }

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

        // Every splash is held for the same 10 seconds, then fades away.
        val dismissAt = BANNER_DISPLAY_MS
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
    private var lastStateName: String? = null
    private var lastTownName: String? = null
    private var townArmed = true
    private var lastPlaceName: String? = null
    private var homeArmed = true

    /** Airports and tourist spots re-arm only after the vehicle leaves them. */
    private val landmarkArmed = LANDMARKS.map { it.id }.toMutableSet()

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
        Districts.load(this)

        val sp = Prefs.sp(this)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == PREF_MINI_DASHBOARD) applyMiniDashboard()
        }
        sp.registerOnSharedPreferenceChangeListener(listener)
        prefListener = listener
        applyMiniDashboard()
        val storedDay = sp.getLong("trip_started_at", 0L)
        val today = startOfLocalDay(System.currentTimeMillis())
        // Old data is kept only when it belongs to this calendar day. Anything
        // saved before 12:00 AM today is replaced, not kept for a rolling 24 h.
        val tripExpired = storedDay > 0L && isDifferentLocalDay(storedDay, System.currentTimeMillis())
        if (tripExpired) {
            logEvent(this, "TRIP reset (new day)")
            tripKm = 0.0
            tripSeconds = 0.0
        } else {
            tripKm = sp.getLong("trip_m", 0L) / 1000.0
            tripSeconds = sp.getLong("trip_sec", 0L).toDouble()
        }
        tripStartedAt = today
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
            DriveState.resetTrip()
            tripKm = DriveState.tripKm
            tripSeconds = DriveState.tripSeconds.toDouble()
            tripStartedAt = DriveState.tripStartedAt
            persistTrip()
        }
        // The user may have just granted the overlay permission in Settings.
        if (::mini.isInitialized) {
            // Opening carx clears a × dismissal, so the strip comes back as before.
            if (intent?.getBooleanExtra("mini_reopen", false) == true) mini.resumeAfterAppOpen()
            applyMiniDashboard()
            if (intent?.getBooleanExtra("mini_reset", false) == true) mini.resetPosition()
        }
        return START_STICKY
    }

    private fun onLocation(loc: Location) {
        val sp = Prefs.sp(this)
        val nowElapsed = SystemClock.elapsedRealtime()

        // Replace trip data at 12:00 AM local time, even if the service never stopped.
        val nowWall = System.currentTimeMillis()
        val today = startOfLocalDay(nowWall)
        if (tripStartedAt > 0L && isDifferentLocalDay(tripStartedAt, nowWall)) {
            logEvent(this, "TRIP reset (new day)")
            tripKm = 0.0
            tripSeconds = 0.0
            tripStartedAt = today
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
            if (tripStartedAt == 0L) tripStartedAt = today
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

        // ---- city, district, state and town detection ----
        val city = nearestCity(loc.latitude, loc.longitude)
        // Districts come from real boundary polygons, not from whatever city
        // point happens to be closest. Outside the bundled boundary coverage
        // the nearest city is still used as a fallback.
        val area = Districts.at(loc.latitude, loc.longitude)
        val effectiveDistrict = area?.district ?: city?.district
        val effectiveState = area?.state ?: city?.state
        DriveState.currentCity = city
        DriveState.currentDistrict = effectiveDistrict
        DriveState.currentState = effectiveState
        if (city != null && city.name != lastCityName) {
            lastCityName = city.name
            saveVisitedCity(this, city)
            logEvent(this, "CITY ${city.name} (${city.district}, ${city.state})")
        }

        val insideTown = townAt(loc.latitude, loc.longitude)
        var greeted = false

        // ---- airport / tourist-spot arrivals ----
        // These win over the generic city/town/district greetings: reaching the
        // airport or Munnar is more specific than entering its district.
        var lastLandmark = sp.getString("last_landmark", null)
        LANDMARKS.forEach { lm ->
            val d = distanceMeters(loc.latitude, loc.longitude, lm.lat, lm.lng)
            if (d > lm.exitRadiusM()) {
                landmarkArmed.add(lm.id)
                if (lastLandmark == lm.id) {
                    sp.edit().remove("last_landmark").apply()
                    lastLandmark = null
                }
            }
        }
        val enteredLandmark = LANDMARKS
            .filter { it.id in landmarkArmed && it.id != lastLandmark }
            .map { it to distanceMeters(loc.latitude, loc.longitude, it.lat, it.lng) }
            .filter { (lm, d) -> d <= lm.radiusM }
            .minByOrNull { it.second }
            ?.first
        if (enteredLandmark != null && !DriveState.welcomeVisible) {
            landmarkArmed.remove(enteredLandmark.id)
            sp.edit()
                .putString("last_landmark", enteredLandmark.id)
                .putLong("last_landmark_at", System.currentTimeMillis())
                .apply()
            logEvent(this, "LANDMARK ${enteredLandmark.name}")
            banner.showLandmark(enteredLandmark)

            // Mark the town/district as already greeted so the same name is not
            // shown again a few seconds later by the generic town check.
            if (insideTown != null &&
                distanceMeters(loc.latitude, loc.longitude, insideTown.lat, insideTown.lng) <=
                TOWN_RADIUS_M
            ) {
                lastTownName = insideTown.name
                townArmed = false
            }
            lastDistrictName = effectiveDistrict
            lastStateName = effectiveState
            greeted = true
            // Airports and tourist spots get the violet full-screen welcome,
            // just like a city. No clip has to be picked for it to work.
        }

        // An airport/spot welcome already covers the delayed boot greeting.
        if (greeted) bootGreeting = false

        // Two independent greetings:
        //   1. crossing into a new district  -> amber "YOU HAVE ENTERED <DISTRICT> DISTRICT"
        //   2. reaching the town centre (1 km) -> teal "WELCOME TO <TOWN>"
        // Because they keep separate state, the town greeting is not suppressed by the
        // district greeting that fired earlier on the same drive.
        if (!greeted && bootGreeting && city != null) {
            // The system boot broadcast can arrive after the first fix (for example when the
            // app was opened manually right after boot). Still greet the driver once.
            bootGreeting = false
            lastDistrictName = effectiveDistrict
            lastStateName = effectiveState
            logEvent(this, "BOOT GREETING ${city.name} (late)")
            if (!DriveState.welcomeVisible) banner.showCity(city, boot = true)
            greeted = true
        }

        // Re-arm only after moving well clear of the town, so GPS jitter at the
        // 1 km boundary cannot replay the same splash. This runs before the entry
        // check so moving straight from one town into another still greets once.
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

        // A town just across a district border must not greet while the vehicle
        // is still in the neighbouring district.
        if (!greeted && insideTown != null && townArmed &&
            (effectiveDistrict == null || insideTown.district == effectiveDistrict)
        ) {
            townArmed = false
            lastTownName = insideTown.name
            lastDistrictName = effectiveDistrict ?: insideTown.district
            lastStateName = effectiveState ?: insideTown.state
            logEvent(this, "TOWN ${insideTown.name} (${insideTown.district})")
            if (!DriveState.welcomeVisible) banner.showTown(insideTown)
            greeted = true
        }

        if (!greeted && effectiveState != null && effectiveState != lastStateName) {
            val previousState = lastStateName
            lastStateName = effectiveState
            lastDistrictName = effectiveDistrict
            if (previousState != null) {
                logEvent(this, "STATE $effectiveState")
                if (!DriveState.welcomeVisible) banner.showState(effectiveState)
            }
        } else if (!greeted && effectiveDistrict != null && effectiveDistrict != lastDistrictName) {
            lastDistrictName = effectiveDistrict
            lastStateName = effectiveState
            logEvent(this, "DISTRICT $effectiveDistrict")
            if (!DriveState.welcomeVisible) banner.showDistrict(effectiveDistrict)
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
    private var closing = false
    private var unregisterBack: (() -> Unit)? = null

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
        unregisterBack = registerCarxBack { onVideoBack() }

        val sp = Prefs.sp(this)
        val uri = sp.getString("video_uri", null)
        if (uri == null) { finish(); return }

        // The video itself is carx in front, so cancel any earlier Back/HOME exit.
        DriveState.userLeftApp = false
        markOnScreen(intent.getLongExtra("welcome_token", sp.getLong("welcome_token", 0L)))

        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
        }
        val vv = VideoView(this)
        video = vv
        vv.setKeepScreenOn(true)
        vv.setOnPreparedListener { mp ->
            started = true
            ui.removeCallbacks(watchdog)
            try {
                mp.setVideoScalingMode(android.media.MediaPlayer.VIDEO_SCALING_MODE_SCALE_TO_FIT)
            } catch (_: Exception) { }
            logEvent(this, "VIDEO ready (${mp.duration / 1000}s)")
            vv.start()
        }
        vv.setOnCompletionListener { finishVideo() }
        vv.setOnErrorListener { _, _, _ ->
            logEvent(this, "VIDEO error (missing or unsupported file)")
            if (!playFallback()) finishVideo()
            true
        }
        root.addView(vv, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT, Gravity.CENTER))
        setContentView(root)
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
        if (closing) return
        closing = true
        ui.removeCallbacks(watchdog)
        DriveState.welcomeVisible = false
        Prefs.sp(this).edit().putBoolean("welcome_pending", false).apply()
        finish()
        // The dashboard may not have opened behind the video (for example when
        // background app starts are restricted), so make sure it is next.
        if (!DriveState.dashboardVisible) {
            launchDashboard(this, "VIDEO done")
        }
    }

    /** Back must close the video the same way as a normal completion. */
    private fun onVideoBack() {
        logEvent(this, "VIDEO back")
        finishVideo()
    }

    /** Older Android versions still deliver Back through this method. */
    override fun onBackPressed() {
        @Suppress("DEPRECATION")
        onVideoBack()
    }

    /** HOME during the video is also a deliberate exit, not a request to auto-open. */
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        DriveState.userLeftApp = true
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
        unregisterBack?.invoke()
        ui.removeCallbacks(watchdog)
        DriveState.welcomeVisible = false
        Prefs.sp(this).edit().putBoolean("welcome_pending", false).apply()
        video = null
        super.onDestroy()
    }
}
