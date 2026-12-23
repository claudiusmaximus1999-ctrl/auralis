package com.auralis.player

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.roundToInt

/** Ten vertical equalizer bands (31 Hz .. 16 kHz). Drag a dot up or down: -12 .. +12 dB. */
class EqBandsView @JvmOverloads constructor(
    ctx: Context, attrs: AttributeSet? = null
) : View(ctx, attrs) {

    var gains = FloatArray(10)
        set(v) {
            field = v
            invalidate()
        }
    var onChange: ((Int, Float) -> Unit)? = null
    var onDone: (() -> Unit)? = null

    private val labels = arrayOf("31", "63", "125", "250", "500", "1K", "2K", "4K", "8K", "16K")
    private val d = resources.displayMetrics.density
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = 2f * d
        strokeCap = Paint.Cap.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = 4f * d
        strokeCap = Paint.Cap.ROUND
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 11f * d
        textAlign = Paint.Align.CENTER
    }
    private val bubblePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private var active = -1
    private val topPad = 38f * d
    private val bottomPad = 30f * d

    private fun fg() = context.themeColor(R.attr.cTextHi)
    private fun mid() = context.themeColor(R.attr.cTextMid)

    private fun yOf(db: Float): Float {
        val h = height - topPad - bottomPad
        return topPad + (12f - db) / 24f * h
    }

    override fun onDraw(canvas: Canvas) {
        val colW = width / 10f
        val hi = fg()
        val md = mid()
        trackPaint.color = (hi and 0x00FFFFFF) or 0x30000000
        fillPaint.color = hi
        dotPaint.color = hi
        for (i in 0 until 10) {
            val cx = (i + 0.5f) * colW
            val g = gains[i]
            canvas.drawLine(cx, topPad, cx, height - bottomPad, trackPaint)
            val y = yOf(g)
            if (g != 0f) canvas.drawLine(cx, yOf(0f), cx, y, fillPaint)
            val r = if (g != 0f || i == active) 7f * d else 4f * d
            canvas.drawCircle(cx, y, r, dotPaint)
            // value on top
            val label = if (g > 0f) "+${g.roundToInt()}" else "${g.roundToInt()}"
            if (i == active) {
                bubblePaint.color = hi
                rect.set(cx - 15f * d, 6f * d, cx + 15f * d, 28f * d)
                canvas.drawRoundRect(rect, 11f * d, 11f * d, bubblePaint)
                textPaint.color = context.themeColor(R.attr.cBg0)
            } else {
                textPaint.color = md
            }
            canvas.drawText(label, cx, 22f * d, textPaint)
            textPaint.color = md
            canvas.drawText(labels[i], cx, height - 8f * d, textPaint)
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val colW = width / 10f
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                active = (e.x / colW).toInt().coerceIn(0, 9)
                update(e.y)
            }
            MotionEvent.ACTION_MOVE -> if (active >= 0) update(e.y)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                active = -1
                invalidate()
                onDone?.invoke()
            }
        }
        return true
    }

    private fun update(y: Float) {
        val h = height - topPad - bottomPad
        val db = (12f - (y - topPad) / h * 24f).roundToInt().coerceIn(-12, 12).toFloat()
        if (gains[active] != db) {
            gains[active] = db
            onChange?.invoke(active, db)
        }
        invalidate()
    }
}
