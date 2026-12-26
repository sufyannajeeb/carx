package com.example.carxx

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Locale

data class MediaPalette(
    val cardTop: Int,
    val cardBottom: Int,
    val stroke: Int,
    val accent: Int,
    val accent2: Int,
    val text: Int,
    val muted: Int
)

/**
 * Compact now-playing bar for the dashboard: album art, song/artist, progress
 * and previous / play-pause / next transport buttons for any active head-unit
 * music app (MediaSession + media notifications + media-key fallback).
 */
class NowPlayingCard(
    context: Context,
    palette: MediaPalette,
    private val onOpenAccess: () -> Unit
) : LinearLayout(context) {

    private val accent = palette.accent
    private val accent2 = palette.accent2
    private val text = palette.text
    private val muted = palette.muted
    private val labelFont = Typeface.create("sans-serif-medium", Typeface.NORMAL)

    private fun dp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics)

    private fun dp(value: Int): Float = dp(value.toFloat())

    private fun px(value: Float): Int = dp(value).toInt()

    private fun px(value: Int): Int = dp(value).toInt()

    private val artBox = FrameLayout(context)
    private val artImage = ImageView(context)
    private val kicker = TextView(context)
    private val titleView = TextView(context)
    private val artistView = TextView(context)
    private val progressTrack = View(context)
    private val progressFill = View(context)
    private val playButton: FrameLayout
    private val accessButton: TextView
    private var isPlaying = false
    private var lastArtwork: Bitmap? = null

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(px(12), px(9), px(10), px(9))
        background = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(palette.cardTop, palette.cardBottom)
        ).apply {
            cornerRadius = dp(16)
            setStroke(px(1), palette.stroke)
        }

        // ---- Album art / music-note placeholder ----
        artBox.apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(mix(accent, Color.BLACK, 0.72f), mix(accent2, Color.BLACK, 0.78f))
            ).apply {
                cornerRadius = dp(11)
                setStroke(px(1), mix(accent, Color.WHITE, 0.2f))
            }
            addView(artImage, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(MediaGlyph(context, "music_note", Color.WHITE),
                FrameLayout.LayoutParams(px(24), px(24), Gravity.CENTER))
        }
        addView(artBox, LinearLayout.LayoutParams(px(48), px(48)))

        // ---- Track info + progress ----
        val info = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

        kicker.apply {
            text = "NOW PLAYING"
            setTextColor(accent)
            textSize = 9.5f
            letterSpacing = 0.16f
            typeface = labelFont
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, 0, 0, px(1))
        }
        info.addView(kicker, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        titleView.apply {
            text = "No music playing"
            setTextColor(this@NowPlayingCard.text)
            textSize = 14f
            typeface = Typeface.create("sans-serif-bold", Typeface.NORMAL)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.MARQUEE
            isSingleLine = true
            setMarqueeRepeatLimit(2)
            isSelected = true
            setPadding(0, 0, 0, px(1))
        }
        info.addView(titleView, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        artistView.apply {
            text = "Play music to control it here"
            setTextColor(muted)
            textSize = 11.5f
            typeface = labelFont
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        info.addView(artistView, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        progressTrack.apply {
            background = GradientDrawable().apply {
                cornerRadius = dp(2)
                setColor(mix(palette.stroke, Color.WHITE, 0.08f))
            }
        }
        progressFill.apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(accent, accent2)
            ).apply { cornerRadius = dp(2) }
            scaleX = 0f
        }
        val progress = FrameLayout(context).apply {
            addView(progressTrack, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(progressFill, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
        info.addView(progress, LinearLayout.LayoutParams(MATCH_PARENT, px(3)).apply {
            topMargin = px(5)
        })

        addView(info, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
            marginStart = px(12)
            marginEnd = px(10)
        })

        // ---- Access setup button (shown only when notification access is off) ----
        accessButton = TextView(context).apply {
            text = "MEDIA ACCESS"
            setTextColor(accent)
            textSize = 9.5f
            letterSpacing = 0.08f
            typeface = labelFont
            gravity = Gravity.CENTER
            setPadding(px(8), px(7), px(8), px(7))
            background = GradientDrawable().apply {
                cornerRadius = dp(999)
                setColor(mix(accent, Color.BLACK, 0.82f))
                setStroke(px(1), mix(accent, Color.WHITE, 0.18f))
            }
            isClickable = true
            setOnClickListener { onOpenAccess() }
            visibility = GONE
        }
        addView(accessButton, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
            marginEnd = px(8)
        })

        // ---- Transport controls ----
        val controls = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        controls.addView(controlButton("skip_previous") { CarxMedia.skipPrevious(context) })
        playButton = controlButton("play") { CarxMedia.playPause(context) }.apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(accent)
            }
        }
        controls.addView(playButton, LinearLayout.LayoutParams(px(40), px(40)).apply {
            marginStart = px(6)
            marginEnd = px(6)
        })
        controls.addView(controlButton("skip_next") { CarxMedia.skipNext(context) })
        addView(controls, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
    }

    private fun controlButton(icon: String, onClick: () -> Unit): FrameLayout =
        FrameLayout(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(mix(accent, Color.BLACK, 0.78f))
                setStroke(px(1), mix(accent, Color.WHITE, 0.18f))
            }
            addView(MediaGlyph(context, icon, text),
                FrameLayout.LayoutParams(px(20), px(20), Gravity.CENTER))
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }

    private fun mix(a: Int, b: Int, weight: Float): Int {
        fun channel(shift: Int): Int {
            val av = (a shr shift) and 0xFF
            val bv = (b shr shift) and 0xFF
            return (av * (1f - weight) + bv * weight).toInt().coerceIn(0, 255)
        }
        return (channel(24) shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
    }

    private fun TextView.setTextIfChanged(value: String) {
        if (text?.toString() != value) text = value
    }

    fun update(now: NowPlaying) {
        val hasTrack = now.hasTrack
        titleView.setTextIfChanged(
            if (hasTrack) now.title else if (now.needsAccess) "Media control ready to set up" else "No music playing"
        )
        artistView.setTextIfChanged(when {
            hasTrack -> listOf(now.artist, now.album, now.appName)
                .filter { it.isNotBlank() && !it.equals(now.artist, ignoreCase = true) }
                .joinToString(" • ").let { joined ->
                    if (now.artist.isNotBlank() && joined.isNotBlank()) "${now.artist} • $joined"
                    else now.artist.ifBlank { joined.ifBlank { now.appName } }
                }
            now.needsAccess -> "Enable notification access to show song titles"
            else -> "Play music to control it here"
        })
        kicker.setTextIfChanged(when {
            now.playing -> "NOW PLAYING${if (now.appName.isNotBlank()) " • ${now.appName.uppercase(Locale.US)}" else ""}"
            hasTrack -> "PAUSED${if (now.appName.isNotBlank()) " • ${now.appName.uppercase(Locale.US)}" else ""}"
            else -> "MUSIC CONTROLS"
        })

        if (now.artwork !== lastArtwork) {
            lastArtwork = now.artwork
            if (now.artwork != null) {
                artImage.setImageBitmap(now.artwork)
                artImage.visibility = VISIBLE
            } else {
                artImage.setImageBitmap(null)
                artImage.visibility = GONE
            }
        }

        accessButton.visibility = if (now.needsAccess) VISIBLE else GONE
        progressFill.scaleX = if (now.durationMs > 0) {
            (now.positionMs.toFloat() / now.durationMs.toFloat()).coerceIn(0f, 1f)
        } else 0f

        if (now.playing != isPlaying) {
            isPlaying = now.playing
            playButton.removeAllViews()
            playButton.addView(MediaGlyph(context, if (now.playing) "pause" else "play", Color.BLACK),
                FrameLayout.LayoutParams(px(20), px(20), Gravity.CENTER))
        }
    }

    /** Crisp offline vector glyphs for the transport buttons and album placeholder. */
    private class MediaGlyph(
        context: Context,
        private val icon: String,
        private val color: Int
    ) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            style = Paint.Style.FILL
        }

        override fun onDraw(c: Canvas) {
            val s = minOf(width, height) / 24f
            c.save()
            c.scale(s, s)
            when (icon) {
                "play" -> {
                    paint.style = Paint.Style.FILL
                    c.drawPath(Path().apply {
                        moveTo(7f, 4f)
                        lineTo(20f, 12f)
                        lineTo(7f, 20f)
                        close()
                    }, paint)
                }
                "pause" -> {
                    paint.style = Paint.Style.FILL
                    c.drawRoundRect(6f, 4.5f, 10.5f, 19.5f, 1.5f, 1.5f, paint)
                    c.drawRoundRect(13.5f, 4.5f, 18f, 19.5f, 1.5f, 1.5f, paint)
                }
                "skip_next", "skip_previous" -> {
                    val flip = icon == "skip_previous"
                    c.save()
                    if (flip) {
                        c.translate(24f, 0f)
                        c.scale(-1f, 1f)
                    }
                    paint.style = Paint.Style.FILL
                    c.drawPath(Path().apply {
                        moveTo(4f, 5f)
                        lineTo(13f, 12f)
                        lineTo(4f, 19f)
                        close()
                    }, paint)
                    c.drawPath(Path().apply {
                        moveTo(12f, 5f)
                        lineTo(21f, 12f)
                        lineTo(12f, 19f)
                        close()
                    }, paint)
                    c.restore()
                }
                "music_note" -> {
                    paint.style = Paint.Style.FILL
                    c.drawPath(Path().apply {
                        moveTo(10f, 17f)
                        lineTo(10f, 6f)
                        lineTo(19f, 4f)
                        lineTo(19f, 15f)
                        lineTo(17f, 15f)
                        lineTo(17f, 7.6f)
                        lineTo(12f, 8.6f)
                        lineTo(12f, 17f)
                        close()
                    }, paint)
                    c.drawCircle(8f, 17.5f, 2.8f, paint)
                    c.drawCircle(17f, 15.5f, 2.8f, paint)
                }
            }
            c.restore()
        }
    }
}
