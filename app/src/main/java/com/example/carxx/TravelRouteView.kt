package com.example.carxx

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import java.util.Locale
import kotlin.math.atan2
import kotlin.math.sin

/**
 * Animated trip route drawn on the home-arrival banner.
 *
 * The car follows a smooth curve through the places visited today and stops at
 * HOME. A small label highlights the place the car has just reached, so the
 * whole journey reads clearly even on a head unit without a map app.
 */
class TravelRouteView(
    context: Context,
    private val routeStops: List<String>
) : View(context) {

    private val density = resources.displayMetrics.density
    private fun dp(v: Float): Float = v * density

    private val accent = 0xFF35E0C4.toInt()
    private val accent2 = 0xFF8686AC.toInt()
    private val ink = Color.WHITE
    private val soft = 0xFFDDDDEE.toInt()

    private val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cardStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
        color = 0x44FFFFFF
    }
    private val basePathPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(4f)
        strokeCap = Paint.Cap.ROUND
        color = 0x44FFFFFF
    }
    private val donePathPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(6f)
        strokeCap = Paint.Cap.ROUND
        color = accent
        setShadowLayer(dp(10f), 0f, 0f, accent)
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val labelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setShadowLayer(dp(6f), 0f, 0f, 0xAA000000.toInt())
    }
    private val carBodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        setShadowLayer(dp(12f), 0f, dp(4f), 0x88000000.toInt())
    }
    private val carRoofPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent }
    private val carGlassPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF1B2A44.toInt() }
    private val wheelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF10182A.toInt() }
    private val lampPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFE9A8.toInt() }
    private val homePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }

    private val path = Path()
    private val drawnPath = Path()
    private val measure = PathMeasure()
    private val points = mutableListOf<Pair<Float, Float>>()
    private var stopDistances = floatArrayOf(0f)
    private var routeLength = 0f
    private var progress = 0f
    private var animator: ValueAnimator? = null
    private var lastReportedStop = -1

    var onStopChanged: ((String) -> Unit)? = null

    init {
        setWillNotDraw(false)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return

        cardPaint.shader = LinearGradient(
            0f, 0f, w.toFloat(), h.toFloat(),
            intArrayOf(0xCC272757.toInt(), 0xAA3B3B70.toInt()),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP
        )
        labelPaint.textSize = dp(13f)

        buildCurve()
    }

    private fun buildCurve() {
        points.clear()
        val n = routeStops.size.coerceAtLeast(2)
        val left = dp(52f)
        val right = width.toFloat() - dp(52f)
        val top = dp(64f)
        val bottom = height.toFloat() - dp(66f)
        val usableWidth = (right - left).coerceAtLeast(1f)

        for (i in 0 until n) {
            val x = left + usableWidth * i.toFloat() / (n - 1).toFloat()
            val wave = 0.5f + 0.30f * sin(i * 1.7f).toFloat()
            val y = top + (bottom - top) * wave
            points.add(x to y)
        }

        path.reset()
        path.moveTo(points[0].first, points[0].second)
        for (i in 1 until n) {
            val (x0, y0) = points[i - 1]
            val (x1, y1) = points[i]
            val mid = (x0 + x1) / 2f
            path.cubicTo(mid, y0, mid, y1, x1, y1)
        }
        measure.setPath(path, false)
        routeLength = measure.length

        stopDistances = FloatArray(n) { i -> nearestDistanceTo(points[i]) }
    }

    /** Maps a marker to its distance along the curve (Bezier length is not uniform). */
    private fun nearestDistanceTo(point: Pair<Float, Float>): Float {
        if (routeLength <= 0f) return 0f
        val pos = FloatArray(2)
        var best = 0f
        var bestDelta = Float.MAX_VALUE
        val steps = 320
        for (i in 0..steps) {
            val d = routeLength * i.toFloat() / steps.toFloat()
            measure.getPosTan(d, pos, null)
            val dx = pos[0] - point.first
            val dy = pos[1] - point.second
            val delta = dx * dx + dy * dy
            if (delta < bestDelta) {
                bestDelta = delta
                best = d
            }
        }
        return best
    }

    /** Runs the full route; the caller sizes this to fit its 10-second banner. */
    fun start(durationMs: Long = 5_000L) {
        animator?.cancel()
        progress = 0f
        lastReportedStop = -1
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            this.duration = durationMs
            interpolator = LinearInterpolator()
            addUpdateListener { animation ->
                progress = animation.animatedValue as Float
                reportReachedStop()
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    progress = 1f
                    reportReachedStop()
                    invalidate()
                }
            })
            start()
        }
    }

    private fun reportReachedStop() {
        val travelled = progress * routeLength
        var reached = -1
        for (i in stopDistances.indices) {
            if (travelled + dp(4f) >= stopDistances[i]) reached = i
        }
        if (reached >= 0 && reached != lastReportedStop) {
            lastReportedStop = reached
            routeStops.getOrNull(reached)?.let { onStopChanged?.invoke(it) }
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f || points.isEmpty()) return

        val pad = dp(10f)
        val card = RectF(pad, dp(8f), w - pad, h - dp(8f))
        canvas.drawRoundRect(card, dp(22f), dp(22f), cardPaint)
        canvas.drawRoundRect(card, dp(22f), dp(22f), cardStrokePaint)

        canvas.drawPath(path, basePathPaint)
        val travelled = progress * routeLength
        if (travelled > dp(2f) && measure.getSegment(0f, travelled, drawnPath, true)) {
            canvas.drawPath(drawnPath, donePathPaint)
        }

        val pos = FloatArray(2)
        val tan = FloatArray(2)
        for (i in routeStops.indices) {
            val d = stopDistances.getOrNull(i) ?: continue
            measure.getPosTan(d, pos, null)
            val reached = travelled + dp(4f) >= d
            val isHome = i == routeStops.lastIndex

            ringPaint.color = if (reached) 0x668686AC else 0x33FFFFFF
            canvas.drawCircle(pos[0], pos[1], dp(if (reached) 15f else 12f), ringPaint)

            dotPaint.color = if (reached) accent2 else 0xFF6D7B99.toInt()
            canvas.drawCircle(pos[0], pos[1], dp(if (reached) 9f else 6f), dotPaint)

            if (isHome) drawHome(canvas, pos[0], pos[1], reached)

            val raw = routeStops[i].uppercase(Locale.US)
            val label = TextUtils.ellipsize(raw, labelPaint, dp(118f), TextUtils.TruncateAt.END)
                .toString()
            labelPaint.color = if (reached) ink else soft
            val labelY = if (i % 2 == 0) pos[1] - dp(28f) else pos[1] + dp(42f)
            val labelX = pos[0].coerceIn(dp(64f), w - dp(64f))
            canvas.drawText(label, labelX, labelY, labelPaint)
        }

        if (routeLength > 0f) {
            measure.getPosTan(travelled, pos, tan)
            drawCar(canvas, pos[0], pos[1], atan2(tan[1].toDouble(), tan[0].toDouble()))
        }
    }

    private fun drawHome(canvas: Canvas, x: Float, y: Float, reached: Boolean) {
        homePaint.color = if (reached) Color.WHITE else 0xFFB8C1D8.toInt()
        val s = dp(8f)
        val roof = Path().apply {
            moveTo(x, y - s)
            lineTo(x + s, y)
            lineTo(x - s, y)
            close()
        }
        canvas.drawPath(roof, homePaint)
        canvas.drawRect(RectF(x - s * 0.65f, y - s * 0.1f, x + s * 0.65f, y + s * 0.85f), homePaint)
    }

    private fun drawCar(canvas: Canvas, x: Float, y: Float, angleRad: Double) {
        canvas.save()
        canvas.translate(x, y)
        canvas.rotate((angleRad * 180.0 / Math.PI).toFloat())

        val wheelW = dp(9f)
        val wheelH = dp(5f)
        canvas.drawRoundRect(
            RectF(-dp(16f), -dp(17f), -dp(16f) + wheelW, -dp(17f) + wheelH),
            dp(2f), dp(2f), wheelPaint
        )
        canvas.drawRoundRect(
            RectF(-dp(16f), dp(12f), -dp(16f) + wheelW, dp(12f) + wheelH),
            dp(2f), dp(2f), wheelPaint
        )
        canvas.drawRoundRect(
            RectF(dp(7f), -dp(17f), dp(7f) + wheelW, -dp(17f) + wheelH),
            dp(2f), dp(2f), wheelPaint
        )
        canvas.drawRoundRect(
            RectF(dp(7f), dp(12f), dp(7f) + wheelW, dp(12f) + wheelH),
            dp(2f), dp(2f), wheelPaint
        )

        canvas.drawRoundRect(RectF(-dp(25f), -dp(12f), dp(25f), dp(12f)), dp(7f), dp(7f), carBodyPaint)
        canvas.drawRoundRect(RectF(-dp(10f), -dp(9f), dp(8f), dp(9f)), dp(5f), dp(5f), carRoofPaint)
        canvas.drawRoundRect(RectF(-dp(7f), -dp(7f), dp(5f), dp(7f)), dp(4f), dp(4f), carGlassPaint)
        canvas.drawRoundRect(RectF(dp(23f), -dp(9f), dp(27f), -dp(4f)), dp(2f), dp(2f), lampPaint)
        canvas.drawRoundRect(RectF(dp(23f), dp(4f), dp(27f), dp(9f)), dp(2f), dp(2f), lampPaint)

        canvas.restore()
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        animator = null
        onStopChanged = null
        super.onDetachedFromWindow()
    }
}
