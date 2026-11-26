package com.example.carxx

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.SweepGradient
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

// ---------- Circular GPS speedometer ----------
class SpeedGaugeView(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    private val d = resources.displayMetrics.density

    var speedKmh = 0f
        set(value) {
            field = value.coerceAtLeast(0f)
            invalidate()
        }

    private val maxSpeed = 180f

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 12f * d
        strokeCap = Paint.Cap.ROUND
    }
    private val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 12f * d
        strokeCap = Paint.Cap.ROUND
    }
    private val numberPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-black", Typeface.NORMAL)
    }
    private val unitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * d
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private fun applyTheme() {
        val t = activeTheme()
        trackPaint.color = t.input
        numberPaint.color = t.text
        unitPaint.color = t.muted
        tickPaint.color = t.inputStroke
        labelPaint.color = t.muted
    }

    override fun onDraw(canvas: Canvas) {
        applyTheme()
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val cx = w / 2f
        val cy = h / 2f + 4f * d
        val radius = min(w, h) / 2f - min(24f * d, min(w, h) * 0.09f)
        val arc = RectF(cx - radius, cy - radius, cx + radius, cy + radius)

        // tick marks around the dial
        for (deg in 0 until 270 step 15) {
            val angle = 135f + deg
            val rad = Math.toRadians(angle.toDouble())
            val inner = radius - 22f * d
            val outer = radius - 14f * d
            val sx = cx + inner * cos(rad).toFloat()
            val sy = cy + inner * sin(rad).toFloat()
            val ex = cx + outer * cos(rad).toFloat()
            val ey = cy + outer * sin(rad).toFloat()
            canvas.drawLine(sx, sy, ex, ey, tickPaint)
        }

        trackPaint.strokeWidth = 12f * d
        canvas.drawArc(arc, 135f, 270f, false, trackPaint)

        val fraction = (speedKmh / maxSpeed).coerceIn(0f, 1f)
        if (fraction > 0.002f) {
            val t = activeTheme()
            valuePaint.shader = SweepGradient(
                cx, cy,
                intArrayOf(t.accent, t.accent2, 0xFFFF8A8A.toInt()),
                floatArrayOf(0f, 0.6f, 1f)
            )
            canvas.drawArc(arc, 135f, 270f * fraction, false, valuePaint)
        }

        numberPaint.textSize = radius * 0.52f
        canvas.drawText(speedKmh.roundToInt().toString(), cx, cy + radius * 0.18f, numberPaint)
        unitPaint.textSize = radius * 0.14f
        canvas.drawText("km/h", cx, cy + radius * 0.42f, unitPaint)

        labelPaint.textSize = radius * 0.11f
        canvas.drawText("GPS SPEED", cx, cy - radius * 0.42f, labelPaint)
    }
}

// ---------- Digital compass ----------
class CompassView(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    private val d = resources.displayMetrics.density

    var azimuth = 0f
        set(value) {
            field = ((value % 360f) + 360f) % 360f
            invalidate()
        }

    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * d
    }
    private val innerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 8f * d
    }
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * d
    }
    private val majorTickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f * d
    }
    private val cardinalPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val northPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-black", Typeface.NORMAL)
    }
    private val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-black", Typeface.NORMAL)
    }
    private val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val markerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private fun applyTheme() {
        val t = activeTheme()
        ringPaint.color = t.cardStroke
        innerPaint.color = t.cardTop
        tickPaint.color = t.inputStroke
        majorTickPaint.color = t.accent
        cardinalPaint.color = t.text
        northPaint.color = t.accent
        valuePaint.color = t.text
        subPaint.color = t.muted
        markerPaint.color = t.accent
    }

    override fun onDraw(canvas: Canvas) {
        applyTheme()
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val cx = w / 2f
        val cy = h / 2f
        val radius = min(w, h) / 2f - min(20f * d, min(w, h) * 0.08f)

        canvas.drawCircle(cx, cy, radius, innerPaint)
        canvas.drawCircle(cx, cy, radius + 10f * d, ringPaint)

        val save = canvas.save()
        canvas.rotate(-azimuth, cx, cy)

        for (deg in 0 until 360 step 15) {
            val major = deg % 90 == 0
            val length = if (major) 11f * d else 5f * d
            val rad = Math.toRadians(deg.toDouble())
            val sx = cx + (radius - length) * sin(rad).toFloat()
            val sy = cy - (radius - length) * cos(rad).toFloat()
            val ex = cx + radius * sin(rad).toFloat()
            val ey = cy - radius * cos(rad).toFloat()
            canvas.drawLine(sx, sy, ex, ey, if (major) majorTickPaint else tickPaint)
        }

        cardinalPaint.textSize = 15f * d
        northPaint.textSize = 16f * d
        val rText = radius * 0.72f
        canvas.drawText("N", cx, cy - rText + 5f * d, northPaint)
        canvas.drawText("E", cx + rText, cy + 5f * d, cardinalPaint)
        canvas.drawText("S", cx, cy + rText + 5f * d, cardinalPaint)
        canvas.drawText("W", cx - rText, cy + 5f * d, cardinalPaint)

        canvas.restoreToCount(save)

        // Fixed index at the top = direction the vehicle is facing
        val path = Path().apply {
            moveTo(cx, cy - radius + 4f * d)
            lineTo(cx - 7f * d, cy - radius - 12f * d)
            lineTo(cx + 7f * d, cy - radius - 12f * d)
            close()
        }
        canvas.drawPath(path, markerPaint)

        valuePaint.textSize = radius * 0.26f
        canvas.drawText("${azimuth.roundToInt()}°", cx, cy + radius * 0.10f, valuePaint)
        subPaint.textSize = radius * 0.13f
        canvas.drawText(cardinalName(azimuth), cx, cy + radius * 0.30f, subPaint)
    }
}

fun cardinalName(deg: Float): String {
    val names = arrayOf(
        "NORTH", "NORTH-EAST", "EAST", "SOUTH-EAST",
        "SOUTH", "SOUTH-WEST", "WEST", "NORTH-WEST"
    )
    val index = ((deg + 22.5f) / 45f).toInt() % 8
    return names[index]
}
