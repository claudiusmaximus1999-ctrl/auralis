package com.auralis.player

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View

/** Little notches drawn over the seek bar where AutoMix / skip-silence will jump. */
class SkipMarksView @JvmOverloads constructor(
    ctx: Context, attrs: AttributeSet? = null
) : View(ctx, attrs) {

    private var durationMs = 0L
    private var ranges: List<LongArray> = emptyList()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xE6FFC857.toInt() }
    private val rect = RectF()

    fun set(durationMs: Long, ranges: List<LongArray>) {
        this.durationMs = durationMs
        this.ranges = ranges
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        if (durationMs <= 0 || ranges.isEmpty()) return
        val left = paddingLeft.toFloat()
        val w = width - paddingLeft - paddingRight
        if (w <= 0) return
        val h = height.toFloat()
        val barH = h * 0.5f
        for (r in ranges) {
            val a = left + w * (r[0].toFloat() / durationMs).coerceIn(0f, 1f)
            val b = left + w * (r[1].toFloat() / durationMs).coerceIn(0f, 1f)
            val x2 = if (b - a < 4f) a + 4f else b
            rect.set(a, (h - barH) / 2f, x2, (h + barH) / 2f)
            canvas.drawRoundRect(rect, 3f, 3f, paint)
        }
    }
}
