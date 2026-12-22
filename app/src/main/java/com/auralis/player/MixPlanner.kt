package com.auralis.player

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong
import kotlin.random.Random

/**
 * One transition from song A (playing) into song B.
 * [tStartA]  position in A where B starts to fade in
 * [lengthMs] how long both overlap
 * [posB0]    position in B where B starts playing
 * [speedB]   playback speed of B while it blends in (tempo matching)
 * [gainA]/[gainB] volume levelling of the two songs (<= 1)
 */
class Plan(
    val tStartA: Long, val lengthMs: Long, val posB0: Long, val speedB: Float,
    val gainA: Float = 1f, val gainB: Float = 1f,
    /** Beats are lined up: song B is phase-locked to A's timeline before it becomes audible. */
    val synced: Boolean = false,
    /** Swap the bass from A to B in the middle of the blend (club-style). */
    val bassSwap: Boolean = false
)

object MixPlanner {

    /** The main player jumps to the next song this long before A's real end. */
    const val TAIL_GUARD = 450L

    fun plan(
        a: MixInfo?, b: MixInfo?,
        aDur: Long, bDur: Long,
        autoMix: Boolean, crossSec: Int,
        nowPos: Long, smartTrim: Boolean, beatMatch: Boolean,
        bId: Long = -1L
    ): Plan? {
        val aLimit = aDur - TAIL_GUARD
        if (aLimit <= nowPos + 400) return null
        val ovr = MixState.overrides[bId] ?: 0
        if (ovr == 1) return null           // this song: hard cut, no blend
        val useGain = autoMix || MixState.levelVolume
        val gAx = if (useGain && a != null && a.ok) a.gain else 1f
        val gBx = if (useGain && b != null && b.ok) b.gain else 1f

        if (!autoMix) {
            if (crossSec <= 0) return null
            var len = min(crossSec * 1000L, min(aDur, bDur) / 2)
            var start = aLimit - len
            if (start < nowPos + 300) {
                start = nowPos + 300
                len = aLimit - start
            }
            return if (len < 250) null else Plan(start, len, 0L, 1f, gAx, gBx)
        }

        // ---------- AutoMix ----------
        val gA = gAx
        val gB = gBx
        val aEnd = if (smartTrim && a != null && a.ok) min(a.outMs, aLimit) else aLimit
        val bStart = if (smartTrim && b != null && b.ok) b.startMs else 0L

        // how well do the two songs fit?
        val kd = if (a != null && b != null && a.ok && b.ok) MixAnalyzer.keyDistance(a.key, b.key) else 1.2f
        val clash = kd >= 2.9f
        val calmA = a != null && a.ok && a.energy < 0.35f
        val calmB = b != null && b.ok && b.energy < 0.35f

        var ratio = 1f
        val tempoOk = beatMatch && a != null && b != null && a.hasBeat && b.hasBeat
        if (tempoOk) {
            ratio = a!!.bpm / b!!.bpm
            if (ratio > 1.5f) ratio /= 2f else if (ratio < 0.67f) ratio *= 2f
        }

        var len: Long
        var synced = false
        var swap = false
        var speed = 1f
        var posB0 = bStart
        var start: Long

        if (tempoOk && ratio in 0.92f..1.08f) {
            // ---- beat-matched blend on bar lines ----
            val period = a!!.periodMs.toDouble()
            val bar = 4 * period
            val barsWanted = when {
                ovr == 2 -> if (bar * 8 <= 15_000.0) 8 else 4
                clash -> 1
                calmA || calmB -> 2
                else -> if (bar * 4 <= 10_500.0) 4 else 2
            }
            val want = (barsWanted * bar).roundToLong().coerceIn(2500L, 12_000L)
            val target = (aEnd - want).toDouble()
            val k = floor((target - a.endBarMs) / bar)
            start = (a.endBarMs + k * bar).toLong()
            posB0 = b!!.startBarMs.toLong()
            speed = ratio
            len = aEnd - start
            // keep the blend a whole number of bars when we can
            val bars = max(1.0, Math.round(len / bar).toDouble())
            len = (bars * bar).toLong()
            len = min(len, 14_000L)
            start = aEnd - len
            // snap back onto the bar grid
            val k2 = Math.round((start - a.endBarMs) / bar)
            start = (a.endBarMs + k2 * bar).toLong()
            len = max(1500L, aEnd - start)
            synced = true
            swap = !clash && !calmA && !calmB && a.energy >= 0.4f && b.energy >= 0.4f
        } else {
            // ---- smooth equal-power blend, shaped by the songs ----
            len = when {
                ovr == 2 -> 12_000L
                clash -> 3000L
                calmA && calmB -> 7000L
                else -> 5000L
            }
            if (smartTrim && a != null && a.ok && a.endMs - a.outMs > 1500) {
                // A is already fading out: ride its tail
                len = max(len, min(8000L, a.endMs - a.outMs + 2500L))
            }
            start = aEnd - len
            // a long quiet intro of B: let its body arrive in the middle of the blend
            if (smartTrim && b != null && b.ok && b.inMs > b.startMs) {
                posB0 = (b.inMs - len / 2).coerceIn(b.startMs, b.inMs)
            }
        }

        len = min(len, 14_000L)
        len = min(len, max(300L, bDur - posB0 - 2000L))
        if (start + len > aLimit) {
            len = max(250L, aLimit - start)
        }
        if (start < nowPos + 800) {
            start = nowPos + 800
            len = max(250L, min(len, aEnd - start))
            speed = 1f      // beat alignment no longer possible
            posB0 = bStart
            synced = false
            swap = false
        }
        if (len < 250) {
            len = 250
            start = max(nowPos + 300, aLimit - len)
        }
        if (len < 4000L) swap = false
        return Plan(start, len, posB0.coerceAtLeast(0L), speed, gA, gB, synced, swap)
    }

