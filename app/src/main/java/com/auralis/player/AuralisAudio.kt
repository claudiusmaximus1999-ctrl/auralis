package com.auralis.player

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** Equalizer settings shared by both players, plus the live level meter for the visualizer. */
object Fx {
    val FREQS = floatArrayOf(31f, 63f, 125f, 250f, 500f, 1000f, 2000f, 4000f, 8000f, 16000f)

    @Volatile var eqOn = false
    val gains = FloatArray(10)          // dB, -12 .. +12
    @Volatile var version = 0

    // live meter written by the main player's processor (0..1)
    @Volatile var bass = 0f
    @Volatile var mid = 0f
    @Volatile var high = 0f
    @Volatile var level = 0f
    @Volatile var lastMeterAt = 0L

    fun setGain(band: Int, db: Float) {
        gains[band] = db.coerceIn(-12f, 12f)
        version++
    }

    fun setAll(values: FloatArray) {
        for (i in 0 until gains.size) gains[i] = values.getOrElse(i) { 0f }.coerceIn(-12f, 12f)
        version++
    }

    fun setOn(on: Boolean) {
        eqOn = on
        version++
    }

    /** id, then ten gains (31 Hz .. 16 kHz). */
    val presets: List<Pair<String, FloatArray>> = listOf(
        "custom" to FloatArray(10),
        "bass" to floatArrayOf(7f, 6f, 5f, 3f, 1f, 0f, 0f, 0f, 0f, 0f),
        "vocal" to floatArrayOf(-2f, -2f, -1f, 1f, 3f, 4f, 3f, 1f, 0f, -1f),
        "treble" to floatArrayOf(0f, 0f, 0f, 0f, 0f, 1f, 3f, 5f, 6f, 7f),
        "normal" to FloatArray(10),
        "pop" to floatArrayOf(-1f, 0f, 2f, 4f, 4f, 3f, 1f, 0f, -1f, -2f),
        "electronic" to floatArrayOf(5f, 4f, 1f, 0f, -2f, 2f, 1f, 2f, 4f, 5f),
        "metal" to floatArrayOf(4f, 3f, 0f, 2f, -2f, -1f, 2f, 4f, 5f, 4f),
        "rnb" to floatArrayOf(3f, 6f, 5f, 1f, -2f, -1f, 2f, 2f, 3f, 3f),
        "folk" to floatArrayOf(3f, 2f, 0f, 1f, 2f, 3f, 2f, 1f, 3f, 3f),
        "dance" to floatArrayOf(6f, 5f, 3f, 0f, 1f, 3f, 4f, 3f, 1f, 0f),
        "jazz" to floatArrayOf(3f, 2f, 1f, 2f, -2f, -2f, 0f, 1f, 2f, 3f),
        "classical" to floatArrayOf(4f, 3f, 2f, 1f, -1f, -1f, 0f, 2f, 3f, 4f),
        "latin" to floatArrayOf(3f, 1f, 0f, 0f, -2f, -2f, -2f, 0f, 3f, 5f)
    )
}

/**
 * Sits in every player's audio path. It can
 *  - apply the 5-band equalizer,
 *  - apply a high-pass filter used for the "bass swap" in AutoMix transitions,
 *  - measure bass / mid / high levels for the visualizer (main player only).
 */
class FxProcessor(private val meter: Boolean) : BaseAudioProcessor() {

    /** 0 = off. Set by the mix engine while two songs overlap. */
    @Volatile var highPassHz = 0f

    private var sr = 44100
    private var ch = 2
    private val stages = 11   // 10 EQ bands + 1 high-pass
    private val hpStage = 10
    private var b0 = FloatArray(stages)
    private var b1 = FloatArray(stages)
    private var b2 = FloatArray(stages)
    private var a1 = FloatArray(stages)
    private var a2 = FloatArray(stages)
    private var on = BooleanArray(stages)
    private var z1 = FloatArray(0)
    private var z2 = FloatArray(0)
    private var seenVersion = -1
    private var seenHp = -1f
    private var preGain = 1f
    private var anyStage = false

