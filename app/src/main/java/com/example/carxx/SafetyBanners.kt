package com.example.carxx

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/** Which short offline chime to play alongside a safety banner. */
enum class BeepKind { OVERSPEED, REST }

/**
 * Plays a short two- or three-tone chime through the alarm stream so it is
 * audible even in a car head unit with media volume low. No audio file needed.
 */
fun playSafetyBeep(c: Context, kind: BeepKind) {
    Thread {
        try {
            val generator = ToneGenerator(
                AudioManager.STREAM_ALARM,
                if (kind == BeepKind.OVERSPEED) 75 else 58
            )
            try {
                if (kind == BeepKind.OVERSPEED) {
                    generator.startTone(ToneGenerator.TONE_PROP_BEEP, 110)
                    Thread.sleep(170)
                    generator.startTone(ToneGenerator.TONE_PROP_BEEP, 110)
                } else {
                    generator.startTone(ToneGenerator.TONE_PROP_BEEP, 90)
                    Thread.sleep(140)
                    generator.startTone(ToneGenerator.TONE_PROP_BEEP2, 110)
                    Thread.sleep(160)
                    generator.startTone(ToneGenerator.TONE_PROP_BEEP, 150)
                }
            } finally {
                generator.release()
            }
        } catch (_: Exception) {
        }
    }.start()
}

enum class SafetyBannerKind { REST, EVENING }

/**
 * Full-screen driver-care banner: continuous-driving rest reminder and the
 * 7 PM night-theme greeting. Drawn with vector Canvas artwork (coffee cup /
 * crescent moon, orbital rings, sparkles) and glass chips so it stays sharp on
 * any head-unit resolution.
 */
