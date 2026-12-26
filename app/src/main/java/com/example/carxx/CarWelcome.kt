package com.example.carxx

import android.animation.ObjectAnimator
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
import android.os.PowerManager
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
import kotlin.math.roundToInt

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

/** Welcome video plays to its full length, then returns to the carx dashboard. */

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
    if (!DriveState.dashboardVisible) {
        // Never pop the video over the reverse camera or any other app. A fresh
        // launch sets dashboardVisible just before this call.
        logEvent(c, "VIDEO $source -> skipped (dashboard not in front)")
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
): Boolean {
    val sp = Prefs.sp(c)
    val allowed = when {
        requireAppOpenToggle -> sp.getBoolean("video_on_open", true)
        requireBootToggle || force -> sp.getBoolean("video_on_boot", true)
        else -> sp.getBoolean("video_enabled", true)
    }
    if (!allowed) {
        logEvent(c, "$source -> skipped (disabled)")
        return false
    }
    if (sp.getString("video_uri", null) == null) {
        logEvent(c, "$source -> skipped (no video)")
        return false
    }

    val intervalMin = sp.getInt("welcome_interval_min", DEFAULT_WELCOME_INTERVAL_MIN)
        .coerceAtLeast(0)
    val now = System.currentTimeMillis()
    val last = sp.getLong("last_welcome", 0L)

    if (!force && intervalMin > 0 && now - last < intervalMin * 60_000L) {
        val minsAgo = ((now - last) / 60_000L).coerceAtLeast(0)
        val leftSec = ((intervalMin * 60_000L - (now - last)) / 1000L).coerceAtLeast(0)
        logEvent(
            c,
            "$source -> skipped (played ${minsAgo}m ago, repeat every ${intervalMin}m, ${leftSec}s left)"
        )
        return false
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
    return true
}

/**
 * Retries a welcome video that never reached the screen. The alarm fires
 * [StartupReceiver] with `welcome_retry = true`.
 */
fun scheduleWelcomeRetry(c: Context, delayMs: Long, attempt: Int) {
    if (gentleAutoStartEnabled(c)) return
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
 * The trigger is a fresh app open: the welcome video is checked once when
 * [MainActivity] is created. Returning from the reverse camera, HOME or any
 * other app only resumes the existing activity and never replays it.
 *
 * [firstOpen] is true for the first resume of a freshly opened activity.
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
 * Wake/boot auto-open should replay the welcome video even when Android reuses
 * the existing MainActivity instance (onNewIntent instead of onCreate).
 * It honors the repeat interval chosen in Settings (e.g. 15 minutes) and the
 * boot-video toggle, so a video played recently is not repeated on auto launch.
 */
fun welcomeOnAutoWake(c: Context): Boolean {
    if (DriveState.welcomeVisible) return false
    val sp = Prefs.sp(c)
    val uri = sp.getString("video_uri", null) ?: return false
    // Only play on auto-wake when a local video file really exists. A missing USB
    // video would otherwise flash a black WelcomeActivity and fall back to HOME.
    val local = internalVideoFile(c) != null ||
        (uri.startsWith("/") && java.io.File(uri).isFile) ||
        (uri.startsWith("file:") && java.io.File(Uri.parse(uri).path ?: "").isFile)
    if (!local) {
        logEvent(c, "AUTO WAKE -> video skipped (no local file)")
        return false
    }
    // Play once per fresh auto/HOME launch, never on alarm-clock retries of the
    // same ignition event. A day-based token used to block every auto launch
    // after the first one of the day.
    val now = System.currentTimeMillis()
    if (now - sp.getLong("last_welcome", 0L) < 15_000L) {
        logEvent(c, "AUTO WAKE -> video skipped (just played)")
        return false
    }
    val launchAt = sp.getLong(PREF_AUTO_LAUNCH_AT, 0L)
    val wakeAt = sp.getLong(PREF_WAKE_EVENT_AT, 0L)
    val token = when {
        launchAt > 0L && now - launchAt < 120_000L -> launchAt
        wakeAt > 0L && now - wakeAt < 120_000L -> wakeAt
        else -> {
            logEvent(c, "AUTO WAKE -> video skipped (no fresh launch event)")
            return false
        }
    }
    val lastToken = sp.getLong("welcome_auto_wake_token", -1L)
    if (lastToken == token) {
        logEvent(c, "AUTO WAKE -> video skipped (already played for this wake)")
        return false
    }
    // Respect "Show it again only after" on auto launches too; only mark this
    // wake token when the video is actually due and starts.
    val started = launchWelcome(c, "AUTO WAKE", force = false, requireBootToggle = true)
    if (started) sp.edit().putLong("welcome_auto_wake_token", token).apply()
    return started
}

/** Marks a fresh boot/HOME/wake-driven carx launch so the welcome video can play once for it. */
fun markAutoLaunch(c: Context, source: String) {
    val now = System.currentTimeMillis()
    Prefs.sp(c).edit()
        .putLong(PREF_AUTO_LAUNCH_AT, now)
        .putLong(PREF_WAKE_EVENT_AT, now)
        .apply()
    logEvent(c, "AUTO LAUNCH ($source)")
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
const val PREF_AUTO_WAKE_AFTER_RESTART = "auto_wake_after_restart"
const val EXTRA_AUTO_WAKE = "carx_auto_wake"

/** Master switch for boot/wake auto-open. This does not change the launcher. */
fun autoWakeAfterRestartEnabled(c: Context): Boolean =
    Prefs.sp(c).getBoolean(PREF_AUTO_WAKE_AFTER_RESTART, true)

/**
 * Safe/calm mode for head units that are sensitive to repeated alarm and GPS
 * re-registration during boot. Keeps manual app use and the GPS service, but
 * stops repeating wake/keep-alive alarms and GPS re-arming.
 */
const val PREF_GENTLE_AUTOSTART = "gentle_autostart"
fun gentleAutoStartEnabled(c: Context): Boolean =
    Prefs.sp(c).getBoolean(PREF_GENTLE_AUTOSTART, false)

const val PREF_DASHBOARD_FOREGROUND_AT = "dashboard_foreground_at"
const val PREF_WAKE_EVENT_AT = "wake_event_at"
const val PREF_AUTO_LAUNCH_AT = "auto_launch_at"
const val PREF_DISPLAY_WAS_ON = "display_was_on"
const val PREF_LAUNCHER_MODE = "launcher_mode"
const val ACTION_DISPLAY_WAKE_CHECK = "com.example.carxx.DISPLAY_WAKE_CHECK"

/** Persisted so a display-wake receiver can tell if the dashboard is in front even after process death. */
fun markDashboardForeground(c: Context) {
    Prefs.sp(c).edit().putLong(PREF_DASHBOARD_FOREGROUND_AT, System.currentTimeMillis()).apply()
}

fun markDashboardBackground(c: Context) {
    Prefs.sp(c).edit().putLong(PREF_DASHBOARD_FOREGROUND_AT, 0L).apply()
}

fun isDashboardInFront(c: Context): Boolean {
    if (DriveState.dashboardVisible || DriveState.welcomeVisible) return true
    val at = Prefs.sp(c).getLong(PREF_DASHBOARD_FOREGROUND_AT, 0L)
    return at > 0L && System.currentTimeMillis() - at < 45_000L
}

fun isDisplayInteractive(c: Context): Boolean = try {
    val pm = c.getSystemService(PowerManager::class.java)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT_WATCH) pm.isInteractive
    else @Suppress("DEPRECATION") pm.isScreenOn
} catch (_: Exception) {
    false
}

fun isCarxLauncherModeEnabled(c: Context): Boolean =
    Prefs.sp(c).getBoolean("home_alias", false) || Prefs.sp(c).getBoolean(PREF_LAUNCHER_MODE, false)

fun isHomeIntent(intent: Intent?): Boolean {
    if (intent == null) return false
    return intent.action == Intent.ACTION_MAIN && intent.hasCategory(Intent.CATEGORY_HOME)
}

fun launchRealSystemHome(a: Activity): Boolean {
    return try {
        val pm = a.packageManager
        val query = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val resolved = pm.queryIntentActivities(query, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)
        val target = resolved
            .mapNotNull { it.activityInfo }
            .firstOrNull { info -> info.packageName != a.packageName }
        if (target == null) {
            logEvent(a, "HOME handoff: no system launcher found")
            false
        } else {
            val i = Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_HOME)
                .setComponent(ComponentName(target.packageName, target.name))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            a.startActivity(i)
            logEvent(a, "HOME handoff -> ${target.packageName}")
            true
        }
    } catch (e: Exception) {
        logEvent(a, "HOME handoff failed: ${e.javaClass.simpleName}")
        false
    }
}

/** Debounces duplicate wake broadcasts; only set when an activity start actually succeeds. */
private var lastAutoWakeOpenAt = 0L

/**
 * Opens the dashboard after a boot or a screen wake. Unlike [launchDashboard],
 * this intentionally overrides the Back/HOME "driver left" guard: a restart or
 * ignition wake is a fresh event. The Settings switch is the way to opt out.
 */
fun launchDashboardAfterWake(c: Context, source: String): Boolean {
    if (!autoWakeAfterRestartEnabled(c)) {
        logEvent(c, "$source skipped (auto wake disabled)")
        return false
    }
    if (DriveState.welcomeVisible) {
        logEvent(c, "$source deferred (welcome video)")
        return false
    }
    val now = SystemClock.elapsedRealtime()
    if (now - lastAutoWakeOpenAt < 2_000L) return false
    if (isDashboardInFront(c)) {
        logEvent(c, "$source -> already in front")
        return false
    }
    DriveState.userLeftApp = false

    // A head unit can go back to sleep before a background activity start is
    // processed. Hold a partial wake lock just long enough to finish the launch.
    try {
        val pm = c.getSystemService(PowerManager::class.java)
        pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "carxx:auto_wake")
            .acquire(10_000L)
    } catch (_: Exception) {
    }

    return try {
        c.startActivity(
            Intent(c, MainActivity::class.java).apply {
                putExtra(EXTRA_AUTO_WAKE, true)
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_CLEAR_TOP or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP
                )
            }
        )
        lastAutoWakeOpenAt = now
        logEvent(c, "$source -> OPEN dashboard (wake)")
        true
    } catch (e: Exception) {
        logEvent(c, "$source -> dashboard blocked (${e.javaClass.simpleName})")
        false
    }
}

