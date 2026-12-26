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
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Native Android recreation of the ApexDrive HUD "Driver Rest Reminder"
 * full-screen banner: racing-orange/red accents on dark surfaces, coffee-cup
 * fatigue icon, metric pods, Replay/Dismiss controls, 9s countdown and progress
 * bar, pulsing orange-red glow, and a sporty winding-road graphic.
 *
 * Drawn entirely with native views and Canvas vectors so it works offline on
 * the head unit with no web view or external assets.
 */
class RestBannerView(
    context: Context,
    private val onFinished: () -> Unit = {},
    private val onOpenApp: () -> Unit = {}
) : FrameLayout(context) {

    private val handler = Handler(Looper.getMainLooper())

    // Exact palette from the ApexDrive HUD design tokens.
    private val racingOrange = Color.parseColor("#FF5500")
    private val racingOrangeBright = Color.parseColor("#FF8B62")
    private val electricRed = Color.parseColor("#FF1E38")
    private val electricRedSoft = Color.parseColor("#FF5356")
    private val surfaceLowest = Color.parseColor("#0B0E15")
    private val surfaceLow = Color.parseColor("#191C22")
    private val surfaceHigh = Color.parseColor("#272A31")
    private val surfaceHighest = Color.parseColor("#32353C")
    private val onSurface = Color.parseColor("#E0E2EC")
    private val onSurface75 = Color.parseColor("#A9ACB4")
    private val white = Color.WHITE

    private val scale: Float by lazy {
        val dm = resources.displayMetrics
        val wDp = dm.widthPixels / dm.density
        val hDp = dm.heightPixels / dm.density
        minOf(wDp / 1024f, hDp / 640f).coerceIn(0.62f, 1.15f)
    }

    private fun dp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value * scale, resources.displayMetrics)

    private fun dp(value: Int): Float = dp(value.toFloat())

    private fun px(value: Float): Int = dp(value).toInt()

    private fun px(value: Int): Int = dp(value).toInt()

    private val displayFont = Typeface.create("sans-serif-black", Typeface.NORMAL)
    private val labelFont = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val monoFont = Typeface.create("monospace", Typeface.BOLD)

    private var countdownText: TextView? = null
    private var progressBar: View? = null
    private var progressAnim: ObjectAnimator? = null
    private var glowAnim: ObjectAnimator? = null
    private var countdownTask: Runnable? = null
    private var tickTask: Runnable? = null
    private var secondsLeft = 9
    private var dismissed = false

    init {
        attachDoubleTap(this) { onOpenApp() }

        // Ambient sporty road backdrop, faded with the same vertical gradient.
        addView(RoadBackdrop(context, surfaceLowest, racingOrange, electricRed), LayoutParams(MATCH_PARENT, MATCH_PARENT))

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dp(24)
                setColor(0xF2191C22.toInt())
                setStroke(px(1.5f), 0x99FF5500.toInt())
            }
        }

        val cardWidth = minOf(
            (resources.displayMetrics.widthPixels - px(48)).coerceAtLeast(px(320)),
            px(1152)
        )

        // Pulsing orange/red glow behind the card (box-shadow equivalent).
        val cardHolder = FrameLayout(context).apply {
            clipChildren = false
            clipToPadding = false
        }
        val glow = View(context).apply {
            background = GradientDrawable().apply {
                cornerRadius = dp(30)
                setStroke(px(8), 0x66FF5500.toInt())
            }
            alpha = 0.45f
        }
        cardHolder.addView(glow, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT).apply {
            leftMargin = -px(8)
            rightMargin = -px(8)
            topMargin = -px(8)
            bottomMargin = -px(8)
        })

        // Top racing-orange -> electric-red -> racing-orange accent strip.
        card.addView(View(context).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(racingOrange, electricRed, racingOrange)
            )
        }, LinearLayout.LayoutParams(MATCH_PARENT, px(6)))

        // ---- Header: trigger badge, safety pill, countdown, Replay, Dismiss ----
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(32), px(20), px(32), px(16))
        }
        val headerLeft = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        headerLeft.addView(pill(
            "DRIVER REST REMINDER • AFTER 2 HOURS CONTINUOUS DRIVING",
            icon = "timer",
            textColor = racingOrangeBright,
            bgColor = 0xFF272A31.toInt(),
            strokeColor = 0x80FF5500.toInt()
        ))
        headerLeft.addView(pill(
            "YOUR SAFETY COMES FIRST.",
            textColor = electricRedSoft,
            bgColor = 0x33FF1E38.toInt(),
            strokeColor = 0x66FF1E38.toInt()
        ), LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { leftMargin = px(8) })

        val headerRight = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val countdown = TextView(context).apply {
            text = "Auto-dismiss in 9s"
            setTextColor(onSurface75)
            textSize = 12f * scale
            typeface = labelFont
            setPadding(px(10), 0, px(12), 0)
        }
        countdownText = countdown
        headerRight.addView(countdown)
        headerRight.addView(actionButton("Replay", "replay", filled = false) { replay() })
        headerRight.addView(iconButton("close") { dismiss() },
            LinearLayout.LayoutParams(px(40), px(40)).apply { leftMargin = px(8) })

        header.addView(headerLeft, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        header.addView(headerRight)
        card.addView(header, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            bottomMargin = px(1)
        })
        card.addView(View(context).apply { setBackgroundColor(surfaceHighest) }, LinearLayout.LayoutParams(MATCH_PARENT, px(1)))

        // ---- Main horizontal content: 7 cols left / 5 cols right ----
        val main = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(32), px(28), px(32), px(28))
        }

        val left = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

        // Icon + FATIGUE ALERT + TIME FOR A BREAK!
        val titleRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val cupBox = FrameLayout(context).apply {
            background = GradientDrawable().apply {
                cornerRadius = dp(16)
                setColor(surfaceHigh)
                setStroke(px(1.5f), 0x80FF5500.toInt())
            }
            addView(iconView("local_cafe", racingOrange), LayoutParams(px(64), px(64), Gravity.CENTER))
            addView(FrameLayout(context).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(electricRed)
                }
                addView(iconView("priority_high", white), LayoutParams(px(16), px(16), Gravity.CENTER))
            }, LayoutParams(px(28), px(28), Gravity.TOP or Gravity.END).apply {
                rightMargin = -px(8)
                topMargin = -px(8)
            })
        }
        titleRow.addView(cupBox, LinearLayout.LayoutParams(px(96), px(96)))

        val headlineCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        headlineCol.addView(TextView(context).apply {
            text = "FATIGUE ALERT"
            setTextColor(racingOrangeBright)
            textSize = 13f * scale
            letterSpacing = 0.08f
            typeface = labelFont
            setPadding(px(20), 0, 0, px(2))
        })
        headlineCol.addView(TextView(context).apply {
            text = "TIME FOR A BREAK!"
            setTextColor(onSurface)
            textSize = 34f * scale
            letterSpacing = 0.02f
            typeface = displayFont
            setPadding(px(20), 0, 0, 0)
        })
        titleRow.addView(headlineCol, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        left.addView(titleRow)

        left.addView(TextView(context).apply {
            text = "You've been driving continuously for 2 hours. Take a short break before continuing your journey."
            setTextColor(Color.argb(230, 224, 226, 236))
            textSize = 15f * scale
            typeface = labelFont
            setLineSpacing(dp(3), 1f)
            setPadding(0, px(20), 0, 0)
        })

        // Metric pods: 02:00 HRS & 15 MIN
        val metrics = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, px(22), 0, 0)
        }
        metrics.addView(metricPod("02:00 HRS", "Driving duration", racingOrangeBright, 0x4DFF5500.toInt()))
        metrics.addView(metricPod("15 MIN", "Suggested rest duration", onSurface, surfaceHighest),
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { leftMargin = px(16) })
        left.addView(metrics, LinearLayout.LayoutParams(px(440), WRAP_CONTENT))

        left.addView(actionButton("Find Rest Stop", "near_me", filled = true) { dismiss(); onOpenApp() },
            LinearLayout.LayoutParams(WRAP_CONTENT, px(40)).apply { topMargin = px(20) })

        main.addView(left, LinearLayout.LayoutParams(0, WRAP_CONTENT, 7f))

        val roadCard = FrameLayout(context).apply {
            background = GradientDrawable().apply {
                cornerRadius = dp(16)
                setColor(surfaceLowest)
                setStroke(px(1.5f), 0x66FF5500.toInt())
            }
            addView(RoadArt(context, racingOrange, electricRed, surfaceLowest), LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
        main.addView(roadCard, LinearLayout.LayoutParams(0, px(256), 5f).apply { leftMargin = px(24) })

        card.addView(main)

        // Auto-dismiss 9s progress bar: orange -> electric red, shrinks left-to-right.
        val progress = View(context).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(racingOrange, electricRed)
            )
            scaleX = 1f
        }
        progressBar = progress
        card.addView(View(context).apply { setBackgroundColor(surfaceHighest) }, LinearLayout.LayoutParams(MATCH_PARENT, px(6)))
        card.addView(progress, LinearLayout.LayoutParams(MATCH_PARENT, px(6)))

        cardHolder.addView(card, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        addView(cardHolder, FrameLayout.LayoutParams(cardWidth, WRAP_CONTENT, Gravity.CENTER))
        alpha = 0f
        translationY = -dp(28)

        // Entrance (banner-state-enter: translateY(0), opacity 1)
        animate().alpha(1f).translationY(0f).setDuration(380)
            .setInterpolator(DecelerateInterpolator()).start()

        glowAnim = ObjectAnimator.ofFloat(glow, "alpha", 0.35f, 0.8f).apply {
            duration = 2400
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            start()
        }
        startCountdown()
    }

    private fun pill(
        text: String,
        icon: String? = null,
        textColor: Int,
        bgColor: Int,
        strokeColor: Int
    ): TextView = TextView(context).apply {
        this.text = text
        setTextColor(textColor)
        textSize = 12f * scale
        letterSpacing = 0.05f
        typeface = labelFont
        gravity = Gravity.CENTER_VERTICAL
        setPadding(px(14), px(6), px(14), px(6))
        compoundDrawablePadding = px(6)
        if (icon != null) {
            val d = iconDrawable(icon, textColor, px(16))
            setCompoundDrawables(d, null, null, null)
        }
        background = GradientDrawable().apply {
            cornerRadius = dp(999)
            setColor(bgColor)
            setStroke(px(1), strokeColor)
        }
    }

    private fun metricPod(value: String, label: String, valueColor: Int, strokeColor: Int): LinearLayout =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(16), px(12), px(16), px(12))
            background = GradientDrawable().apply {
                cornerRadius = dp(12)
                setColor(surfaceHigh)
                setStroke(px(1), strokeColor)
            }
            addView(TextView(context).apply {
                this.text = value
                setTextColor(valueColor)
                textSize = 24f * scale
                typeface = monoFont
            })
            addView(TextView(context).apply {
                this.text = label
                setTextColor(onSurface75)
                textSize = 12f * scale
                letterSpacing = 0.04f
                typeface = labelFont
                setPadding(0, px(3), 0, 0)
            })
        }

    private fun actionButton(text: String, icon: String, filled: Boolean, onClick: () -> Unit): TextView =
        TextView(context).apply {
            this.text = text
            setTextColor(if (filled) surfaceLowest else onSurface)
            textSize = 12f * scale
            letterSpacing = 0.06f
            typeface = labelFont
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(18), 0, px(18), 0)
            compoundDrawablePadding = px(8)
            val d = iconDrawable(icon, if (filled) surfaceLowest else onSurface, px(18))
            setCompoundDrawables(d, null, null, null)
            background = GradientDrawable().apply {
                cornerRadius = dp(999)
                setColor(if (filled) racingOrange else surfaceHigh)
                setStroke(px(1), if (filled) racingOrange else surfaceHighest)
            }
            isClickable = true
            setOnClickListener { onClick() }
        }

    private fun iconButton(icon: String, onClick: () -> Unit): FrameLayout =
        FrameLayout(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(surfaceHigh)
                setStroke(px(1), surfaceHighest)
            }
            addView(iconView(icon, onSurface), LayoutParams(px(20), px(20), Gravity.CENTER))
            isClickable = true
            setOnClickListener { onClick() }
        }

    /** Canvas-drawn Material-style glyph (offline, resolution independent). */
    private fun iconView(name: String, color: Int): View = object : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            style = Paint.Style.STROKE
            strokeWidth = 2f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        override fun onDraw(c: Canvas) {
            val s = minOf(width, height) / 24f
            c.save()
            c.scale(s, s)
            drawIcon(c, name, paint)
            c.restore()
        }
    }

    private fun iconDrawable(name: String, color: Int, size: Int): android.graphics.drawable.Drawable =
        object : android.graphics.drawable.Drawable() {
            private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.color = color
                style = Paint.Style.STROKE
                strokeWidth = 2f
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
            }

            override fun draw(canvas: Canvas) {
                val s = minOf(bounds.width(), bounds.height()) / 24f
                canvas.save()
                canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
                canvas.scale(s, s)
                drawIcon(canvas, name, paint)
                canvas.restore()
            }

            override fun setAlpha(alpha: Int) { paint.alpha = alpha }
            override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) { paint.colorFilter = colorFilter }
            override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSPARENT
            override fun getIntrinsicWidth(): Int = size
            override fun getIntrinsicHeight(): Int = size
        }

    private fun drawIcon(c: Canvas, name: String, p: Paint) {
        when (name) {
            "timer" -> {
                p.style = Paint.Style.STROKE
                c.drawCircle(12f, 13f, 8f, p)
                c.drawLine(12f, 13f, 12f, 8.5f, p)
                c.drawLine(12f, 13f, 15.5f, 15f, p)
                c.drawLine(10f, 2f, 14f, 2f, p)
                c.drawLine(12f, 2f, 12f, 5f, p)
            }
            "local_cafe" -> {
                p.style = Paint.Style.FILL
                val cup = Path().apply {
                    moveTo(4f, 7.5f)
                    lineTo(16.5f, 7.5f)
                    lineTo(15.5f, 15.5f)
                    quadTo(15f, 18f, 12.5f, 18f)
                    lineTo(7.5f, 18f)
                    quadTo(5f, 18f, 4.5f, 15.5f)
                    close()
                }
                c.drawPath(cup, p)
                p.style = Paint.Style.STROKE
                c.drawArc(15f, 9f, 21f, 15.5f, -80f, 155f, false, p)
                c.drawLine(3f, 20.5f, 18.5f, 20.5f, p)
                for (x in floatArrayOf(8f, 12f, 16f)) {
                    val steam = Path().apply {
                        moveTo(x, 5.5f)
                        quadTo(x - 2f, 4f, x, 2.5f)
                    }
                    c.drawPath(steam, p)
                }
            }
            "priority_high" -> {
                p.style = Paint.Style.STROKE
                c.drawLine(12f, 5.5f, 12f, 14f, p)
                p.style = Paint.Style.FILL
                c.drawCircle(12f, 18f, 1.4f, p)
            }
            "replay" -> {
                p.style = Paint.Style.STROKE
                c.drawArc(4f, 4f, 20f, 20f, 35f, 285f, false, p)
                val arrow = Path().apply {
                    moveTo(18.5f, 3.5f)
                    lineTo(19f, 9f)
                    lineTo(13.5f, 7.5f)
                    close()
                }
                p.style = Paint.Style.FILL
                c.drawPath(arrow, p)
            }
            "close" -> {
                p.style = Paint.Style.STROKE
                c.drawLine(6f, 6f, 18f, 18f, p)
                c.drawLine(18f, 6f, 6f, 18f, p)
            }
            "near_me" -> {
                p.style = Paint.Style.FILL
                val arrow = Path().apply {
                    moveTo(12f, 2.5f)
                    lineTo(20.5f, 20.5f)
                    lineTo(12f, 16.5f)
                    lineTo(3.5f, 20.5f)
                    close()
                }
                c.drawPath(arrow, p)
            }
        }
    }

    private fun startCountdown() {
        clearTimers()
        secondsLeft = 9
        updateCountdown()
        progressAnim?.cancel()
        progressBar?.scaleX = 1f
        progressAnim = ObjectAnimator.ofFloat(progressBar, "scaleX", 1f, 0f).apply {
            duration = 9000
            interpolator = null // linear, matching CSS animation
            start()
        }
        tickTask = object : Runnable {
            override fun run() {
                if (dismissed) return
                secondsLeft--
                updateCountdown()
                if (secondsLeft > 0) handler.postDelayed(this, 1000)
            }
        }
        handler.postDelayed(tickTask!!, 1000)
        countdownTask = Runnable { dismiss() }
        handler.postDelayed(countdownTask!!, 9000)
    }

    private fun updateCountdown() {
        val s = secondsLeft.coerceAtLeast(0)
        countdownText?.text = "Auto-dismiss in ${s}s"
    }

    private fun replay() {
        playSafetyBeep(context, BeepKind.REST)
        alpha = 0.4f
        animate().alpha(1f).setDuration(380).setInterpolator(DecelerateInterpolator()).start()
        startCountdown()
    }

    private fun dismiss() {
        if (dismissed) return
        dismissed = true
        clearTimers()
        glowAnim?.cancel()
        glowAnim = null
        animate().alpha(0f).translationY(-dp(28)).setDuration(300).withEndAction { onFinished() }.start()
    }

    private fun clearTimers() {
        countdownTask?.let { handler.removeCallbacks(it) }
        tickTask?.let { handler.removeCallbacks(it) }
        countdownTask = null
        tickTask = null
        progressAnim?.cancel()
    }

    private fun attachDoubleTap(view: View, onDoubleTap: () -> Unit) {
        val listener = object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true
            override fun onDoubleTap(e: MotionEvent): Boolean {
                onDoubleTap()
                return true
            }
        }
        val detector = GestureDetector(view.context, listener).apply { setOnDoubleTapListener(listener) }
        view.isClickable = true
        view.setOnTouchListener { v, event -> detector.onTouchEvent(event) }
    }

    /** Subtle full-screen winding-road backdrop with the dark fade overlay. */
    private class RoadBackdrop(
        context: Context,
        private val base: Int,
        private val orange: Int,
        private val red: Int
    ) : View(context) {
        private val roadPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }

        override fun onDraw(c: Canvas) {
            c.drawColor(base)
            val w = width.toFloat()
            val h = height.toFloat()
            val s = minOf(w, h) / 600f

            // Dim winding road curves at ~20% opacity.
            for (i in 0..4) {
                roadPaint.color = if (i % 2 == 0) orange else red
                roadPaint.alpha = 0x26
                roadPaint.strokeWidth = (6 + i * 3) * s
                val path = Path().apply {
                    moveTo(-40 * s, h * (0.2f + i * 0.12f))
                    cubicTo(
                        w * 0.25f, h * (0.05f + i * 0.08f),
                        w * 0.55f, h * (0.85f - i * 0.06f),
                        w + 40 * s, h * (0.35f + i * 0.1f)
                    )
                }
                c.drawPath(path, roadPaint)
            }
            // Dashed centre line, faint.
            roadPaint.color = orange
            roadPaint.alpha = 0x35
            roadPaint.strokeWidth = 2.5f * s
            for (i in 0..10) {
                val x = w * (i / 10f)
                val y = h * (0.5f + 0.22f * kotlin.math.sin(i * 0.7f))
                c.drawLine(x, y, x + 26 * s, y - 10 * s, roadPaint)
            }
            // Vertical fade overlay matching the HTML gradient.
            val shade = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    0f, 0f, 0f, h,
                    intArrayOf(0xBF0B0E15.toInt(), 0xD90B0E15.toInt(), 0xF20B0E15.toInt()),
                    null,
                    Shader.TileMode.CLAMP
                )
            }
            c.drawRect(0f, 0f, w, h, shade)
        }
    }

    /** Right-column sporty winding-road card artwork. */
    private class RoadArt(
        context: Context,
        private val orange: Int,
        private val red: Int,
        private val base: Int
    ) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        override fun onDraw(c: Canvas) {
            c.drawColor(base)
            val w = width.toFloat()
            val h = height.toFloat()
            val s = minOf(w, h) / 240f

            paint.shader = RadialGradient(w * 0.72f, h * 0.25f, w * 0.65f,
                0x55FF5500.toInt(), 0x00000000.toInt(), Shader.TileMode.CLAMP)
            c.drawRect(0f, 0f, w, h, paint)

            // Speed streaks.
            paint.style = Paint.Style.STROKE
            paint.strokeCap = Paint.Cap.ROUND
            for (i in 0..6) {
                paint.color = if (i % 2 == 0) orange else red
                paint.alpha = 0x55 - i * 6
                paint.strokeWidth = (2 + (i % 3)) * s
                val y = h * (0.12f + i * 0.11f)
                c.drawLine(w * 0.08f, y, w * (0.45f + (i % 3) * 0.1f), y - 18 * s, paint)
            }

            // Winding asphalt ribbon from bottom-left to top-right.
            paint.style = Paint.Style.FILL
            paint.color = 0xFF1F2430.toInt()
            val road = Path().apply {
                moveTo(-20 * s, h + 20 * s)
                cubicTo(w * 0.2f, h * 0.75f, w * 0.28f, h * 0.55f, w * 0.55f, h * 0.42f)
                cubicTo(w * 0.75f, h * 0.32f, w * 0.72f, h * 0.1f, w + 20 * s, -20 * s)
                lineTo(w + 20 * s, h * 0.35f)
                cubicTo(w * 0.85f, h * 0.48f, w * 0.65f, h * 0.6f, w * 0.48f, h * 0.76f)
                cubicTo(w * 0.35f, h * 0.9f, w * 0.25f, h + 20 * s, w * 0.18f, h + 20 * s)
                close()
            }
            c.drawPath(road, paint)

            // Orange/red edge rails.
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 3f * s
            paint.color = orange
            paint.alpha = 0xCC
            c.drawPath(Path().apply {
                moveTo(-20 * s, h + 20 * s)
                cubicTo(w * 0.2f, h * 0.75f, w * 0.28f, h * 0.55f, w * 0.55f, h * 0.42f)
                cubicTo(w * 0.75f, h * 0.32f, w * 0.72f, h * 0.1f, w + 20 * s, -20 * s)
            }, paint)
            paint.color = red
            paint.alpha = 0xAA
            c.drawPath(Path().apply {
                moveTo(w * 0.18f, h + 20 * s)
                cubicTo(w * 0.25f, h * 0.9f, w * 0.35f, h * 0.76f, w * 0.48f, h * 0.76f)
                cubicTo(w * 0.65f, h * 0.6f, w * 0.85f, h * 0.48f, w + 20 * s, h * 0.35f)
            }, paint)

            // Dashed centre line.
            paint.color = orange
            paint.alpha = 0xBB
            paint.strokeWidth = 2f * s
            for (i in 0..4) {
                val t = i / 4f
                val x = w * (0.1f + t * 0.7f)
                val y = h * (0.88f - t * 0.68f)
                c.drawLine(x, y, x + 14 * s, y - 14 * s, paint)
            }
        }
    }
}
