package com.example.carxx

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.view.KeyEvent
import java.util.concurrent.CopyOnWriteArrayList

/** Snapshot of whatever music app is currently active on the head unit. */
data class NowPlaying(
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val appName: String = "",
    val playing: Boolean = false,
    val canPlay: Boolean = false,
    val canPause: Boolean = false,
    val canSkipNext: Boolean = false,
    val canSkipPrev: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val artwork: Bitmap? = null,
    val hasSession: Boolean = false,
    val needsAccess: Boolean = false
) {
    val hasTrack: Boolean get() = title.isNotBlank() || artist.isNotBlank()
}

/**
 * Notification listener belonging to carx. Android requires an enabled
 * NotificationListenerService component before an app may read active media
 * sessions on Android 11+, so this is both the access token and a push source
 * for track/playback changes.
 */
class CarxMediaListener : NotificationListenerService() {

    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
        CarxMedia.onChanged()
    }

    override fun onListenerDisconnected() {
        instance = null
        super.onListenerDisconnected()
        CarxMedia.onChanged()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        super.onNotificationPosted(sbn)
        if (sbn != null && isMediaNotification(sbn.notification)) CarxMedia.onChanged()
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        super.onNotificationRemoved(sbn)
        if (sbn != null && isMediaNotification(sbn.notification)) CarxMedia.onChanged()
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    fun mediaNotifications(): List<StatusBarNotification> =
        try {
            activeNotifications.orEmpty().filter { isMediaNotification(it.notification) }
        } catch (_: Exception) {
            emptyList()
        }

    companion object {
        const val EXTRA_MEDIA_TITLE = "android.media.metadata.TITLE"
        const val EXTRA_MEDIA_ARTIST = "android.media.metadata.ARTIST"
        const val EXTRA_MEDIA_ALBUM = "android.media.metadata.ALBUM"

        var instance: CarxMediaListener? = null

        fun isMediaNotification(n: Notification?): Boolean {
            if (n == null) return false
            val extras = n.extras ?: return false
            return n.category == Notification.CATEGORY_TRANSPORT ||
                extras.containsKey(Notification.EXTRA_MEDIA_SESSION) ||
                !extras.getString(EXTRA_MEDIA_TITLE).isNullOrBlank() ||
                !extras.getString(EXTRA_MEDIA_ARTIST).isNullOrBlank()
        }
    }
}

