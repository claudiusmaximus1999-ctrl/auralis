package com.auralis.player

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import java.io.File
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Listens to every song once, on the phone (no internet needed), and remembers:
 * where the music really starts/ends, silent gaps, talking-only intros/outros,
 * the tempo (BPM) and where the beats fall. Results are cached on disk.
 */
object MixAnalyzer {

    private const val CACHE_FILE = "mix_cache_v1.json"
    private const val MAX_FRAMES = 90_000   // 15 minutes at 100 frames per second

    private lateinit var appCtx: Context
    private var inited = false
    private val cache = ConcurrentHashMap<Long, MixInfo>()
    private val queued = ConcurrentHashMap.newKeySet<Long>()
    private val main = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "mix-analyzer").apply { priority = Thread.MIN_PRIORITY }
    }

    @Volatile var total = 0
        private set
    @Volatile var done = 0
        private set

    /** Called on the main thread whenever one more song has been analysed. */
    @Volatile var onProgress: (() -> Unit)? = null

    @Synchronized
    fun init(ctx: Context) {
        if (inited) return
        appCtx = ctx.applicationContext
        loadCache()
        inited = true
    }

    fun get(id: Long): MixInfo? = cache[id]

    fun analyzedCount(tracks: List<Track>): Int =
        tracks.count { val i = cache[it.id]; i != null && i.durationMs == it.durationMs }

    /** Queue every song that has not been analysed yet (or changed). */
    fun enqueue(tracks: List<Track>) {
        if (!inited) return
        for (t in tracks) {
            val c = cache[t.id]
            if (c != null && c.durationMs == t.durationMs) continue
            if (!queued.add(t.id)) continue
            total++
            executor.execute {
                try {
                    cache[t.id] = analyze(appCtx, t)
                } catch (e: Throwable) {
                    cache[t.id] = MixInfo.failed(t.id, t.durationMs)
                } finally {
                    queued.remove(t.id)
                    done++
                    if (queued.isEmpty()) {
                        saveCache()
                        total = 0
                        done = 0
                    } else if (done % 8 == 0) {
                        saveCache()
                    }
                    main.post { onProgress?.invoke() }
                }
            }
        }
    }

    // ---------------- cache ----------------

    private fun loadCache() {
        try {
            val f = File(appCtx.filesDir, CACHE_FILE)
            if (!f.exists()) return
            val arr = JSONArray(f.readText())
            for (i in 0 until arr.length()) {
                val info = MixInfo.fromJson(arr.getJSONObject(i))
                cache[info.id] = info
            }
        } catch (e: Exception) {
            // unreadable cache: start over
        }
    }

    @Synchronized
    private fun saveCache() {
        try {
            val arr = JSONArray()
            cache.values.forEach { arr.put(it.toJson()) }
            File(appCtx.filesDir, CACHE_FILE).writeText(arr.toString())
        } catch (e: Exception) {
            // ignore
        }
    }

    // ---------------- decoding ----------------

    /** Turns raw audio into two "loudness" curves with 100 values per second. */
    private class Envelope {
        var rms = FloatArray(4096)
        var low = FloatArray(4096)
        var size = 0
        private var hop = 441
        private var alpha = 0.1f
        private var lp = 0f
        private var sumSq = 0.0
        private var sumLow = 0.0
        private var n = 0

        fun setRate(sampleRate: Int) {
            hop = max(1, sampleRate / 100)
            val w = 2.0 * Math.PI * 150.0 / sampleRate
            alpha = (w / (1.0 + w)).toFloat()
        }

        fun add(x: Float) {
            lp += alpha * (x - lp)
            sumSq += (x * x).toDouble()
            sumLow += (lp * lp).toDouble()
            n++
            if (n >= hop) {
                if (size == rms.size) {
                    rms = rms.copyOf(size * 2)
                    low = low.copyOf(size * 2)
                }
                rms[size] = sqrt(sumSq / n).toFloat()
                low[size] = sqrt(sumLow / n).toFloat()
                size++
                sumSq = 0.0
                sumLow = 0.0
                n = 0
            }
        }
    }

    private fun analyze(ctx: Context, t: Track): MixInfo {
        val ex = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            ex.setDataSource(ctx, t.uri, null)
            var idx = -1
            var fmt: MediaFormat? = null
            for (i in 0 until ex.trackCount) {
                val f = ex.getTrackFormat(i)
                val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    idx = i
                    fmt = f
                    break
                }
            }
            if (idx < 0 || fmt == null) return MixInfo.failed(t.id, t.durationMs)
            ex.selectTrack(idx)
            val dec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
            codec = dec
            dec.configure(fmt, null, null, 0)
            dec.start()

            var channels = if (fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 2
            var pcmFloat = false
            val env = Envelope()
            env.setRate(if (fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE) else 44100)

            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var stalls = 0
            while (!outputDone && env.size < MAX_FRAMES) {
                if (!inputDone) {
                    val ii = dec.dequeueInputBuffer(5_000)
                    if (ii >= 0) {
                        val buf = dec.getInputBuffer(ii)
                        val size = if (buf != null) ex.readSampleData(buf, 0) else -1
                        if (size < 0) {
                            dec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            dec.queueInputBuffer(ii, 0, size, ex.sampleTime, 0)
                            ex.advance()
                        }
                    }
                }
                val oi = dec.dequeueOutputBuffer(info, 5_000)
                if (oi >= 0) {
                    stalls = 0
                    val out = dec.getOutputBuffer(oi)
                    if (out != null && info.size > 0) {
                        out.position(info.offset)
                        out.limit(info.offset + info.size)
                        out.order(ByteOrder.nativeOrder())
                        if (pcmFloat) {
                            val fb = out.asFloatBuffer()
                            while (fb.remaining() >= channels) {
                                var s = 0f
                                for (c in 0 until channels) s += fb.get()
                                env.add(s / channels)
                            }
                        } else {
                            val sb = out.asShortBuffer()
                            while (sb.remaining() >= channels) {
                                var s = 0f
                                for (c in 0 until channels) s += sb.get()
                                env.add(s / channels / 32768f)
                            }
                        }
                    }
                    dec.releaseOutputBuffer(oi, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                } else if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val of = dec.outputFormat
                    if (of.containsKey(MediaFormat.KEY_SAMPLE_RATE)) env.setRate(of.getInteger(MediaFormat.KEY_SAMPLE_RATE))
                    if (of.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) channels = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    pcmFloat = of.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                        of.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                } else if (oi == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    stalls++
                    if (stalls > 600) break
                }
            }
            return compute(t, env.rms.copyOf(env.size), env.low.copyOf(env.size), env.size >= MAX_FRAMES - 5)
        } catch (e: Exception) {
            return MixInfo.failed(t.id, t.durationMs)
        } finally {
            try { codec?.stop() } catch (e: Exception) { }
            try { codec?.release() } catch (e: Exception) { }
            try { ex.release() } catch (e: Exception) { }
        }
    }

    // ---------------- analysis ----------------

    private fun compute(t: Track, rms: FloatArray, low: FloatArray, truncated: Boolean): MixInfo {
        val n = rms.size
        if (n < 500) return MixInfo.failed(t.id, t.durationMs)

        val sorted = rms.copyOf()
        sorted.sort()
        val ref = sorted[(n * 0.9f).toInt().coerceIn(0, n - 1)]
        if (ref < 0.002f) return MixInfo.failed(t.id, t.durationMs)
        val thr = max(0.003f, 0.02f * ref)

        // 1) first and last moment with real sound
        var s = 0
        while (s < n - 40 && !soundAhead(rms, s, thr)) s++
        var e = n - 1
        if (!truncated) {
            while (e > s + 40 && !soundBehind(rms, e, thr)) e--
        }
        val lengthMs = n * 10L
        var startMs = s * 10L
        var endMs = if (truncated) t.durationMs else min(min((e + 30) * 10L, lengthMs), t.durationMs)
        if (endMs <= startMs + 5000) return MixInfo.failed(t.id, t.durationMs)
        val silenceStart = startMs
        val silenceEnd = endMs

        // 2) onset curve (kicks / drums), used for talking detection and tempo
        val onset = FloatArray(n)
        for (i in 1 until n) onset[i] = max(0f, low[i] - low[i - 1])
        removeLocalMean(onset, 50)

        // 3) talking-only intro / outro (conservative heuristic)
        var w = s
        var run = 0
        while (w + 400 <= min(n, s + 4500) && speechLike(rms, low, onset, w, thr)) {
            run++
            w += 400
        }
        if (run >= 2) startMs = max(startMs, w * 10L)
        if (!truncated) {
            var w2 = e - 400
            var run2 = 0
            while (w2 >= max(s, e - 4500) && speechLike(rms, low, onset, w2, thr)) {
                run2++
                w2 -= 400
            }
            if (run2 >= 2) endMs = min(endMs, (w2 + 400) * 10L)
        }
        // never cut away more than 40% of the song
        if ((endMs - startMs) < 0.6 * (silenceEnd - silenceStart)) {
            startMs = silenceStart
            endMs = silenceEnd
        }

        // 4) long silent gaps in the middle
        val skips = ArrayList<LongArray>()
        var i = s
        val eLimit = if (truncated) n - 1 else e
        while (i < eLimit) {
            if (rms[i] < thr) {
                var j = i
                while (j < eLimit && rms[j] < thr) j++
                if (j - i >= 300) {
                    val a = (i + 25) * 10L
                    val b = (j - 5) * 10L
                    if (b - a >= 1500 && a > startMs && b < endMs) skips.add(longArrayOf(a, b))
                }
                i = j
            } else {
                i++
            }
        }

        // 5) tempo
        val a0 = (startMs / 10).toInt().coerceIn(0, n - 1)
        val a1 = min(min((endMs / 10).toInt(), n), a0 + 12_000)
        var bpm = 0f
        var periodFrames = 0f
        if (a1 - a0 > 1500) {
            val len = a1 - a0
            var ac0 = 0.0
            for (k in 0 until len) ac0 += (onset[a0 + k] * onset[a0 + k]).toDouble()
            ac0 /= len
            if (ac0 > 1e-12) {
                val minLag = 30
                val maxLag = 100
                val ac = DoubleArray(maxLag + 2)
                for (lag in minLag - 1..maxLag + 1) {
                    var sum = 0.0
                    for (k in 0 until len - lag) sum += (onset[a0 + k] * onset[a0 + k + lag]).toDouble()
                    ac[lag] = sum / (len - lag)
                }
                var best = -1.0
                var bestLag = 0
                for (lag in minLag..maxLag) {
                    val b = 6000.0 / lag
                    val oct = ln(b / 120.0) / ln(2.0) / 0.9
                    val score = ac[lag] * exp(-0.5 * oct * oct)
                    if (score > best) {
                        best = score
                        bestLag = lag
                    }
                }
                val conf = ac[bestLag] / ac0
                if (bestLag > 0 && conf > 0.12) {
                    val y1 = ac[bestLag - 1]
                    val y2 = ac[bestLag]
                    val y3 = ac[bestLag + 1]
                    val denom = y1 - 2 * y2 + y3
                    val delta = if (abs(denom) > 1e-15) (0.5 * (y1 - y3) / denom).coerceIn(-0.5, 0.5) else 0.0
                    periodFrames = (bestLag + delta).toFloat()
                    bpm = 6000f / periodFrames
                }
            }
        }

        var startBeat = 0f
        var endBeat = 0f
        if (bpm > 0f && periodFrames > 0f) {
            val ws = a0
            val f0 = beatFrame(onset, ws, min(n, ws + 3000), periodFrames)
            val k = Math.ceil(((startMs / 10.0) - f0) / periodFrames).toInt()
            startBeat = (f0 + k * periodFrames) * 10f
            val we = max(0, min(n, (endMs / 10).toInt()) - 3000)
            val fe = beatFrame(onset, we, min(n, we + 3000), periodFrames)
            endBeat = fe * 10f
        }

        return MixInfo(
            t.id, t.durationMs, true, startMs, endMs,
            if (bpm > 0f) bpm else 0f, periodFrames * 10f, startBeat, endBeat, skips
        )
    }

    private fun soundAhead(rms: FloatArray, i: Int, thr: Float): Boolean {
        var c = 0
        val end = min(rms.size, i + 30)
        for (k in i until end) if (rms[k] > thr) c++
        return c >= 24
    }

    private fun soundBehind(rms: FloatArray, i: Int, thr: Float): Boolean {
        var c = 0
        val from = max(0, i - 29)
        for (k in from..i) if (rms[k] > thr) c++
        return c >= 24
    }

    private fun removeLocalMean(x: FloatArray, win: Int) {
        val n = x.size
        val cum = DoubleArray(n + 1)
        for (i in 0 until n) cum[i + 1] = cum[i] + x[i]
        val out = FloatArray(n)
        for (i in 0 until n) {
            val a = max(0, i - win)
            val b = min(n, i + win + 1)
            val mean = (cum[b] - cum[a]) / (b - a)
            out[i] = max(0f, x[i] - mean.toFloat())
        }
        System.arraycopy(out, 0, x, 0, n)
    }

    /** Speech: many quiet gaps between syllables and no steady beat. */
    private fun speechLike(rms: FloatArray, low: FloatArray, onset: FloatArray, from: Int, thr: Float): Boolean {
        val size = 400
        if (from < 0 || from + size > rms.size) return false
        var sum = 0f
        for (i in from until from + size) sum += rms[i]
        val mean = sum / size
        if (mean < thr * 2) return false
        var quiet = 0
        for (i in from until from + size) if (rms[i] < 0.4f * mean) quiet++
        val quietRatio = quiet / size.toFloat()
        if (quietRatio <= 0.30f) return false
        // beat strength inside this window
        var ac0 = 0.0
        for (i in from until from + size) ac0 += (onset[i] * onset[i]).toDouble()
        if (ac0 <= 1e-12) return true
        var best = 0.0
        for (lag in 30..100) {
            var sum2 = 0.0
            for (i in from until from + size - lag) sum2 += (onset[i] * onset[i + lag]).toDouble()
            if (sum2 > best) best = sum2
        }
        return (best / ac0) < 0.28
    }

    /** Frame index of a beat inside [w0, w1) for a beat period given in frames. */
    private fun beatFrame(onset: FloatArray, w0: Int, w1: Int, period: Float): Float {
        val p = period.roundToInt().coerceAtLeast(1)
        var bestPhase = 0
        var bestScore = -1f
        for (ph in 0 until p) {
            var score = 0f
            var k = 0
            while (true) {
                val idx = (w0 + ph + k * period).toInt()
                if (idx >= w1 || idx >= onset.size) break
                score += onset[idx]
                k++
            }
            if (score > bestScore) {
                bestScore = score
                bestPhase = ph
            }
        }
        return (w0 + bestPhase).toFloat()
    }
}