class SafetyBannerView(
    context: Context,
    private val kind: SafetyBannerKind,
    private val drivenHours: Float = 2f,
    private val onFinished: () -> Unit = {},
    private val onOpenApp: () -> Unit = {}
) : FrameLayout(context) {

    private val handler = Handler(Looper.getMainLooper())
    private var ambientAnim: ObjectAnimator? = null
    private val rest = kind == SafetyBannerKind.REST

    private val accent = if (rest) 0xFFFFC66D.toInt() else 0xFFA5B4FC.toInt()
    private val accent2 = if (rest) 0xFF4FD1C5.toInt() else 0xFF7DD3FC.toInt()
    private val accentSoft = if (rest) 0xFFFFE9C2.toInt() else 0xFFDCE6FF.toInt()

    private fun dp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics)

    private fun dp(value: Int): Float = dp(value.toFloat())

    init {
        attachDoubleTap(this) { onOpenApp() }
        background = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            if (rest) {
                intArrayOf(0xFF0A1020.toInt(), 0xFF12283A.toInt(), 0xFF071320.toInt())
            } else {
                intArrayOf(0xFF040711.toInt(), 0xFF101A38.toInt(), 0xFF060A18.toInt())
            }
        )
        alpha = 0f

        // Ambient orbital rings / star field behind the content.
        val art = object : View(context) {
            private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                color = accent
                alpha = 0x38
                strokeWidth = 1.5f * resources.displayMetrics.density
            }
            private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                color = accent2
                alpha = 0x55
            }
            private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)

            override fun onDraw(c: Canvas) {
                val cx = width / 2f
                val cy = height / 2f
                val maxR = minOf(width, height) * 0.47f
                glowPaint.shader = RadialGradient(
                    cx, cy, maxR,
                    if (rest) 0x44FFC66D.toInt() else 0x44A5B4FC.toInt(),
                    0x00000000.toInt(),
                    Shader.TileMode.CLAMP
                )
                c.drawCircle(cx, cy, maxR, glowPaint)

                ringPaint.color = accent
                ringPaint.alpha = 0x36
                c.drawCircle(cx, cy, maxR * 0.78f, ringPaint)
                ringPaint.color = accent2
                ringPaint.alpha = 0x24
                c.drawCircle(cx, cy, maxR * 0.94f, ringPaint)

                val count = if (rest) 16 else 26
                for (i in 0 until count) {
                    val theta = (i * (360f / count)) * Math.PI / 180.0
                    val r = maxR * (if (i % 2 == 0) 0.78f else 0.94f)
                    val x = cx + Math.cos(theta).toFloat() * r
                    val y = cy + Math.sin(theta).toFloat() * r
                    dotPaint.alpha = if (i % 3 == 0) 0x88 else 0x40
                    c.drawCircle(x, y, (if (i % 3 == 0) 3f else 2f) * resources.displayMetrics.density, dotPaint)
                }
            }
        }
        addView(art, LayoutParams(MATCH_PARENT, MATCH_PARENT))

        // Vector icon medallion (coffee cup with steam, or crescent moon with stars).
        val badge = object : View(context) {
            private val halo = Paint(Paint.ANTI_ALIAS_FLAG)
            private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
            }
            private val fill = Paint(Paint.ANTI_ALIAS_FLAG)

            override fun onDraw(c: Canvas) {
                val cx = width / 2f
                val cy = height / 2f
                val r = minOf(width, height) / 2f
                val s = r / 60f

                halo.shader = RadialGradient(
                    cx, cy, r,
                    if (rest) 0x44FFC66D.toInt() else 0x44A5B4FC.toInt(),
                    0x00000000.toInt(),
                    Shader.TileMode.CLAMP
                )
                c.drawCircle(cx, cy, r, halo)

                stroke.color = accent
                stroke.alpha = 0xAA
                stroke.strokeWidth = 2f * s
                c.drawCircle(cx, cy, r * 0.86f, stroke)

                stroke.color = accent2
                stroke.alpha = 0x55
                c.drawArc(
                    cx - r * 0.72f, cy - r * 0.72f, cx + r * 0.72f, cy + r * 0.72f,
                    -60f, 240f, false, stroke
                )

                if (rest) drawCup(c, cx, cy, s) else drawMoon(c, cx, cy, s)
            }

            private fun drawCup(c: Canvas, cx: Float, cy: Float, s: Float) {
                fill.color = Color.WHITE
                fill.alpha = 0xF0
                stroke.color = Color.WHITE
                stroke.alpha = 0xE0
                stroke.strokeWidth = 3f * s

                // Cup body
                val body = Path().apply {
                    moveTo(cx - 20 * s, cy - 6 * s)
                    lineTo(cx + 20 * s, cy - 6 * s)
                    lineTo(cx + 16 * s, cy + 18 * s)
                    quadTo(cx + 14 * s, cy + 24 * s, cx + 8 * s, cy + 24 * s)
                    lineTo(cx - 8 * s, cy + 24 * s)
                    quadTo(cx - 14 * s, cy + 24 * s, cx - 16 * s, cy + 18 * s)
                    close()
                }
                c.drawPath(body, fill)
                // Handle
                c.drawArc(
                    cx + 10 * s, cy - 2 * s, cx + 32 * s, cy + 18 * s,
                    -80f, 155f, false, stroke
                )
                // Saucer
                stroke.color = accent2
                stroke.strokeWidth = 3f * s
                c.drawLine(cx - 26 * s, cy + 30 * s, cx + 26 * s, cy + 30 * s, stroke)
                // Steam curls
                stroke.color = accent
                stroke.strokeWidth = 2.5f * s
                for (dx in listOf(-10f, 0f, 10f)) {
                    val steam = Path().apply {
                        moveTo(cx + dx * s, cy - 12 * s)
                        quadTo(cx + (dx - 5) * s, cy - 19 * s, cx + dx * s, cy - 26 * s)
                        quadTo(cx + (dx + 5) * s, cy - 32 * s, cx + dx * s, cy - 38 * s)
                    }
                    c.drawPath(steam, stroke)
                }
            }

            private fun drawMoon(c: Canvas, cx: Float, cy: Float, s: Float) {
                fill.color = Color.WHITE
                fill.alpha = 0xF5
                // Crescent: white disc minus offset disc (via two arcs forming a crescent path).
                val moon = Path().apply {
                    addArc(cx - 24 * s, cy - 24 * s, cx + 24 * s, cy + 24 * s, 45f, 270f)
                    addArc(cx - 12 * s, cy - 28 * s, cx + 34 * s, cy + 20 * s, 210f, 225f)
                    close()
                }
                c.drawPath(moon, fill)
                stroke.color = accent2
                stroke.alpha = 0xCC
                stroke.strokeWidth = 2f * s
                c.drawArc(
                    cx - 38 * s, cy - 38 * s, cx + 38 * s, cy + 38 * s,
                    -40f, 90f, false, stroke
                )
                // Four-point sparkle stars
                fill.color = accent2
                drawSparkle(c, cx + 26 * s, cy - 24 * s, 7f * s)
                drawSparkle(c, cx - 30 * s, cy + 20 * s, 5f * s)
                drawSparkle(c, cx + 28 * s, cy + 26 * s, 4f * s)
            }

            private fun drawSparkle(c: Canvas, x: Float, y: Float, r: Float) {
                val p = Path().apply {
                    moveTo(x, y - r)
                    quadTo(x + r * 0.15f, y - r * 0.15f, x + r, y)
                    quadTo(x + r * 0.15f, y + r * 0.15f, x, y + r)
                    quadTo(x - r * 0.15f, y + r * 0.15f, x - r, y)
                    quadTo(x - r * 0.15f, y - r * 0.15f, x, y - r)
                    close()
                }
                c.drawPath(p, fill)
            }
        }
        val stage = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        addView(stage, LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER))

        val badgeSize = dp(112f).toInt()
        stage.addView(badge, LinearLayout.LayoutParams(badgeSize, badgeSize).apply {
            bottomMargin = dp(10).toInt()
        })

        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(32).toInt(), dp(4).toInt(), dp(32).toInt(), dp(12).toInt())
        }
        stage.addView(content, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        fun kicker(text: String) = TextView(context).apply {
            this.text = text
            setTextColor(accent2)
            textSize = 11f
            letterSpacing = 0.35f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            gravity = Gravity.CENTER
        }

        content.addView(kicker(if (rest) "CARX  •  DRIVER CARE" else "CARX  •  NIGHT MODE"))
        content.addView(TextView(context).apply {
            text = if (rest) "TIME FOR A BREAK" else "GOOD EVENING"
            setTextColor(Color.WHITE)
            textSize = 34f
            letterSpacing = 0.06f
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-black", Typeface.NORMAL)
            setShadowLayer(24f, 0f, 0f, accent)
            setPadding(0, dp(10).toInt(), 0, dp(2).toInt())
        })

        val line = View(context).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(0x00FFFFFF, accent, accent2, 0x00FFFFFF)
            )
            scaleX = 0f
        }
        content.addView(
            line,
            LinearLayout.LayoutParams(dp(360).toInt(), dp(2).toInt()).apply {
                topMargin = dp(6).toInt()
            }
        )

        val hoursText = String.format(java.util.Locale.US, "%.1f", drivenHours.coerceAtLeast(2f))
        val message = if (rest) {
            "You have been driving for over $hoursText hours.\n" +
                "Pull over safely, take a 15-minute rest,\n" +
                "then continue your journey refreshed."
        } else {
            "It is 7:00 PM — Night theme is now on.\n" +
                "Ease into the evening, stay alert\n" +
                "and drive safely."
        }
        val body = TextView(context).apply {
            text = message
            setTextColor(accentSoft)
            textSize = 16f
            letterSpacing = 0.05f
            gravity = Gravity.CENTER
            setLineSpacing(dp(4), 1f)
            setPadding(0, dp(12).toInt(), 0, 0)
            alpha = 0f
        }
        content.addView(body)

        val chips = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(18).toInt(), 0, 0)
        }
        val chipTexts = if (rest) {
            listOf("PULL OVER SAFELY", "REST 15 MIN", "CONTINUE REFRESHED")
        } else {
            listOf("7:00 PM", "NIGHT THEME ON", "DRIVE SAFE")
        }
        chipTexts.forEachIndexed { index, label ->
            chips.addView(TextView(context).apply {
                text = label
                setTextColor(if (index == 1) 0xFF0A1020.toInt() else Color.WHITE)
                textSize = 11f
                letterSpacing = 0.14f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                gravity = Gravity.CENTER
                setPadding(dp(16).toInt(), dp(10).toInt(), dp(16).toInt(), dp(10).toInt())
                background = GradientDrawable().apply {
                    cornerRadius = dp(24)
                    setColor(if (index == 1) accent else 0x22FFFFFF)
                    setStroke(dp(1).toInt(), if (index == 1) accent else 0x44FFFFFF)
                }
            }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                leftMargin = if (index == 0) 0 else dp(10).toInt()
            })
        }
        content.addView(chips)

        content.addView(TextView(context).apply {
            text = "DOUBLE-TAP TO OPEN CARX"
            setTextColor(if (rest) 0x88FFE9C2.toInt() else 0x88DCE6FF.toInt())
            textSize = 10f
            letterSpacing = 0.25f
            gravity = Gravity.CENTER
            setPadding(0, dp(20).toInt(), 0, 0)
        })

        // Entrance choreography.
        animate().alpha(1f).setDuration(320).start()
        badge.scaleX = 0.7f
        badge.scaleY = 0.7f
        badge.animate().scaleX(1f).scaleY(1f).setDuration(750)
            .setInterpolator(OvershootInterpolator(0.9f)).start()
        content.translationY = dp(24)
        content.animate().translationY(0f).setDuration(650).setStartDelay(120)
            .setInterpolator(DecelerateInterpolator()).start()
        line.pivotX = 0f
        line.animate().scaleX(1f).setDuration(650).setStartDelay(260)
            .setInterpolator(DecelerateInterpolator()).start()
        body.animate().alpha(1f).setStartDelay(360).setDuration(450).start()

        ambientAnim = ObjectAnimator.ofFloat(art, "alpha", 0.55f, 1f).apply {
            duration = 2600
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            start()
        }

        handler.postDelayed({ dismiss() }, if (rest) 12_000L else 9_000L)
    }

    private fun dismiss() {
        ambientAnim?.cancel()
        ambientAnim = null
        animate().alpha(0f).setDuration(450).withEndAction { onFinished() }.start()
    }

    private fun attachDoubleTap(view: View, onDoubleTap: () -> Unit) {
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
}