/** Reads active MediaSessions/media notifications and sends transport controls. */
object CarxMedia {

    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private var boundController: MediaController? = null
    private var cachedSnapshot: NowPlaying? = null
    private var cachedSnapshotAt = 0L
    private val controllerCallback = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) = onChanged()
        override fun onPlaybackStateChanged(state: PlaybackState?) = onChanged()
        override fun onSessionDestroyed() = onChanged()
    }

    fun addListener(listener: () -> Unit) {
        if (listener !in listeners) listeners.add(listener)
    }

    fun removeListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    // MediaController does not expose its Context; we track the last one we bound.
    private var lastContext: Context? = null

    /** Called when an activity resumes so listener callbacks can reach the UI. */
    fun refreshIfNeeded(c: Context) {
        lastContext = c.applicationContext
        onChanged()
    }

    /** Called from the notification listener or from a controller callback. */
    fun onChanged() {
        main.post {
            cachedSnapshotAt = 0L
            listeners.forEach { runCatching { it() } }
        }
    }

    fun listenerComponent(c: Context): ComponentName =
        ComponentName(c, CarxMediaListener::class.java)

    fun isAccessEnabled(c: Context): Boolean {
        val enabled = runCatching {
            Settings.Secure.getString(c.contentResolver, "enabled_notification_listeners")
        }.getOrNull() ?: return false
        val component = listenerComponent(c).flattenToString()
        return enabled.split(':').any {
            it.equals(component, ignoreCase = true) ||
                it.startsWith("${c.packageName}/", ignoreCase = true)
        }
    }

    fun openAccessSettings(c: Context) {
        runCatching {
            c.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
        }
    }

    private fun activeControllers(c: Context): List<MediaController> {
        val msm = c.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
            ?: return emptyList()
        val listener = listenerComponent(c).takeIf { isAccessEnabled(c) }
        return runCatching { msm.getActiveSessions(listener) }.getOrDefault(emptyList())
    }

    private fun preferredController(c: Context): MediaController? {
        val sessions = activeControllers(c)
        if (sessions.isEmpty()) return null
        return sessions.maxWithOrNull(
            compareBy<MediaController> { score(it) }
                .thenBy { it.playbackState?.lastPositionUpdateTime ?: 0L }
        )
    }

    private fun score(controller: MediaController): Int = when (controller.playbackState?.state) {
        PlaybackState.STATE_PLAYING -> 4
        PlaybackState.STATE_BUFFERING -> 3
        PlaybackState.STATE_PAUSED -> 2
        PlaybackState.STATE_NONE, null -> if (controller.metadata != null) 1 else 0
        else -> 0
    }

    /** Current song, artist, artwork, position and transport capabilities. */
    fun snapshot(c: Context): NowPlaying {
        lastContext = c.applicationContext
        val now = System.currentTimeMillis()
        // The dashboard polls every 500 ms; limit IPC with MediaSessionService
        // to ~1 query per second so weak head-unit ROMs stay stable.
        val cached = cachedSnapshot
        if (cached != null && now - cachedSnapshotAt < 1_000L) return cached
        cachedSnapshotAt = now

        val controller = preferredController(c)
        if (controller != null && controller !== boundController) {
            runCatching { boundController?.unregisterCallback(controllerCallback) }
            boundController = controller
            runCatching { controller.registerCallback(controllerCallback) }
        } else if (controller == null && boundController != null) {
            runCatching { boundController?.unregisterCallback(controllerCallback) }
            boundController = null
        }
        val state = controller?.playbackState
        val meta = controller?.metadata
        var title = meta?.getString(MediaMetadata.METADATA_KEY_TITLE) ?: ""
        var artist = meta?.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: ""
        var album = meta?.getString(MediaMetadata.METADATA_KEY_ALBUM) ?: ""
        var artwork: Bitmap? = runCatching {
            meta?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
                ?: meta?.getBitmap(MediaMetadata.METADATA_KEY_ART)
        }.getOrNull()
        var position = state?.position ?: 0L
        var duration = meta?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
        var appName = controller?.packageName?.packageLabel(c) ?: ""
        var playing = isPlaying(state)
        var canPlay = hasAction(state, PlaybackState.ACTION_PLAY) ||
            hasAction(state, PlaybackState.ACTION_PLAY_PAUSE)
        var canPause = hasAction(state, PlaybackState.ACTION_PAUSE) ||
            hasAction(state, PlaybackState.ACTION_PLAY_PAUSE)
        var canNext = hasAction(state, PlaybackState.ACTION_SKIP_TO_NEXT)
        var canPrev = hasAction(state, PlaybackState.ACTION_SKIP_TO_PREVIOUS)
        val hasSession = controller != null
        val needsAccess = !isAccessEnabled(c)

        // Some head-unit players publish a media notification instead of (or in
        // addition to) a browsable MediaSession. Use its metadata as a fallback.
        if (title.isBlank() && artist.isBlank()) {
            for (sbn in CarxMediaListener.instance?.mediaNotifications().orEmpty()) {
                val ne = sbn.notification.extras ?: continue
                title = ne.getString(CarxMediaListener.EXTRA_MEDIA_TITLE)
                    ?: ne.getString(Notification.EXTRA_TITLE) ?: ""
                artist = ne.getString(CarxMediaListener.EXTRA_MEDIA_ARTIST)
                    ?: ne.getString(Notification.EXTRA_TEXT) ?: ""
                album = ne.getString(CarxMediaListener.EXTRA_MEDIA_ALBUM) ?: ""
                if (artwork == null) {
                    artwork = runCatching { ne.getParcelable<Bitmap>(Notification.EXTRA_LARGE_ICON) }
                        .getOrNull()
                }
                if (appName.isBlank()) appName = sbn.packageName.packageLabel(c)
                if (title.isNotBlank() || artist.isNotBlank()) break
            }
        }

        // Advance the displayed position between state updates when playing.
        if (playing && state != null && state.position >= 0 && duration > 0) {
            val elapsed = System.currentTimeMillis() - state.lastPositionUpdateTime
            if (elapsed in 0..duration) position = (state.position + elapsed).coerceAtMost(duration)
        }

        return NowPlaying(
            title = title,
            artist = artist,
            album = album,
            appName = appName,
            playing = playing,
            canPlay = canPlay,
            canPause = canPause,
            canSkipNext = canNext,
            canSkipPrev = canPrev,
            positionMs = position.coerceAtLeast(0L),
            durationMs = duration.coerceAtLeast(0L),
            artwork = artwork,
            hasSession = hasSession,
            needsAccess = needsAccess
        ).also { cachedSnapshot = it }
    }

    fun playPause(c: Context) {
        val controller = preferredController(c)
        val state = controller?.playbackState
        if (controller != null && state != null &&
            (hasAction(state, PlaybackState.ACTION_PLAY_PAUSE) ||
                hasAction(state, PlaybackState.ACTION_PLAY) ||
                hasAction(state, PlaybackState.ACTION_PAUSE))
        ) {
            if (isPlaying(state)) controller.transportControls.pause()
            else controller.transportControls.play()
        } else {
            dispatchKey(c, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
        }
        logEvent(c, "MEDIA play/pause")
    }

    fun skipNext(c: Context) {
        val controller = preferredController(c)
        val state = controller?.playbackState
        if (controller != null && hasAction(state, PlaybackState.ACTION_SKIP_TO_NEXT)) {
            controller.transportControls.skipToNext()
        } else {
            dispatchKey(c, KeyEvent.KEYCODE_MEDIA_NEXT)
        }
        logEvent(c, "MEDIA next")
    }

    fun skipPrevious(c: Context) {
        val controller = preferredController(c)
        val state = controller?.playbackState
        if (controller != null && hasAction(state, PlaybackState.ACTION_SKIP_TO_PREVIOUS)) {
            controller.transportControls.skipToPrevious()
        } else {
            dispatchKey(c, KeyEvent.KEYCODE_MEDIA_PREVIOUS)
        }
        logEvent(c, "MEDIA previous")
    }

    private fun isPlaying(state: PlaybackState?): Boolean = when (state?.state) {
        PlaybackState.STATE_PLAYING, PlaybackState.STATE_BUFFERING,
        PlaybackState.STATE_FAST_FORWARDING, PlaybackState.STATE_REWINDING -> true
        else -> false
    }

    private fun hasAction(state: PlaybackState?, action: Long): Boolean =
        state != null && (state.actions and action) != 0L

    private fun dispatchKey(c: Context, code: Int) {
        runCatching {
            val am = c.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            val now = System.currentTimeMillis()
            am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0))
            am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0))
        }
    }

    private fun String?.packageLabel(c: Context): String {
        if (this.isNullOrBlank()) return ""
        return runCatching {
            val pm = c.packageManager
            val app = pm.getApplicationInfo(this, 0)
            pm.getApplicationLabel(app).toString()
        }.getOrDefault(this ?: "")
    }
}
