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
 */
class Plan(val tStartA: Long, val lengthMs: Long, val posB0: Long, val speedB: Float)

object MixPlanner {

    /** The main player jumps to the next song this long before A's real end. */
    const val TAIL_GUARD = 450L

    fun plan(
        a: MixInfo?, b: MixInfo?,
        aDur: Long, bDur: Long,
        autoMix: Boolean, crossSec: Int,
        nowPos: Long, smartTrim: Boolean, beatMatch: Boolean
    ): Plan? {
        val aLimit = aDur - TAIL_GUARD
        if (aLimit <= nowPos + 400) return null

        if (!autoMix) {
            if (crossSec <= 0) return null
            var len = min(crossSec * 1000L, min(aDur, bDur) / 2)
            var start = aLimit - len
            if (start < nowPos + 300) {
                start = nowPos + 300
                len = aLimit - start
            }
            return if (len < 250) null else Plan(start, len, 0L, 1f)
        }

        // ---------- AutoMix ----------
        val aEnd = if (smartTrim && a != null && a.ok) min(a.endMs, aLimit) else aLimit
        val bStart = if (smartTrim && b != null && b.ok) b.startMs else 0L

        var len = 5000L
        var speed = 1f
        var posB0 = bStart
        var start: Long

        val tempoOk = beatMatch && a != null && b != null && a.hasBeat && b.hasBeat
        var ratio = 1f
        if (tempoOk) {
            ratio = a!!.bpm / b!!.bpm
            if (ratio > 1.5f) ratio /= 2f else if (ratio < 0.67f) ratio *= 2f
        }
        if (tempoOk && ratio in 0.93f..1.07f) {
            val period = a!!.periodMs.toDouble()
            val beats = (6000.0 / period).coerceIn(4.0, 16.0).roundToLong()
            len = (beats * period).toLong().coerceIn(4000L, 9000L)
            // fade starts exactly on one of A's beats
            val target = (aEnd - len).toDouble()
            val k = floor((target - a.endBeatMs) / period)
            start = (a.endBeatMs + k * period).toLong()
            posB0 = b!!.startBeatMs.toLong()
            speed = ratio
            len = aEnd - start
        } else {
            start = aEnd - len
        }

        len = min(len, 12_000L)
        len = min(len, max(300L, bDur - posB0 - 2000L))
        start = aEnd - len
        if (start < nowPos + 800) {
            start = nowPos + 800
            len = aEnd - start
            speed = 1f      // beat alignment no longer possible
            posB0 = bStart
        }
        if (len < 250) {
            len = 250
            start = max(nowPos + 300, aLimit - len)
        }
        return Plan(start, len, posB0.coerceAtLeast(0L), speed)
    }

    /** Smart order for AutoMix: each next song is the one whose tempo is closest. */
    fun smartOrder(tracks: List<Track>): List<Track> {
        if (tracks.size < 3) return tracks.shuffled()
        val remaining = tracks.toMutableList()
        val out = ArrayList<Track>(tracks.size)
        var cur = remaining.removeAt(Random.nextInt(remaining.size))
        out.add(cur)
        while (remaining.isNotEmpty()) {
            val ci = MixAnalyzer.get(cur.id)
            var bestIdx = 0
            var bestCost = Float.MAX_VALUE
            for (i in remaining.indices) {
                val c = cost(ci, MixAnalyzer.get(remaining[i].id)) + Random.nextFloat() * 0.1f
                if (c < bestCost) {
                    bestCost = c
                    bestIdx = i
                }
            }
            cur = remaining.removeAt(bestIdx)
            out.add(cur)
        }
        return out
    }

    private fun cost(a: MixInfo?, b: MixInfo?): Float {
        if (a == null || b == null || !a.hasBeat || !b.hasBeat) return 0.6f
        var r = a.bpm / b.bpm
        if (r > 1.5f) r /= 2f else if (r < 0.67f) r *= 2f
        return abs(ln(r)) * 5f
    }
}
