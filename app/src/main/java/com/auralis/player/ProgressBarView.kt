package com.auralis.player

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator

/** A slim rounded progress bar with a soft gradient and a travelling shine. */
class ProgressBarView @JvmOverloads constructor(
    ctx: Context, attrs: AttributeSet? = null
) : View(ctx, attrs) {

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ctx.themeColor(R.attr.cLine) }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shinePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private var shown = 0f
    private var target = 0f
    private var move: ValueAnimator? = null
    private var shine: ValueAnimator? = null
    private var shinePos = 0f

    fun setProgress(p: Float, animate: Boolean = true) {
        target = p.coerceIn(0f, 1f)
        move?.cancel()
        if (!animate) {
            shown = target
            invalidate()
            return
        }
        val from = shown
        move = ValueAnimator.ofFloat(from, target).apply {
            duration = 420
            interpolator = Motion.calm
            addUpdateListener {
                shown = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        fillPaint.shader = LinearGradient(0f, 0f, w.toFloat(), 0f, context.themeColor(R.attr.cAccent), context.themeColor(R.attr.cAccent2), Shader.TileMode.CLAMP)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        shine = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1500
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                shinePos = it.animatedValue as Float
                if (shown < 0.999f && visibility == VISIBLE) invalidate()
            }
            start()
        }
    }

    override fun onDetachedFromWindow() {
        shine?.cancel()
        move?.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val r = h / 2f
        rect.set(0f, 0f, w, h)
        canvas.drawRoundRect(rect, r, r, trackPaint)
        if (shown <= 0.001f) return
        val fw = max(h, w * shown)
        rect.set(0f, 0f, fw, h)
        canvas.drawRoundRect(rect, r, r, fillPaint)
        if (shown < 0.999f) {
            val cx = fw * shinePos
            shinePaint.shader = LinearGradient(
                cx - h * 4, 0f, cx + h * 4, 0f,
                intArrayOf(0x00FFFFFF, 0x66FFFFFF, 0x00FFFFFF), null, Shader.TileMode.CLAMP
            )
            canvas.save()
            canvas.clipRect(0f, 0f, fw, h)
            canvas.drawRoundRect(rect, r, r, shinePaint)
            canvas.restore()
        }
    }

    private fun max(a: Float, b: Float) = if (a > b) a else b
}