/**
 * Periodic safety net: wakes the process even in Doze to check whether the
 * display came on and the dashboard is missing. Re-arms itself every call.
 */
fun scheduleDisplayWakeCheck(c: Context, delayMs: Long = 20_000L) {
    if (!autoWakeAfterRestartEnabled(c) || gentleAutoStartEnabled(c)) return
    if (!Prefs.sp(c).getBoolean("open_on_wake", true)) return
    try {
        val am = c.getSystemService(AlarmManager::class.java)
        val pi = PendingIntent.getBroadcast(
            c, 700,
            Intent(c, DisplayWakeReceiver::class.java).setAction(ACTION_DISPLAY_WAKE_CHECK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val at = System.currentTimeMillis() + delayMs
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        } else {
            am.set(AlarmManager.RTC_WAKEUP, at, pi)
        }
    } catch (e: Exception) {
        logEvent(c, "WAKE check not scheduled: ${e.javaClass.simpleName}")
    }
}

/**
 * Unified display-wake handler. [fromWakeBroadcast] is true for a fresh
 * SCREEN_ON/USER_PRESENT event; otherwise this only retries a recent wake that
 * did not manage to bring the dashboard to the front.
 */
fun handleDisplayWake(c: Context, source: String, fromWakeBroadcast: Boolean = false) {
    if (!autoWakeAfterRestartEnabled(c)) return
    if (!Prefs.sp(c).getBoolean("open_on_wake", true)) return
    if (!isDisplayInteractive(c)) return
    val sp = Prefs.sp(c)
    val now = System.currentTimeMillis()
    if (fromWakeBroadcast) {
        sp.edit().putLong(PREF_WAKE_EVENT_AT, now).apply()
        markPowerOn(c, source)
    } else {
        val at = sp.getLong(PREF_WAKE_EVENT_AT, 0L)
        if (at <= 0L || now - at > 75_000L) return
    }
    if (isDashboardInFront(c)) {
        scheduleDisplayWakeCheck(c, 30_000L)
        return
    }
    try { c.startTripService(Intent(c, TripService::class.java)) } catch (_: Exception) { }
    val opened = launchDashboardAfterWake(c, source)
    // Alarm-clock activity launches are exempt from Android 10+ background start
    // limits, so they still work when the process was killed or the launcher takes
    // focus back after wake. Only schedule on a fresh wake to avoid loops.
    if (fromWakeBroadcast) {
        scheduleDashboardWakeAlarm(c, 1_200L, 600)
        scheduleDashboardWakeAlarm(c, 6_000L, 601)
    }
    scheduleDisplayWakeCheck(c, 20_000L)
    if (!opened && !Settings.canDrawOverlays(c)) notifyDashboardReady(c)
}

class DisplayWakeReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val action = i.action ?: return
        val sp = Prefs.sp(c)
        if (action == Intent.ACTION_SCREEN_OFF) {
            markDashboardBackground(c)
            sp.edit().putBoolean(PREF_DISPLAY_WAS_ON, false).apply()
            scheduleDisplayWakeCheck(c, 30_000L)
            return
        }
        if (action == Intent.ACTION_SCREEN_ON || action == Intent.ACTION_USER_PRESENT) {
            sp.edit().putBoolean(PREF_DISPLAY_WAS_ON, true).apply()
            handleDisplayWake(c, "WAKE:${action.substringAfterLast('.')}", fromWakeBroadcast = true)
        } else if (action == ACTION_DISPLAY_WAKE_CHECK) {
            val interactive = isDisplayInteractive(c)
            scheduleDisplayWakeCheck(c, if (interactive) 20_000L else 30_000L)
            val wasOn = sp.getBoolean(PREF_DISPLAY_WAS_ON, false)
            if (interactive && !wasOn) {
                // Display came on while the process was dead/asleep and no
                // SCREEN_ON broadcast reached a live receiver. Treat it as a
                // fresh ignition/key-on wake.
                sp.edit().putBoolean(PREF_DISPLAY_WAS_ON, true).apply()
                logEvent(c, "DISPLAY WAKE detected by check")
                handleDisplayWake(c, "WAKE DETECTED", fromWakeBroadcast = true)
            } else if (!interactive) {
                if (wasOn) markDashboardBackground(c)
                sp.edit().putBoolean(PREF_DISPLAY_WAS_ON, false).apply()
            } else {
                handleDisplayWake(c, "WAKE CHECK")
            }
        }
    }
}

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
    if (gentleAutoStartEnabled(c)) return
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

/**
 * Schedules a direct activity launch via AlarmManager alarm clock. Alarm-clock
 * PendingIntents are exempt from Android 10+ background activity-start limits,
 * which makes this the most reliable way to auto-open the dashboard on boot/wake.
 */