    // meter state
    private var lpBass = 0f
    private var lpHigh = 0f
    private var aBass = 0.02f
    private var aHigh = 0.3f

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT ||
            inputAudioFormat.channelCount < 1 || inputAudioFormat.channelCount > 8
        ) return AudioProcessor.AudioFormat.NOT_SET
        sr = inputAudioFormat.sampleRate
        ch = inputAudioFormat.channelCount
        z1 = FloatArray(stages * ch)
        z2 = FloatArray(stages * ch)
        aBass = (2.0 * PI * 180.0 / sr).let { (it / (1.0 + it)).toFloat() }
        aHigh = (2.0 * PI * 3000.0 / sr).let { (it / (1.0 + it)).toFloat() }
        seenVersion = -1
        seenHp = -1f
        return inputAudioFormat
    }

    override fun onFlush() {
        java.util.Arrays.fill(z1, 0f)
        java.util.Arrays.fill(z2, 0f)
        lpBass = 0f
        lpHigh = 0f
    }

    private fun updateCoefficients() {
        val ver = Fx.version
        val hp = highPassHz
        if (ver == seenVersion && hp == seenHp) return
        seenVersion = ver
        seenHp = hp
        var maxBoost = 0f
        for (i in 0 until 10) {
            val db = Fx.gains[i]
            val f = Fx.FREQS[i]
            val use = Fx.eqOn && abs(db) >= 0.05f && f < 0.45f * sr
            on[i] = use
            if (!use) continue
            if (db > maxBoost) maxBoost = db
            val amp = 10.0.pow(db / 40.0)
            val w0 = 2.0 * PI * f / sr
            val alpha = sin(w0) / (2.0 * 1.5)
            val c = cos(w0)
            val a0 = 1.0 + alpha / amp
            b0[i] = ((1.0 + alpha * amp) / a0).toFloat()
            b1[i] = ((-2.0 * c) / a0).toFloat()
            b2[i] = ((1.0 - alpha * amp) / a0).toFloat()
            a1[i] = ((-2.0 * c) / a0).toFloat()
            a2[i] = ((1.0 - alpha / amp) / a0).toFloat()
        }
        // 2nd order Butterworth high-pass
        if (hp > 25f && hp < 0.45f * sr) {
            on[hpStage] = true
            val w0 = 2.0 * PI * hp / sr
            val alpha = sin(w0) / (2.0 * 0.7071)
            val c = cos(w0)
            val a0 = 1.0 + alpha
            b0[hpStage] = (((1.0 + c) / 2.0) / a0).toFloat()
            b1[hpStage] = ((-(1.0 + c)) / a0).toFloat()
            b2[hpStage] = (((1.0 + c) / 2.0) / a0).toFloat()
            a1[hpStage] = ((-2.0 * c) / a0).toFloat()
            a2[hpStage] = ((1.0 - alpha) / a0).toFloat()
        } else {
            on[hpStage] = false
        }
        preGain = if (maxBoost > 0f) 10.0.pow(-0.6 * maxBoost / 20.0).toFloat() else 1f
        anyStage = false
        for (i in 0 until stages) if (on[i]) anyStage = true
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val size = inputBuffer.remaining()
        if (size == 0) return
        updateCoefficients()
        val out = replaceOutputBuffer(size)
        val frames = size / (2 * ch)
        var sumAll = 0.0
        var sumBass = 0.0
        var sumHigh = 0.0
        for (n in 0 until frames) {
            for (c in 0 until ch) {
                var x = inputBuffer.getShort().toFloat() / 32768f
                if (anyStage) {
                    x *= preGain
                    for (s in 0 until stages) {
                        if (!on[s]) continue
                        val k = s * ch + c
                        val y = b0[s] * x + z1[k]
                        z1[k] = b1[s] * x - a1[s] * y + z2[k]
                        z2[k] = b2[s] * x - a2[s] * y
                        x = y
                    }
                }
                if (meter && c == 0) {
                    lpBass += aBass * (x - lpBass)
                    lpHigh += aHigh * (x - lpHigh)
                    val hi = x - lpHigh
                    sumAll += (x * x).toDouble()
                    sumBass += (lpBass * lpBass).toDouble()
                    sumHigh += (hi * hi).toDouble()
                }
                var v = x * 32768f
                if (v > 32767f) v = 32767f else if (v < -32768f) v = -32768f
                out.putShort(v.toInt().toShort())
            }
        }
        // leftover bytes (should not happen) are copied untouched
        while (inputBuffer.hasRemaining()) out.put(inputBuffer.get())
        out.flip()
        if (meter && frames > 0) publishMeter(sumAll / frames, sumBass / frames, sumHigh / frames)
    }

    private fun publishMeter(all: Double, bass: Double, high: Double) {
        val rms = sqrt(all).toFloat()
        val b = (sqrt(bass).toFloat() * 3.2f).coerceIn(0f, 1f)
        val h = (sqrt(high).toFloat() * 5.0f).coerceIn(0f, 1f)
        val m = (rms * 2.6f).coerceIn(0f, 1f)
        // fast attack, slow release
        Fx.bass = max(b, Fx.bass * 0.88f)
        Fx.high = max(h, Fx.high * 0.84f)
        Fx.mid = max(m, Fx.mid * 0.9f)
        Fx.level = max(m, Fx.level * 0.9f)
        Fx.lastMeterAt = System.currentTimeMillis()
    }
}

/** Builds ExoPlayers whose audio goes through an [FxProcessor]. */
class FxRenderersFactory(ctx: Context, private val fx: FxProcessor) : DefaultRenderersFactory(ctx) {
    override fun buildAudioSink(
        context: Context,
        enableFloatOutput: Boolean,
        enableAudioTrackPlaybackParams: Boolean
    ): AudioSink? = DefaultAudioSink.Builder(context)
        .setEnableFloatOutput(enableFloatOutput)
        .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
        .setAudioProcessors(arrayOf<AudioProcessor>(fx))
        .build()
}
