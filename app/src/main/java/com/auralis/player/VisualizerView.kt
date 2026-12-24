package com.auralis.player

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import kotlin.math.abs
import kotlin.math.sin

/** Animated bars that dance while music plays and settle when it is paused. */
class VisualizerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var barCount = 28
    var active = false
        set(value) {
            field = value
            postInvalidateOnAnimation()
        }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val level = FloatArray(64)
    private val phase = FloatArray(64) { it * 0.7f }
    private val speed = FloatArray(64) { 2.2f + (it % 7) * 0.55f }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        paint.shader = LinearGradient(
            0f, 0f, 0f, h.toFloat(),
            context.themeColor(R.attr.cAccent), context.themeColor(R.attr.cAccent2), Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(canvas: Canvas) {
        val t = SystemClock.uptimeMillis() / 1000f
        val n = barCount.coerceIn(1, 64)
        val slot = width.toFloat() / n
        val bw = slot * 0.62f
        val h = height.toFloat()
        var moving = false
        val live = System.currentTimeMillis() - Fx.lastMeterAt < 500
        for (i in 0 until n) {
            val wave = 0.5f + 0.5f * sin(t * speed[i] + phase[i])
            val env = 0.45f + 0.55f * (0.5f + 0.5f * sin(t * 1.3f + i * 0.35f))
            val target = when {
                !active -> 0.06f
                live -> {
                    // real audio: bass on the left, highs on the right
                    val x = if (n > 1) i / (n - 1f) else 0f
                    val v = Fx.bass * (1f - x) * (1f - x) * 1.1f +
                        Fx.mid * 2f * x * (1f - x) * 1.4f +
                        Fx.high * x * x * 1.3f
                    (0.06f + 0.94f * (v * (0.85f + 0.3f * wave)).coerceIn(0f, 1f))
                }
                else -> 0.12f + 0.88f * wave * env
            }
            level[i] += (target - level[i]) * 0.18f
            if (abs(target - level[i]) > 0.01f) moving = true
            val barH = (h * level[i]).coerceAtLeast(bw)
            val x = i * slot + (slot - bw) / 2f
            canvas.drawRoundRect(x, h - barH, x + bw, h, bw / 2f, bw / 2f, paint)
        }
        if (active || moving) postInvalidateOnAnimation()
    }
}