    // ---------------- smart order ----------------

    /** Cost of playing [b] right after [a] (symmetric). Lower = nicer transition. */
    private fun cost(a: MixInfo?, b: MixInfo?): Float {
        val tempo = if (a == null || b == null || !a.hasBeat || !b.hasBeat) 0.8f else {
            val hi = max(a.bpm, b.bpm)
            val lo = min(a.bpm, b.bpm)
            var r = hi / lo
            if (r > 1.5f) r /= 2f
            abs(ln(r)) * 6f
        }
        val key = if (a == null || b == null) 0.5f else MixAnalyzer.keyDistance(a.key, b.key) * 0.35f
        val energy = if (a == null || b == null) 0.3f else abs(a.energy - b.energy) * 1.2f
        return tempo + key + energy
    }

    /** Smart order for AutoMix: close tempo, compatible key, smooth energy. */
    fun smartOrder(tracks: List<Track>, arc: Boolean = false): List<Track> {
        val n = tracks.size
        if (n < 3) return tracks.shuffled()
        val infos = tracks.map { MixAnalyzer.get(it.id) }
        val seed = Random.nextInt()
        fun noise(i: Int, j: Int): Float {
            val lo = min(i, j)
            val hi = max(i, j)
            val h = (lo * 73856093) xor (hi * 19349663) xor seed
            return ((h and 0xFFFF) / 65535f) * 0.25f
        }
        val useMatrix = n <= 500
        val m = if (useMatrix) Array(n) { FloatArray(n) } else null
        if (m != null) {
            for (i in 0 until n) for (j in i + 1 until n) {
                val c = cost(infos[i], infos[j]) + noise(i, j)
                m[i][j] = c
                m[j][i] = c
            }
        }
        fun c(i: Int, j: Int): Float = if (m != null) m[i][j] else cost(infos[i], infos[j]) + noise(i, j)

        // greedy walk from a random start (in arc mode: start calm, climb, peak, come down)
        val order = IntArray(n)
        val used = BooleanArray(n)
        fun arcTarget(step: Int): Float {
            val t = step / (n - 1).toFloat()
            return (0.18f + 0.72f * kotlin.math.sin(Math.PI * t.toDouble()).toFloat()).coerceIn(0f, 1f)
        }
        fun eOf(i: Int): Float = infos[i]?.energy ?: 0.5f
        var cur = if (arc) {
            var bi = 0
            var bd = Float.MAX_VALUE
            for (i in 0 until n) {
                val d = abs(eOf(i) - arcTarget(0)) + Random.nextFloat() * 0.15f
                if (d < bd) {
                    bd = d
                    bi = i
                }
            }
            bi
        } else Random.nextInt(n)
        order[0] = cur
        used[cur] = true
        for (step in 1 until n) {
            var best = -1
            var bestCost = Float.MAX_VALUE
            for (j in 0 until n) {
                if (used[j]) continue
                var cc = c(cur, j)
                if (arc) cc += 2.5f * abs(eOf(j) - arcTarget(step))
                if (cc < bestCost) {
                    bestCost = cc
                    best = j
                }
            }
            order[step] = best
            used[best] = true
            cur = best
        }

        // 2-opt clean-up (keeps the first song)
        if (n <= 300 && !arc) {
            var pass = 0
            var improved = true
            while (improved && pass < 25) {
                improved = false
                pass++
                for (i in 1 until n - 1) {
                    for (j in i + 1 until n) {
                        val pa = order[i - 1]
                        val pb = order[i]
                        val pc = order[j]
                        val before: Float
                        val after: Float
                        if (j + 1 < n) {
                            val pd = order[j + 1]
                            before = c(pa, pb) + c(pc, pd)
                            after = c(pa, pc) + c(pb, pd)
                        } else {
                            before = c(pa, pb)
                            after = c(pa, pc)
                        }
                        if (after + 1e-4f < before) {
                            var l = i
                            var r = j
                            while (l < r) {
                                val t = order[l]
                                order[l] = order[r]
                                order[r] = t
                                l++
                                r--
                            }
                            improved = true
                        }
                    }
                }
            }
        }
        return order.map { tracks[it] }
    }
}