fun scheduleDashboardWakeAlarm(c: Context, delayMs: Long, attempt: Int) {
    if (!autoWakeAfterRestartEnabled(c) || gentleAutoStartEnabled(c)) return
    try {
        val am = c.getSystemService(AlarmManager::class.java)
        val openIntent = Intent(c, MainActivity::class.java).apply {
            putExtra(EXTRA_AUTO_WAKE, true)
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
        }
        val openPi = PendingIntent.getActivity(
            c, 300 + attempt, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val at = System.currentTimeMillis() + delayMs
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            am.setAlarmClock(AlarmManager.AlarmClockInfo(at, openPi), openPi)
        } else {
            am.set(AlarmManager.RTC_WAKEUP, at, openPi)
        }
    } catch (e: Exception) {
        logEvent(c, "WAKE alarm not scheduled: ${e.javaClass.simpleName}")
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
        if (autoWakeAfterRestartEnabled(c) && Prefs.sp(c).getBoolean("open_on_boot", true)) {
            launchDashboardAfterWake(c, "RETRY#${attempt + 1}")
            if (!Settings.canDrawOverlays(c)) notifyDashboardReady(c)
            // Also schedule a direct alarm-clock launch for this retry pass.
            scheduleDashboardWakeAlarm(c, 1_500L, attempt + 10)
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
/** Default full-screen banner duration. The home banner uses its own 30s timeline. */
const val BANNER_DISPLAY_MS = 10_000L
const val HOME_BANNER_DISPLAY_MS = 30_000L

// ---------- Overspeed limit (chosen in Settings) ----------
const val PREF_SPEED_LIMIT_KMH = "overspeed_limit_kmh"
const val DEFAULT_SPEED_LIMIT_KMH = 100
val SPEED_LIMIT_OPTIONS = listOf(40, 50, 60, 70, 80, 100, 120)

/** Reads the saved limit, falling back to 100 if an old/invalid value is stored. */
fun savedSpeedLimitKmh(c: Context): Int {
    val stored = Prefs.sp(c).getInt(PREF_SPEED_LIMIT_KMH, DEFAULT_SPEED_LIMIT_KMH)
    return SPEED_LIMIT_OPTIONS.firstOrNull { it == stored } ?: DEFAULT_SPEED_LIMIT_KMH
}

/** The alert re-arms 5 km/h below the chosen limit so it cannot flicker. */
private fun overspeedClearKmh(limitKmh: Int): Float = (limitKmh - 5).coerceAtLeast(0).toFloat()

/** Anything faster than this from a single GPS fix is treated as a satellite spike. */
const val MAX_PLAUSIBLE_MPS = 64f
const val MAX_PLAUSIBLE_KMH = MAX_PLAUSIBLE_MPS * 3.6f

/** Continuous driving reminder: one rest alert every 2 hours behind the wheel. */
const val REST_REMINDER_INTERVAL_SEC = 2 * 3600
const val PARKED_RESET_MS = 5 * 60_000L
const val PREF_CONTINUOUS_DRIVE_SEC = "continuous_drive_sec"
const val PREF_NEXT_REST_REMINDER_SEC = "next_rest_reminder_sec"

/** User calibration for the difference between the gauge and the car speedometer. */
const val PREF_SPEED_OFFSET_KMH = "speed_offset_kmh"
const val MAX_SPEED_OFFSET_KMH = 15

fun savedSpeedOffsetKmh(c: Context): Float =
    Prefs.sp(c).getInt(PREF_SPEED_OFFSET_KMH, 0)
        .coerceIn(-MAX_SPEED_OFFSET_KMH, MAX_SPEED_OFFSET_KMH)
        .toFloat()

/** The home arrival banner uses one clean, premium white design. */
enum class HomeBannerStyle { WHITE }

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

/** Full-screen destination-arrival banner (landscape head unit), styled like the city welcome. */
class HomeBannerView(
    context: Context,
    private val destinationPlace: String = "HOME",
    private val reachedLabel: String = "REACHED HOME",
    private val onFinished: () -> Unit = {},
    private val onOpenApp: () -> Unit = {}
) : FrameLayout(context) {

    private val handler = Handler(Looper.getMainLooper())

    private fun dp(v: Float) =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)

    private val accent = Color.parseColor("#8686AC")
    private val ink = Color.WHITE
    private val soft = Color.parseColor("#DDDDEE")

    private val stage1 = LinearLayout(context)
    private val brand = TextView(context)
    private val welcomeBack = TextView(context)
    private val reachedRow = LinearLayout(context)
    private val stageLine = View(context)

    private val stage2 = LinearLayout(context)
    private val instruction = TextView(context)
    private val rideHeading = TextView(context)
    private val statsRow = LinearLayout(context)
    private val statTiles = mutableListOf<LinearLayout>()

    private val journeyStage = LinearLayout(context)
    private lateinit var journeyRoute: TravelRouteView
    private val journeyNow = TextView(context)
    private val routeStops = buildRouteStops()

    private val reachedText = reachedLabel

    init {
        setDoubleTapToOpen(this) { onOpenApp() }

        // Full-screen gradient, exactly like the normal city welcome.
        background = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(0xFF272757.toInt(), 0xFF8686AC.toInt())
        )

        buildStageOne()
        buildJourneyStage()
        buildStageTwo()
    }

    /** Uses today's recorded route; falls back to saved/current places if needed. */
    private fun buildRouteStops(): List<String> {
        fun key(s: String) = s.lowercase(Locale.US)
        val destination = destinationPlace
        val recorded = readTripPlaces(context)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .fold(mutableListOf<String>()) { acc, name ->
                if (acc.lastOrNull()?.let { key(it) == key(name) } != true) acc.add(name)
                acc
            }

        val sampled = if (recorded.size <= 2) {
            recorded
        } else {
            // Keep route readable: show first, then every 6th place, then last.
            val picked = mutableListOf<String>()
            picked.add(recorded.first())
            var i = 6
            while (i < recorded.lastIndex) {
                picked.add(recorded[i])
                i += 6
            }
            if (picked.lastOrNull()?.let { key(it) == key(recorded.last()) } != true) {
                picked.add(recorded.last())
            }
            picked
        }

        val places = if (sampled.isEmpty()) {
            val current = DriveState.currentCity?.name ?: HOMETOWN
            val saved = readVisitedCities(context)
                .map { it.name }
                .fold(mutableListOf<String>()) { acc, name ->
                    if (acc.lastOrNull()?.let { key(it) == key(name) } != true) acc.add(name)
                    acc
                }
                .takeLast(5)
            (listOf(current) + saved).fold(mutableListOf<String>()) { acc, name ->
                if (acc.lastOrNull()?.let { key(it) == key(name) } != true) acc.add(name)
                acc
            }.takeLast(6)
        } else sampled

        val withDestination = (places + destination).fold(mutableListOf<String>()) { acc, name ->
            if (acc.lastOrNull()?.let { key(it) == key(name) } != true) acc.add(name)
            acc
        }
        return if (withDestination.size < 2) listOf(HOMETOWN, destination) else withDestination.takeLast(8)
    }

    private fun buildStageOne() {
        stage1.orientation = LinearLayout.VERTICAL
        stage1.gravity = Gravity.CENTER_HORIZONTAL
        stage1.setPadding(dp(36f).toInt(), dp(20f).toInt(), dp(36f).toInt(), dp(20f).toInt())
        addView(stage1, LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER))
        setDoubleTapToOpen(stage1) { onOpenApp() }

        brand.apply {
            text = "CARX"
            alpha = 0f
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextColor(0xCC8686AC.toInt())
            letterSpacing = 0.45f
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        stage1.addView(brand)

        welcomeBack.apply {
            text = "WELCOME BACK"
            alpha = 0f
            translationY = -dp(8f)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(soft)
            letterSpacing = 0.32f
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(0, dp(14f).toInt(), 0, dp(8f).toInt())
        }
        stage1.addView(welcomeBack)

        reachedRow.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val screenDp = resources.displayMetrics.widthPixels / resources.displayMetrics.density
        val reachedSize = (screenDp * 0.09f).coerceIn(44f, 96f)
        reachedText.forEach { ch ->
            val tv = TextView(context).apply {
                text = if (ch == ' ') " " else ch.toString()
                setTextSize(TypedValue.COMPLEX_UNIT_SP, reachedSize)
                setTextColor(ink)
                typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
                letterSpacing = 0.06f
                includeFontPadding = false
                alpha = 0f
                translationY = -dp(32f)
            }
            reachedRow.addView(tv)
        }
        stage1.addView(reachedRow)

        stageLine.background = GradientDrawable(
            GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(Color.TRANSPARENT, accent, Color.TRANSPARENT)
        )
        stageLine.scaleX = 0f
        stageLine.pivotX = 0.5f
        stage1.addView(stageLine, LinearLayout.LayoutParams(MATCH_PARENT, dp(2f).toInt()).apply {
            topMargin = dp(26f).toInt()
        })
    }

    /** Short route movie: shown between "REACHED DESTINATION" and today's figures. */
    private fun buildJourneyStage() {
        journeyStage.orientation = LinearLayout.VERTICAL
        journeyStage.gravity = Gravity.CENTER_HORIZONTAL
        journeyStage.setPadding(dp(20f).toInt(), dp(6f).toInt(), dp(20f).toInt(), dp(6f).toInt())
        journeyStage.alpha = 0f
        journeyStage.translationY = dp(18f)
        addView(journeyStage, LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER))
        setDoubleTapToOpen(journeyStage) { onOpenApp() }

        journeyStage.addView(TextView(context).apply {
            text = "TODAY'S JOURNEY"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(0xCC8686AC.toInt())
            letterSpacing = 0.34f
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        })

        journeyNow.apply {
            text = "${routeStops.first()}  →  $destinationPlace"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            setTextColor(ink)
            letterSpacing = 0.04f
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            setPadding(0, dp(5f).toInt(), 0, dp(2f).toInt())
        }
        journeyStage.addView(journeyNow)

        journeyRoute = TravelRouteView(context, routeStops)
        journeyRoute.onStopChanged = { place ->
            journeyNow.text = if (place == destinationPlace) reachedLabel else "PASSING  $place"
        }
        journeyStage.addView(
            journeyRoute,
            LayoutParams(MATCH_PARENT, dp(224f).toInt()).apply {
                topMargin = dp(8f).toInt()
            }
        )
    }

    private fun buildStageTwo() {
        stage2.orientation = LinearLayout.VERTICAL
        stage2.gravity = Gravity.CENTER_HORIZONTAL
        stage2.setPadding(dp(36f).toInt(), dp(20f).toInt(), dp(36f).toInt(), dp(20f).toInt())
        stage2.alpha = 0f
        stage2.translationY = dp(26f)
        addView(stage2, LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER))
        setDoubleTapToOpen(stage2) { onOpenApp() }

        instruction.apply {
            text = "KEEP THE VEHICLE IN IDLE\nBEFORE TURNING OFF"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            setTextColor(soft)
            letterSpacing = 0.16f
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setLineSpacing(dp(6f), 1f)
        }
        stage2.addView(instruction)

        rideHeading.apply {
            text = "TODAY'S RIDE"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(0xCC8686AC.toInt())
            letterSpacing = 0.34f
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(0, dp(30f).toInt(), 0, 0)
        }
        stage2.addView(rideHeading)

        statsRow.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(14f).toInt(), 0, 0)
        }
        val distanceTile = statTile("DISTANCE", formatKm(DriveState.tripKm))
        val timeTile = statTile("DRIVE TIME", formatTripDuration(DriveState.tripSeconds))
        statsRow.addView(distanceTile, LinearLayout.LayoutParams(
            dp(250f).toInt(), WRAP_CONTENT
        ).apply { rightMargin = dp(9f).toInt() })
        statsRow.addView(timeTile, LinearLayout.LayoutParams(
            dp(250f).toInt(), WRAP_CONTENT
        ).apply { leftMargin = dp(9f).toInt() })
        statTiles.add(distanceTile)
        statTiles.add(timeTile)
        stage2.addView(statsRow)
    }

    private fun statTile(labelText: String, valueText: String): LinearLayout =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(28f).toInt(), dp(22f).toInt(), dp(28f).toInt(), dp(22f).toInt())
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(0xB3272757.toInt(), 0x99272757.toInt())
            ).apply {
                cornerRadius = dp(22f)
                setStroke(dp(1f).toInt(), 0x33FFFFFF)
            }
            elevation = dp(10f)
            alpha = 0f
            translationY = dp(18f)
            scaleX = 0.94f
            scaleY = 0.94f

            addView(TextView(context).apply {
                text = labelText
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(soft)
                letterSpacing = 0.24f
                gravity = Gravity.CENTER
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            })
            addView(TextView(context).apply {
                text = valueText
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 30f)
                setTextColor(ink)
                gravity = Gravity.CENTER
                typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
                includeFontPadding = false
                setPadding(0, dp(8f).toInt(), 0, 0)
            })
        }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        start()
    }

    override fun onDetachedFromWindow() {
        handler.removeCallbacksAndMessages(null)
        super.onDetachedFromWindow()
    }

    private fun start() {
        // The full welcome, route movie and figures finish inside 30 seconds.
        scheduleDismiss(HOME_BANNER_DISPLAY_MS - 450L)

        // Stage 1: "WELCOME BACK / REACHED DESTINATION".
        brand.animate().alpha(1f).setDuration(1260L).start()
        welcomeBack.animate().alpha(1f).translationY(0f)
            .setStartDelay(540L).setDuration(1440L)
            .setInterpolator(DecelerateInterpolator()).start()

        for (i in 0 until reachedRow.childCount) {
            val letter = reachedRow.getChildAt(i)
            handler.postDelayed({
                letter.animate()
                    .alpha(1f).translationY(0f)
                    .setDuration(1680L)
                    .setInterpolator(DecelerateInterpolator())
                    .start()
            }, 780L + i * 126L)
        }

        val lineStart = 780L + reachedRow.childCount * 126L
        handler.postDelayed({
            stageLine.animate()
                .scaleX(1f)
                .setDuration(2040L)
                .setInterpolator(AccelerateDecelerateInterpolator())
                .start()
        }, lineStart)

        // Stage 1: "REACHED DESTINATION" holds for the full 0–5s, then clears the
        // screen for the animated trip route.
        handler.postDelayed({
            stage1.animate()
                .alpha(0f).translationY(-dp(24f))
                .setDuration(1380L)
                .setInterpolator(AccelerateDecelerateInterpolator())
                .start()
        }, 5000L)

        // Stage 2: the car drives through today's places and ends at home.
        handler.postDelayed({
            journeyStage.animate()
                .alpha(1f).translationY(0f)
                .setDuration(1260L)
                .setInterpolator(DecelerateInterpolator())
                .start()
        }, 5250L)
        handler.postDelayed({ journeyRoute.start(13_950L) }, 5700L)
        handler.postDelayed({
            journeyStage.animate()
                .alpha(0f).translationY(-dp(20f))
                .setDuration(1260L)
                .setInterpolator(AccelerateDecelerateInterpolator())
                .start()
        }, 19_800L)

        // Stage 3: only now are today's distance and driving time revealed.
        handler.postDelayed({
            stage2.animate()
                .alpha(1f).translationY(0f)
                .setDuration(1560L)
                .setInterpolator(DecelerateInterpolator())
                .start()
        }, 20_700L)

        statTiles.forEachIndexed { i, tile ->
            handler.postDelayed({
                tile.animate()
                    .alpha(1f).translationY(0f).scaleX(1f).scaleY(1f)
                    .setDuration(1680L)
                    .setInterpolator(OvershootInterpolator(0.5f))
                    .start()
            }, 21_510L + i * 450L)
        }
    }

    private fun scheduleDismiss(delay: Long) {
        handler.postDelayed({ dismiss() }, delay)
    }

    private fun dismiss() {
        animate().alpha(0f).setDuration(450L).withEndAction {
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
        val homeTown = city.name == HOMETOWN
        val sub = when {
            homeTown -> "HOME TOWN • ${city.district.uppercase()} DISTRICT"
            boot -> "HAVE A SAFE JOURNEY\n${city.district.uppercase()} DISTRICT"
            else -> "${city.district.uppercase()} DISTRICT"
        }
        return showSplash(
            title,
            city.name,
            sub,
            if (homeTown) SplashStyle.HOME else SplashStyle.CITY
        )
    }

    /**
     * Town-centre greeting: shown only when the vehicle actually reaches the town
     * (about 1 km around its centre), not merely when the district changes. It uses
     * the teal city style so it is clearly different from the amber district splash.
     * Home town centre keeps the full-screen #272757 / #8686AC home welcome.
     */
    fun showTown(city: City): Boolean =
        showSplash(
            "WELCOME TO",
            city.name,
            "${city.district.uppercase()} DISTRICT • TOWN CENTRE\nDRIVE SAFE",
            if (city.name == HOMETOWN) SplashStyle.HOME else SplashStyle.TOWN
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

    /** Automatic home arrival: the banner says REACHED HOME. */
    fun showHome(): Boolean {
        val style = HomeBannerCycle.next(ctx)
        HomeBannerCycle.markShown(ctx, style)
        return showHomeStyle(style, "HOME BANNER", "HOME", "REACHED HOME")
    }

    /** Shifa arrival keeps its own label; it is not offered as a manual preview. */
    fun showShifa(): Boolean {
        val style = HomeBannerCycle.next(ctx)
        HomeBannerCycle.markShown(ctx, style)
        return showHomeStyle(style, "SHIFA BANNER", "SHIFA", "REACHED SHIFA")
    }

    /** Manual End trip is the only path that says REACHED DESTINATION. */
    fun showEndTrip(): Boolean {
        val style = HomeBannerCycle.next(ctx)
        HomeBannerCycle.markShown(ctx, style)
        return showHomeStyle(style, "END TRIP BANNER", "DESTINATION", "REACHED DESTINATION")
    }

    /** Manual previews use the same code path but do not advance the rotation. */
    fun previewCurrentHome(): Boolean = previewHome(HomeBannerCycle.next(ctx))

    fun previewLatestHome(): Boolean = previewHome(HomeBannerCycle.latest(ctx))

    fun previewHome(style: HomeBannerStyle): Boolean =
        showHomeStyle(style, "HOME BANNER PREVIEW", "HOME", "REACHED HOME")

    fun previewCurrentEndTrip(): Boolean = previewEndTrip(HomeBannerCycle.next(ctx))

    fun previewLatestEndTrip(): Boolean = previewEndTrip(HomeBannerCycle.latest(ctx))

    fun previewEndTrip(style: HomeBannerStyle): Boolean =
        showHomeStyle(style, "END TRIP BANNER PREVIEW", "DESTINATION", "REACHED DESTINATION")

    private fun showHomeStyle(
        style: HomeBannerStyle,
        logTag: String,
        destinationPlace: String = "HOME",
        reachedLabel: String = "REACHED HOME"
    ): Boolean {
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
                destinationPlace,
                reachedLabel,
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

    /** Overspeed: a loud red full-screen alert above the chosen speed limit. */
    fun showOverspeed(speedKmh: Float, limitKmh: Int): Boolean {
        val speed = speedKmh.roundToInt()
        logEvent(ctx, "OVERSPEED $speed km/h (limit $limitKmh)")
        playSafetyBeep(ctx, BeepKind.OVERSPEED)
        return showSplash(
            "OVERSPEED",
            "SLOW DOWN",
            "CURRENT SPEED  $speed KM/H\nLIMIT  $limitKmh KM/H  •  DRIVE SAFE",
            SplashStyle.OVERSPEED
        )
    }

    /** Continuous-driving rest reminder (2+ hours behind the wheel): ApexDrive HUD design. */
    fun showRestReminder(drivenHours: Float): Boolean {
        if (!Settings.canDrawOverlays(ctx)) {
            logEvent(ctx, "REST REMINDER blocked: overlay permission missing")
            return false
        }
        logEvent(ctx, "REST REMINDER (${drivenHours.roundToInt()}h continuous driving)")
        playSafetyBeep(ctx, BeepKind.REST)
        handler.post {
            remove()
            lateinit var view: RestBannerView
            view = RestBannerView(
                ctx,
                onFinished = { if (current === view) remove() },
                onOpenApp = {
                    openCarxFromOverlay(ctx, "REST BANNER Find Rest Stop")
                    handler.post { if (current === view) remove() }
                }
            )
            try {
                wm.addView(view, splashOverlayParams())
            } catch (e: Exception) {
                logEvent(ctx, "REST BANNER error: ${e.javaClass.simpleName}")
                return@post
            }
            current = view
            DriveState.citySplashVisible = true
        }
        return true
    }

    /** 7 PM greeting that accompanies the automatic dark-theme switch. */
    fun showEveningTheme(): Boolean {
        if (DriveState.welcomeVisible) {
            logEvent(ctx, "7 PM NIGHT THEME BANNER deferred (welcome video)")
            return false
        }
        return showSafetyBanner(
            SafetyBannerKind.EVENING, 0f, "7 PM NIGHT THEME BANNER"
        )
    }

    private fun showSafetyBanner(kind: SafetyBannerKind, hours: Float, logTag: String): Boolean {
        if (!Settings.canDrawOverlays(ctx)) {
            logEvent(ctx, "$logTag blocked: overlay permission missing")
            return false
        }
        logEvent(ctx, logTag)
        if (kind == SafetyBannerKind.REST) playSafetyBeep(ctx, BeepKind.REST)
        handler.post {
            remove()
            lateinit var view: SafetyBannerView
            view = SafetyBannerView(
                ctx,
                kind,
                hours,
                onFinished = { if (current === view) remove() },
                onOpenApp = {
                    openCarxFromOverlay(ctx, "SAFETY BANNER double tap")
                    handler.post { if (current === view) remove() }
                }
            )
            try {
                wm.addView(view, splashOverlayParams())
            } catch (e: Exception) {
                logEvent(ctx, "SAFETY BANNER error: ${e.javaClass.simpleName}")
                return@post
            }
            current = view
            DriveState.citySplashVisible = true
        }
        return true
    }

    /** Each arrival type gets its own palette: district amber, places violet, etc. */
    private enum class SplashStyle {
        CITY, TOWN, DISTRICT, STATE, HOME, AIRPORT, SPOT, OVERSPEED
    }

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
     * arrival uses the same full-screen treatment with the #272757 / #8686AC palette.
     */
    private fun buildSplash(title: String, name: String, sub: String, style: SplashStyle) {
        remove()

        val home = style == SplashStyle.HOME
        val district = style == SplashStyle.DISTRICT
        val stateChange = style == SplashStyle.STATE
        val airport = style == SplashStyle.AIRPORT
        val spot = style == SplashStyle.SPOT
        val overspeed = style == SplashStyle.OVERSPEED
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
            overspeed -> 0xFFFF8A8A.toInt()
            home -> 0xFF8686AC.toInt()
            district -> 0xFFFFC66D.toInt()
            stateChange || airport || spot -> 0xFFC084FC.toInt()
            else -> 0xFF35E0C4.toInt()
        }
        val accentSoft = when {
            overspeed -> 0xFFFFD6D6.toInt()
            home -> 0xFFDDDDEE.toInt()
            district -> 0xFFFFE3AE.toInt()
            stateChange || airport || spot -> 0xFFE9D5FF.toInt()
            else -> 0xFFA8F0E4.toInt()
        }

        val root = FrameLayout(ctx).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                when {
                    overspeed -> intArrayOf(0xF6450505.toInt(), 0xF68B0A0A.toInt(), 0xF63D0000.toInt())
                    home -> intArrayOf(0xF6272757.toInt(), 0xF68686AC.toInt())
                    district -> intArrayOf(0xF60D0B06.toInt(), 0xF61C1408.toInt(), 0xF63A2408.toInt())
                    stateChange || airport || spot ->
                        intArrayOf(0xF60B0716.toInt(), 0xF6180B33.toInt(), 0xF6330A5C.toInt())
                    else -> intArrayOf(0xF6071018.toInt(), 0xF60A2530.toInt(), 0xF6073A31.toInt())
                }
            )
            alpha = 0f
        }

        // Soft halo behind the name (home uses no halo — just the flat gradient).
        val glow = View(ctx).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                gradientType = GradientDrawable.RADIAL_GRADIENT
                when {
                    overspeed -> colors = intArrayOf(0x66FF5252, 0x00FF5252)
                    home -> colors = intArrayOf(0x00000000, 0x00000000)
                    district -> colors = intArrayOf(0x40FFC66D, 0x00FFC66D)
                    stateChange || airport || spot -> colors = intArrayOf(0x40C084FC, 0x00C084FC)
                    else -> colors = intArrayOf(0x4035E0C4, 0x0035E0C4)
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
                overspeed -> 0x80FF8A8A.toInt()
                home -> 0xCC8686AC.toInt()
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
                setTextColor(if (home) 0xFFFFFFFF.toInt() else Color.WHITE)
                typeface = Typeface.create("sans-serif-black", Typeface.NORMAL)
                letterSpacing = 0.05f
                setShadowLayer(22f, 0f, 0f, if (home) 0 else accent)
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
                overspeed -> 0xFFFFE0E0.toInt()
                home -> 0xFFDDDDEE.toInt()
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

// ---------- Keep the service alive: watchdog (Doze-safe one-shot reschedule) ----------
fun scheduleKeepAlive(c: Context, delayMs: Long = 60_000L) {
    if (gentleAutoStartEnabled(c)) return
    try {
        val am = c.getSystemService(AlarmManager::class.java)
        val pi = PendingIntent.getBroadcast(
            c, 42,
            Intent(c, KeepAliveReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val at = System.currentTimeMillis() + delayMs
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        } else {
            am.set(AlarmManager.RTC_WAKEUP, at, pi)
        }
    } catch (_: Exception) { }
}

class KeepAliveReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (gentleAutoStartEnabled(c)) return
        try { c.startTripService(Intent(c, TripService::class.java)) } catch (_: Exception) { }
        // 7 PM dark theme switch / 6 AM restore, even if the dashboard is closed.
        checkEveningTheme(c)
        // Also check display wake in case process was dead during key-on.
        if (isDisplayInteractive(c) && !isDashboardInFront(c)) {
            handleDisplayWake(c, "KEEPALIVE WAKE")
        }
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

        if (autoWakeAfterRestartEnabled(c) && Prefs.sp(c).getBoolean("open_on_boot", true)) {
            launchDashboardAfterWake(c, if (unlocked) "UNLOCKED" else "BOOT")
            if (!Settings.canDrawOverlays(c)) {
                // Background activity starts are blocked without this permission,
                // so leave a tappable notification as a fallback.
                logEvent(c, "AUTO-OPEN blocked: allow display over other apps")
                notifyDashboardReady(c)
            } else {
                // Also post the ready notification as a backup on ROMs that still
                // block background activity starts despite overlay permission.
                notifyDashboardReady(c)
            }
            // The launcher is often still busy at BOOT_COMPLETED, so try again
            // a few times until the dashboard is really in front.
            scheduleStartupRetry(c, 4_000L, 0)
            // Alarm-clock launches bypass Android 10+ background activity limits.
            scheduleDashboardWakeAlarm(c, 1_500L, 0)
            scheduleDashboardWakeAlarm(c, 6_000L, 1)
            scheduleDisplayWakeCheck(c, 10_000L)
        }
    }
}

/**
 * Manifest-registered so a screen wake opens the dashboard even when the GPS
 * service is not running. This never changes the home/launcher app.
 */
class WakeReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val action = i.action ?: return
        if (action != Intent.ACTION_SCREEN_ON && action != Intent.ACTION_USER_PRESENT) return
        if (!autoWakeAfterRestartEnabled(c) ||
            !Prefs.sp(c).getBoolean("open_on_wake", true)
        ) return

        logEvent(c, "WAKE BROADCAST $action")
        val pending = goAsync()
        try {
            handleDisplayWake(c, "SCREEN WAKE", fromWakeBroadcast = true)
        } finally {
            pending.finish()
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
    private var shifaArmed = true

    /** Overspeed fires once per speeding episode, then re-arms once speed is safe. */
    private var overspeedArmed = true

    /** Airports and tourist spots re-arm only after the vehicle leaves them. */
    private val landmarkArmed = LANDMARKS.map { it.id }.toMutableSet()

    private var lastFixElapsed = 0L
    private var lastLat = 0.0
    private var lastLng = 0.0
    private var lastLiveFixAt = 0L
    private var lastProviderWasGps = false
    private var gpsRearmCount = 0
    private var lastGpsRearmAt = 0L
    private var lastSpikeLogAt = 0L
    private var smoothedSpeedKmh = 0f
    private var lastSpeedAt = 0L
    private var lastCacheAt = 0L
    private var cachedIsGps = false
    private val gpsHandler = Handler(Looper.getMainLooper())
    private var gpsWatchdog: Runnable? = null

    private var tripKm = 0.0
    private var tripSeconds = 0.0
    private var tripStartedAt = 0L
    private var lastPersist = 0L
    private var continuousDriveSec = 0.0
    private var nextRestReminderSec = REST_REMINDER_INTERVAL_SEC.toDouble()
    private var stoppedSinceElapsed = 0L

    private val powerReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val a = i.action ?: return
            logEvent(c, a.substringAfterLast('.'))
            if (a == Intent.ACTION_SCREEN_OFF) {
                markDashboardBackground(c)
                Prefs.sp(c).edit().putBoolean(PREF_DISPLAY_WAS_ON, false).apply()
                scheduleDisplayWakeCheck(c, 30_000L)
            } else if (a == Intent.ACTION_SCREEN_ON || a == Intent.ACTION_USER_PRESENT) {
                // Android 8+ blocks most implicit broadcasts to manifest receivers,
                // so this dynamically registered path is the reliable one while the
                // foreground service is alive.
                Prefs.sp(c).edit().putBoolean(PREF_DISPLAY_WAS_ON, true).apply()
                val pending = goAsync()
                try {
                    handleDisplayWake(c, "WAKE", fromWakeBroadcast = true)
                } finally {
                    pending.finish()
                }
            }
        }
    }

    private val locListener = object : LocationListener {
        override fun onLocationChanged(loc: Location) = onLocation(loc)
        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) { }
        override fun onProviderEnabled(provider: String) {
            if (provider == LocationManager.GPS_PROVIDER) {
                logEvent(this@TripService, "GPS provider enabled")
                rearmGps(force = true)
            }
        }
        override fun onProviderDisabled(provider: String) {
            if (provider == LocationManager.GPS_PROVIDER) {
                logEvent(this@TripService, "GPS provider disabled")
            }
        }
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
            if (key == PREF_SPEED_LIMIT_KMH || key == PREF_SPEED_OFFSET_KMH) overspeedArmed = true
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
            clearTripPlaces(this)
        } else {
            tripKm = sp.getLong("trip_m", 0L) / 1000.0
            tripSeconds = sp.getLong("trip_sec", 0L).toDouble()
        }
        tripStartedAt = today
        continuousDriveSec = sp.getFloat(PREF_CONTINUOUS_DRIVE_SEC, 0f).toDouble()
        nextRestReminderSec = sp.getFloat(
            PREF_NEXT_REST_REMINDER_SEC, REST_REMINDER_INTERVAL_SEC.toFloat()
        ).toDouble().coerceAtLeast(continuousDriveSec + 60.0)
        sp.edit()
            .putLong("trip_m", (tripKm * 1000).toLong())
            .putLong("trip_sec", tripSeconds.toLong())
            .putLong("trip_started_at", tripStartedAt)
            .apply()
        DriveState.tripKm = tripKm
        DriveState.tripSeconds = tripSeconds.toLong()
        DriveState.tripStartedAt = tripStartedAt
        DriveState.serviceRunning = true
        checkEveningTheme(this)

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

        // Periodic display-wake safety net (survives missed boot/wake broadcasts
        // and process kills).
        scheduleDisplayWakeCheck(this, 10_000L)

        // Extra safety net for a restart: if the boot broadcast was missed but
        // the unit has just powered on, bring the dashboard to the front once
        // the system is ready.
        if (autoWakeAfterRestartEnabled(this) &&
            Prefs.sp(this).getBoolean("open_on_boot", true) &&
            poweredOnRecently(this) && !isDashboardInFront(this)
        ) {
            Handler(Looper.getMainLooper()).postDelayed({
                launchDashboardAfterWake(this, "SERVICE START")
            }, 3_000L)
            scheduleDashboardWakeAlarm(this, 3_500L, 20)
        }

        // Service start while the display is already awake (boot/wake broadcast
        // missed while the process was dead). A keep-alive alarm firing on ACC-on
        // resume often wakes us before any SCREEN_ON receiver exists.
        if (isDisplayInteractive(this) && !isDashboardInFront(this)) {
            val sp = Prefs.sp(this)
            val wasOn = sp.getBoolean(PREF_DISPLAY_WAS_ON, false)
            val lastWake = sp.getLong(PREF_WAKE_EVENT_AT, 0L)
            val fresh = !wasOn || System.currentTimeMillis() - lastWake > 75_000L
            if (fresh) sp.edit().putBoolean(PREF_DISPLAY_WAS_ON, true).apply()
            handleDisplayWake(this, "SERVICE START WAKE", fromWakeBroadcast = fresh)
        }
    }

    private fun applyMiniDashboard() {
        val sp = Prefs.sp(this)
        val wanted = sp.getBoolean(PREF_MINI_DASHBOARD, false)
        val allowed = Settings.canDrawOverlays(this)
        if (wanted && !allowed) logEvent(this, "MINI waiting for overlay permission")
        mini.setEnabled(wanted && allowed)
    }

    private fun startLocationUpdates(initial: Boolean = true, armWatchdog: Boolean = true) {
        try { lm.removeUpdates(locListener) } catch (_: Exception) { }
        val gpsOn = try { lm.isProviderEnabled(LocationManager.GPS_PROVIDER) } catch (_: Exception) { false }
        val netOn = try { lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER) } catch (_: Exception) { false }
        logEvent(this, "GPS request (gps=${if (gpsOn) "on" else "off"}, net=${if (netOn) "on" else "off"})")
        try {
            // 2 s / 0 m is still fast on first fix without hammering the GPS HAL.
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 2_000L, 0f, locListener)
        } catch (e: SecurityException) {
            logEvent(this, "GPS: permission not granted")
        } catch (e: Exception) {
            logEvent(this, "GPS unavailable: ${e.javaClass.simpleName}")
        }
        try {
            if (netOn) lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 5_000L, 15f, locListener)
        } catch (_: Exception) { }
        if (initial) {
            restoreCachedFix()
            seedLastKnownLocation()
        }
        if (armWatchdog) scheduleGpsFixWatchdog()
    }

    /** Restores our last clean fix instantly on boot/auto-launch (no banners). */
    private fun restoreCachedFix() {
        val cached = DriveState.restoreCachedFix(this) ?: return
        // Do not fire stale district/town/landmark welcomes for a restored place.
        lastCityName = DriveState.currentCity?.name
        lastDistrictName = DriveState.currentDistrict
        lastStateName = DriveState.currentState
        lastPlaceName = DriveState.currentPlace?.name
        townArmed = false
        lastTownName = null
        // Still treat satellite acquisition as pending so the watchdog keeps re-arming.
        lastLiveFixAt = 0L
        lastFixElapsed = 0L
        cachedIsGps = cached.provider == LocationManager.GPS_PROVIDER
        logEvent(this, "GPS cached fix restored (${((System.currentTimeMillis() - cached.time) / 1000L).coerceAtLeast(0L)}s old)")
    }

    /** Re-registers GPS gently when no live satellite fix has arrived (cold ACC-on). */
    private fun rearmGps(force: Boolean = false) {
        if (gentleAutoStartEnabled(this)) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastGpsRearmAt < 12_000L) return
        if (!force && lastLiveFixAt > 0L && now - lastLiveFixAt < 25_000L) return
        lastGpsRearmAt = now
        gpsRearmCount++
        logEvent(this, "GPS re-arm #$gpsRearmCount")
        startLocationUpdates(initial = false, armWatchdog = false)
    }

    private fun scheduleGpsFixWatchdog() {
        gpsWatchdog?.let { gpsHandler.removeCallbacks(it) }
        val task = object : Runnable {
            override fun run() {
                val noLive = lastLiveFixAt <= 0L
                val elapsed = SystemClock.elapsedRealtime() - lastLiveFixAt
                if (noLive || elapsed > 25_000L) {
                    rearmGps()
                }
                gpsHandler.postDelayed(this, if (lastLiveFixAt <= 0L) 12_000L else 20_000L)
            }
        }
        gpsWatchdog = task
        gpsHandler.postDelayed(task, if (lastLiveFixAt <= 0L) 10_000L else 20_000L)
    }

    /** Seeds a fresh Android last-known fix so a restored process locks fast. */
    private fun seedLastKnownLocation() {
        val now = System.currentTimeMillis()
        val best = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            .mapNotNull { p -> try { lm.getLastKnownLocation(p) } catch (_: Exception) { null } }
            .filter {
                it.time > 0L && now - it.time < 10 * 60_000L &&
                    it.latitude.isFinite() && it.longitude.isFinite() &&
                    it.latitude in -90.0..90.0 && it.longitude in -180.0..180.0
            }
            .maxByOrNull { it.time }
        if (best != null && best.time > DriveState.lastFixAt) {
            onLocation(best, fromSeed = true)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.getBooleanExtra("boot_greeting", false) == true) {
            bootGreeting = true
            firstFix = true
        }
        if (intent?.getBooleanExtra("reset_trip", false) == true) {
            DriveState.resetTrip()
            clearTripPlaces(this)
            overspeedArmed = true
            resetContinuousDrive()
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

    private fun onLocation(loc: Location, fromSeed: Boolean = false) {
        val sp = Prefs.sp(this)
        val nowElapsed = SystemClock.elapsedRealtime()
        val isGps = loc.provider == LocationManager.GPS_PROVIDER
        val accOk = !loc.hasAccuracy() || loc.accuracy <= 80f

        if (!fromSeed) {
            lastLiveFixAt = nowElapsed
            // A coarse network fix must never replace a fresh GPS fix.
            if (!isGps && lastProviderWasGps && nowElapsed - lastFixElapsed < 4_000L) return
        }

        // Replace trip data at 12:00 AM local time, even if the service never stopped.
        val nowWall = System.currentTimeMillis()
        val today = startOfLocalDay(nowWall)
        if (tripStartedAt > 0L && isDifferentLocalDay(tripStartedAt, nowWall)) {
            logEvent(this, "TRIP reset (new day)")
            tripKm = 0.0
            tripSeconds = 0.0
            tripStartedAt = today
            clearTripPlaces(this)
            overspeedArmed = true
            resetContinuousDrive()
            persistTrip()
        }

        val dt = if (lastFixElapsed > 0) (nowElapsed - lastFixElapsed) / 1000.0 else 0.0
        val distance = if (lastFixElapsed > 0) {
            distanceMeters(lastLat, lastLng, loc.latitude, loc.longitude)
        } else 0.0
        val reportedMps = if (loc.hasSpeed()) loc.speed else null
        val derivedMps = if (dt >= 0.8 && distance >= 2.0) (distance / dt).toFloat() else null

        // Reject impossible single-fix jumps (GPS spikes / teleports) that used to
        // trigger 300+ km/h overspeed alerts while driving at 20 km/h.
        val spike = !fromSeed && (
            (reportedMps != null && reportedMps > MAX_PLAUSIBLE_MPS) ||
                (derivedMps != null && derivedMps > MAX_PLAUSIBLE_MPS) ||
                !accOk
            )
        if (spike) {
            if (nowElapsed - lastSpikeLogAt > 5_000L) {
                lastSpikeLogAt = nowElapsed
                logEvent(
                    this,
                    "GPS spike ignored (rep=${reportedMps?.let { (it * 3.6f).roundToInt() } ?: -1} km/h, " +
                        "jump=${derivedMps?.let { (it * 3.6f).roundToInt() } ?: -1} km/h, " +
                        "acc=${loc.accuracy.roundToInt()}m)"
                )
            }
            DriveState.hasFix = true
            DriveState.lastFixAt = System.currentTimeMillis()
            return
        }

        val rawMps = when {
            fromSeed -> null
            isGps && reportedMps != null -> reportedMps
            derivedMps != null -> derivedMps
            reportedMps != null -> reportedMps
            else -> 0f
        }
        var candidateKmh = ((rawMps ?: 0f) * 3.6f).coerceIn(0f, MAX_PLAUSIBLE_KMH)
        // A car cannot gain 50+ km/h between two fixes: clamp sudden jumps.
        val maxRise = if (dt > 0) (18f + (dt * 30f).toFloat()).coerceAtMost(60f) else 25f
        if (!fromSeed && lastSpeedAt > 0L && nowElapsed - lastSpeedAt < 12_000L &&
            candidateKmh > smoothedSpeedKmh + maxRise && smoothedSpeedKmh > 0f
        ) {
            if (nowElapsed - lastSpikeLogAt > 5_000L) {
                lastSpikeLogAt = nowElapsed
                logEvent(this, "GPS speed spike clamped (${candidateKmh.roundToInt()} km/h)")
            }
            candidateKmh = smoothedSpeedKmh + maxRise
        }
        // If fixes stop arriving, let the speed fall back to zero instead of freezing.
        if (!fromSeed && lastSpeedAt > 0L && nowElapsed - lastSpeedAt > 6_000L) {
            smoothedSpeedKmh = 0f
        }
        val smooth = if (candidateKmh >= smoothedSpeedKmh) 0.45f else 0.6f
        smoothedSpeedKmh += (candidateKmh - smoothedSpeedKmh) * smooth
        if (smoothedSpeedKmh < 0.5f) smoothedSpeedKmh = 0f
        if (!fromSeed) lastSpeedAt = nowElapsed

        val movingNow = !fromSeed && smoothedSpeedKmh > 4f
        if (!fromSeed && lastFixElapsed > 0 && dt in 0.5..60.0 && movingNow &&
            distance > 0.0 && distance <= MAX_PLAUSIBLE_MPS * dt
        ) {
            if (tripStartedAt == 0L) tripStartedAt = today
            tripKm += distance / 1000.0
            tripSeconds += dt
        }
        // Continuous driving timer (only accumulates while actually moving;
        // a 5-minute stop resets it so a break clears the reminder).
        if (!fromSeed) {
            if (movingNow && dt in 0.5..60.0) {
                stoppedSinceElapsed = 0L
                continuousDriveSec += dt
                if (continuousDriveSec >= nextRestReminderSec) {
                    nextRestReminderSec = continuousDriveSec + REST_REMINDER_INTERVAL_SEC
                    val hours = (continuousDriveSec / 3600.0).toFloat()
                    logEvent(this, "REST REMINDER (${hours.roundToInt()}h continuous driving)")
                    banner.showRestReminder(hours)
                }
            } else if (!movingNow) {
                if (stoppedSinceElapsed == 0L) {
                    stoppedSinceElapsed = nowElapsed
                } else if (nowElapsed - stoppedSinceElapsed > PARKED_RESET_MS) {
                    continuousDriveSec = 0.0
                    nextRestReminderSec = REST_REMINDER_INTERVAL_SEC.toDouble()
                    stoppedSinceElapsed = 0L
                    logEvent(this, "REST TIMER reset (parked 5 min)")
                }
            }
        }
        // Compass heading comes from GPS movement direction. Prefer the location's
        // own bearing when moving; otherwise compute it from the last two fixes.
        // Keep the previous bearing while stopped so the compass doesn't jump to 0.
        val computedBearing = if (lastFixElapsed > 0 && distance >= 3.0) {
            bearingDegrees(lastLat, lastLng, loc.latitude, loc.longitude).toFloat()
        } else null
        if (!fromSeed) {
            lastFixElapsed = nowElapsed
            lastLat = loc.latitude
            lastLng = loc.longitude
            lastProviderWasGps = isGps
            // Calibration applies to both the displayed gauge and the overspeed alert.
            DriveState.speedKmh = (smoothedSpeedKmh + savedSpeedOffsetKmh(this)).coerceAtLeast(0f)
        }

        // Overspeed: one red full-screen SLOW DOWN alert per speeding episode,
        // using the limit chosen in Settings. It re-arms 5 km/h below that limit
        // so one long stretch above it cannot replace every other banner.
        if (!fromSeed) {
            val limitKmh = savedSpeedLimitKmh(this)
            val clearKmh = overspeedClearKmh(limitKmh)
            if (DriveState.speedKmh >= limitKmh && overspeedArmed && !DriveState.welcomeVisible) {
                overspeedArmed = false
                banner.showOverspeed(DriveState.speedKmh, limitKmh)
            } else if (DriveState.speedKmh <= clearKmh) {
                overspeedArmed = true
            }
        }

        DriveState.altitudeM = if (loc.hasAltitude()) loc.altitude else 0.0
        DriveState.lat = loc.latitude
        DriveState.lng = loc.longitude
        DriveState.accuracyM = if (loc.hasAccuracy()) loc.accuracy else 0f
        val gpsBearing = when {
            loc.hasBearing() && movingNow -> ((loc.bearing % 360f) + 360f) % 360f
            computedBearing != null && movingNow -> computedBearing
            else -> null
        }
        if (gpsBearing != null) {
            DriveState.bearingDeg = ((gpsBearing % 360f) + 360f) % 360f
        }
        DriveState.hasFix = true
        DriveState.lastFixAt = if (fromSeed) loc.time else System.currentTimeMillis()
        DriveState.tripKm = tripKm
        DriveState.tripSeconds = tripSeconds.toLong()
        DriveState.tripStartedAt = tripStartedAt
        DriveState.moving = movingNow

        if (!fromSeed && nowElapsed - lastCacheAt >= 3_000L &&
            (isGps || !cachedIsGps)
        ) {
            lastCacheAt = nowElapsed
            cachedIsGps = isGps
            CachedFix.save(this, loc)
        }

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
            recordTripPlace(this, city.name)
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
            recordTripPlace(this, place.name)
        }

        // ---- home / second-home (Shifa) detection ----
        val homeDistance = distanceMeters(loc.latitude, loc.longitude, HOME_LAT, HOME_LNG)
        val shifaDistance = distanceMeters(loc.latitude, loc.longitude, SHIFA_LAT, SHIFA_LNG)
        DriveState.homeDistanceM = homeDistance
        if (firstFix) {
            homeArmed = homeDistance > HOME_RADIUS_M
            shifaArmed = shifaDistance > SHIFA_RADIUS_M
        } else {
            if (homeArmed && homeDistance <= HOME_RADIUS_M) {
                homeArmed = false
                logEvent(this, "ARRIVED HOME")
                banner.showHome()
            } else if (!homeArmed && homeDistance > HOME_RADIUS_M * 2.5) {
                homeArmed = true
            }

            if (shifaArmed && shifaDistance <= SHIFA_RADIUS_M) {
                shifaArmed = false
                logEvent(this, "ARRIVED SHIFA")
                banner.showShifa()
            } else if (!shifaArmed && shifaDistance > SHIFA_RADIUS_M * 2.5) {
                shifaArmed = true
            }
        }

        firstFix = false
    }

    private fun resetContinuousDrive() {
        continuousDriveSec = 0.0
        nextRestReminderSec = REST_REMINDER_INTERVAL_SEC.toDouble()
        stoppedSinceElapsed = 0L
    }

    private fun persistTrip() {
        lastPersist = SystemClock.elapsedRealtime()
        Prefs.sp(this).edit()
            .putLong("trip_m", (tripKm * 1000).toLong())
            .putLong("trip_sec", tripSeconds.toLong())
            .putLong("trip_started_at", tripStartedAt)
            .putFloat(PREF_CONTINUOUS_DRIVE_SEC, continuousDriveSec.toFloat())
            .putFloat(PREF_NEXT_REST_REMINDER_SEC, nextRestReminderSec.toFloat())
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
        gpsWatchdog?.let { gpsHandler.removeCallbacks(it) }
        gpsWatchdog = null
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
        if (!isDashboardInFront(this)) {
            launchDashboardAfterWake(this, "VIDEO done")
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
