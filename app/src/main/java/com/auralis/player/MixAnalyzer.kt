package com.auralis.player

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import org.json.JSONArray
import java.io.File
import java.nio.ByteOrder
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Listens to every song once, on the phone (no internet needed), and remembers:
 * where the music really starts/ends, silent gaps, talking-only intros/outros,
 * tempo, beat and bar positions, musical key, loudness and energy.
 * Several songs are analysed in parallel; the songs about to play jump the queue.
 * Results are cached on disk.
 */
object MixAnalyzer {

    private const val CACHE_FILE = "mix_cache_v2.json"
    private const val MAX_FRAMES = 72_000   // 12 minutes at 100 frames per second

    private class Job(val id: Long, val uri: Uri, val durationMs: Long)

    private lateinit var appCtx: Context
    private var inited = false
    private val cache = ConcurrentHashMap<Long, MixInfo>()
    private val main = Handler(Looper.getMainLooper())

    private val pending = LinkedBlockingDeque<Job>()
    private val jobs = ConcurrentHashMap<Long, Job>()                // queued or running
    private val inFlight = ConcurrentHashMap<Long, Float>()          // 0..1 for running songs
    private var workersStarted = false
    @Volatile private var lastNotify = 0L
    @Volatile private var lastSave = 0L

    /** Called on the main thread while songs are being analysed. */
    @Volatile var onProgress: (() -> Unit)? = null

    val busy: Boolean get() = jobs.isNotEmpty()

    @Synchronized
    fun init(ctx: Context) {
        if (inited) return
        appCtx = ctx.applicationContext
        loadCache()
        inited = true
        startWorkers()
    }

    fun get(id: Long): MixInfo? = cache[id]

    fun isDone(t: Track): Boolean {
        val i = cache[t.id]
        return i != null && i.durationMs == t.durationMs
    }

    fun analyzedCount(tracks: List<Track>): Int = tracks.count { isDone(it) }

    /** 0..1 for the given songs; running songs count by how far they are. */
    fun progressOf(tracks: List<Track>): Float {
        if (tracks.isEmpty()) return 1f
        var sum = 0f
        for (t in tracks) sum += if (isDone(t)) 1f else (inFlight[t.id] ?: 0f)
        return (sum / tracks.size).coerceIn(0f, 1f)
    }

    /** Queue songs that have not been analysed yet. [front] = they go first. */
    fun enqueue(tracks: List<Track>, front: Boolean = false) {
        for (t in (if (front) tracks.asReversed() else tracks)) enqueueOne(t.id, t.uri, t.durationMs, front)
    }

    /** Same for a single song known only by id / uri (used by the player service). */
    fun ensure(id: Long, uri: Uri, durationMs: Long, front: Boolean = true) {
        enqueueOne(id, uri, durationMs, front)
    }

    private fun enqueueOne(id: Long, uri: Uri, durationMs: Long, front: Boolean) {
        if (!inited) return
        val c = cache[id]
        if (c != null && c.durationMs == durationMs) return
        val existing = jobs[id]
        if (existing != null) {
            if (front && pending.remove(existing)) pending.addFirst(existing)
            return
        }
        val job = Job(id, uri, durationMs)
        jobs[id] = job
        if (front) pending.addFirst(job) else pending.addLast(job)
        notifyProgress(force = true)
    }

    private fun startWorkers() {
        if (workersStarted) return
        workersStarted = true
        val n = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 3)
        for (w in 0 until n) {
            val th = Thread({ workerLoop() }, "mix-analyzer-$w")
            th.isDaemon = true
            th.start()
        }
    }

    private fun workerLoop() {
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_LESS_FAVORABLE)
        } catch (e: Exception) { }
        while (true) {
            val j = try { pending.takeFirst() } catch (e: InterruptedException) { return }
            inFlight[j.id] = 0f
            try {
                cache[j.id] = analyze(appCtx, j)
            } catch (e: Throwable) {
                cache[j.id] = MixInfo.failed(j.id, j.durationMs)
            } finally {
                inFlight.remove(j.id)
                jobs.remove(j.id)
                val now = SystemClock.elapsedRealtime()
                if (jobs.isEmpty() || now - lastSave > 5000) {
                    lastSave = now
                    saveCache()
                }
                notifyProgress(force = true)
            }
        }
    }

    private fun notifyProgress(force: Boolean) {
        val now = SystemClock.elapsedRealtime()
        if (!force && now - lastNotify < 120) return
        lastNotify = now
        main.post { onProgress?.invoke() }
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
        try { File(appCtx.filesDir, "mix_cache_v1.json").delete() } catch (e: Exception) { }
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

    /** Turns raw audio into loudness curves (100 values per second) and a short key sample. */
    private class Envelope(val durationMs: Long) {
        var rms = FloatArray(4096)
        var low = FloatArray(4096)
        var hi = FloatArray(4096)
        var size = 0
        private var sr = 0
        private var hop = 441
        private var aLow = 0.1f
        private var aMid = 0.4f
        private var lpLow = 0f
        private var lpMid = 0f
        private var sumSq = 0.0
        private var sumLow = 0.0
        private var sumHi = 0.0
        private var n = 0

        // sample for key detection (about 60 s from the middle, down-sampled to ~11 kHz)
        var keyBuf: FloatArray? = null
        var keyN = 0
        var keyRate = 11025
        private var dec = 4
        private var decAcc = 0f
        private var decCount = 0
        private var decIndex = 0L
        private var keyFrom = 0L

        fun setRate(sampleRate: Int) {
            if (sampleRate <= 0 || sampleRate == sr) return
            sr = sampleRate
            hop = max(1, sampleRate / 100)
            val wl = 2.0 * Math.PI * 150.0 / sampleRate
            aLow = (wl / (1.0 + wl)).toFloat()
            val wm = 2.0 * Math.PI * 1800.0 / sampleRate
            aMid = (wm / (1.0 + wm)).toFloat()
            dec = max(1, (sampleRate / 11025.0).roundToInt())
            keyRate = sampleRate / dec
            val len = 60 * keyRate
            keyBuf = FloatArray(len)
            keyN = 0
            decIndex = 0L
            decCount = 0
            decAcc = 0f
            val midMs = if (durationMs > 80_000) durationMs / 2 - 30_000 else 0L
            keyFrom = midMs * keyRate / 1000
        }

        fun add(x: Float) {
            lpLow += aLow * (x - lpLow)
            lpMid += aMid * (x - lpMid)
            val h = x - lpMid
            sumSq += (x * x).toDouble()
            sumLow += (lpLow * lpLow).toDouble()
            sumHi += (h * h).toDouble()
            n++
            if (n >= hop) {
                if (size == rms.size) {
                    rms = rms.copyOf(size * 2)
                    low = low.copyOf(size * 2)
                    hi = hi.copyOf(size * 2)
                }
                rms[size] = sqrt(sumSq / n).toFloat()
                low[size] = sqrt(sumLow / n).toFloat()
                hi[size] = sqrt(sumHi / n).toFloat()
                size++
                sumSq = 0.0
                sumLow = 0.0
                sumHi = 0.0
                n = 0
            }
            decAcc += x
            decCount++
            if (decCount >= dec) {
                val buf = keyBuf
                if (buf != null && decIndex >= keyFrom && keyN < buf.size) {
                    buf[keyN++] = decAcc / decCount
                }
                decIndex++
                decAcc = 0f
                decCount = 0
            }
        }
    }

    private fun analyze(ctx: Context, job: Job): MixInfo {
        val ex = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            ex.setDataSource(ctx, job.uri, null)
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
            if (idx < 0 || fmt == null) return MixInfo.failed(job.id, job.durationMs)
            ex.selectTrack(idx)
            val dec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
            codec = dec
            dec.configure(fmt, null, null, 0)
            dec.start()

            var channels = if (fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 2
            if (channels < 1) channels = 1
            var pcmFloat = false
            val env = Envelope(job.durationMs)
            env.setRate(if (fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE) else 44100)

            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var stalls = 0
            var shorts = ShortArray(8192)
            var floats = FloatArray(8192)
            var loops = 0
            val durUs = max(1L, job.durationMs * 1000L)
            while (!outputDone && env.size < MAX_FRAMES) {
                // feed the decoder as much as it accepts
                var fed = 0
                while (!inputDone && fed < 6) {
                    val ii = dec.dequeueInputBuffer(0)
                    if (ii < 0) break
                    val buf = dec.getInputBuffer(ii)
                    val size = if (buf != null) ex.readSampleData(buf, 0) else -1
                    if (size < 0) {
                        dec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        dec.queueInputBuffer(ii, 0, size, ex.sampleTime, 0)
                        ex.advance()
                    }
                    fed++
                }
                val oi = dec.dequeueOutputBuffer(info, if (inputDone) 10_000 else 2_000)
                if (oi >= 0) {
                    stalls = 0
                    val out = dec.getOutputBuffer(oi)
                    if (out != null && info.size > 0) {
                        out.position(info.offset)
                        out.limit(info.offset + info.size)
                        out.order(ByteOrder.nativeOrder())
                        if (pcmFloat) {
                            val fb = out.asFloatBuffer()
                            if (floats.size < fb.remaining()) floats = FloatArray(fb.remaining())
                            val cnt = fb.remaining()
                            fb.get(floats, 0, cnt)
                            var k = 0
                            while (k + channels <= cnt) {
                                var s = 0f
                                for (c in 0 until channels) s += floats[k + c]
                                env.add(s / channels)
                                k += channels
                            }
                        } else {
                            val sb = out.asShortBuffer()
                            if (shorts.size < sb.remaining()) shorts = ShortArray(sb.remaining())
                            val cnt = sb.remaining()
                            sb.get(shorts, 0, cnt)
                            var k = 0
                            while (k + channels <= cnt) {
                                var s = 0
                                for (c in 0 until channels) s += shorts[k + c].toInt()
                                env.add(s / (channels * 32768f))
                                k += channels
                            }
                        }
                    }
                    dec.releaseOutputBuffer(oi, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                    loops++
                    if (loops % 12 == 0) {
                        inFlight[job.id] = (info.presentationTimeUs.toFloat() / durUs).coerceIn(0f, 0.98f)
                        notifyProgress(force = false)
                    }
                } else if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val of = dec.outputFormat
                    if (of.containsKey(MediaFormat.KEY_SAMPLE_RATE)) env.setRate(of.getInteger(MediaFormat.KEY_SAMPLE_RATE))
                    if (of.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) channels = max(1, of.getInteger(MediaFormat.KEY_CHANNEL_COUNT))
                    pcmFloat = of.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                        of.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                } else if (oi == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    stalls++
                    if (stalls > 1500) break
                }
            }
            inFlight[job.id] = 0.99f
            return compute(job, env, env.size >= MAX_FRAMES - 5)
        } catch (e: Exception) {
            return MixInfo.failed(job.id, job.durationMs)
        } finally {
            try { codec?.stop() } catch (e: Exception) { }
            try { codec?.release() } catch (e: Exception) { }
            try { ex.release() } catch (e: Exception) { }
        }
    }

    // ---------------- analysis ----------------

    private fun compute(job: Job, env: Envelope, truncated: Boolean): MixInfo {
        val n = env.size
        val id = job.id
        val dur = job.durationMs
        if (n < 500) return MixInfo.failed(id, dur)
        val rms = env.rms.copyOf(n)
        val low = env.low.copyOf(n)
        val hi = env.hi.copyOf(n)

        val sorted = rms.copyOf()
        sorted.sort()
        val ref = sorted[(n * 0.9f).toInt().coerceIn(0, n - 1)]
        if (ref < 0.002f) return MixInfo.failed(id, dur)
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
        var endMs = if (truncated) dur else min(min((e + 30) * 10L, lengthMs), dur)
        if (endMs <= startMs + 5000) return MixInfo.failed(id, dur)
        val silenceStart = startMs
        val silenceEnd = endMs

        // 2) onset curve: kicks (low band) + hi-hats / snares (high band), log-compressed
        val onset = FloatArray(n)
        for (i in 1 until n) {
            val dl = ln(1.0 + 60.0 * low[i]) - ln(1.0 + 60.0 * low[i - 1])
            val dh = ln(1.0 + 60.0 * hi[i]) - ln(1.0 + 60.0 * hi[i - 1])
            onset[i] = (max(0.0, dl) + 0.8 * max(0.0, dh)).toFloat()
        }
        removeLocalMean(onset, 50)

        // 3) talking-only intro / outro (conservative heuristic)
        var w = s
        var run = 0
        while (w + 400 <= min(n, s + 4500) && speechLike(rms, onset, w, thr)) {
            run++
            w += 400
        }
        if (run >= 2) startMs = max(startMs, w * 10L)
        if (!truncated) {
            var w2 = e - 400
            var run2 = 0
            while (w2 >= max(s, e - 4500) && speechLike(rms, onset, w2, thr)) {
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

        // 4) silent gaps in the middle (1.2 s or longer)
        val skips = ArrayList<LongArray>()
        var i = s
        val eLimit = if (truncated) n - 1 else e
        while (i < eLimit) {
            if (rms[i] < thr) {
                var j = i
                while (j < eLimit && rms[j] < thr) j++
                if (j - i >= 120) {
                    val a = (i + 20) * 10L
                    val b = (j - 4) * 10L
                    if (b - a >= 700 && a > startMs && b < endMs) skips.add(longArrayOf(a, b))
                }
                i = j
            } else {
                i++
            }
        }

        // 5) fade-out / slow-intro detection (1 second smoothing)
        val cum = DoubleArray(n + 1)
        for (k in 0 until n) cum[k + 1] = cum[k] + rms[k]
        fun smooth(k: Int): Float {
            val a = max(0, k - 50)
            val b = min(n, k + 50)
            return ((cum[b] - cum[a]) / (b - a)).toFloat()
        }
        val audible = 0.22f * ref
        var outMs = endMs
        run {
            var f = min(n - 1, (endMs / 10).toInt())
            val stop = max((startMs / 10).toInt() + 500, f - 1500)
            while (f > stop && smooth(f) < audible) f--
            val cand = min(endMs, (f + 50) * 10L)
            if (endMs - cand in 600L..15_000L) outMs = cand + (endMs - cand) / 3
        }
        var inMs = startMs
        run {
            var f = (startMs / 10).toInt()
            val stop = min(n - 1, f + 1200)
            while (f < stop && smooth(f) < audible) f++
            val cand = max(startMs, (f - 30) * 10L)
            if (cand - startMs in 600L..12_000L) inMs = cand
        }

        // 6) loudness and energy
        var sumSq = 0.0
        var cnt = 0
        var sumLow = 0.0
        var sumAll = 0.0
        val fa = (startMs / 10).toInt().coerceIn(0, n - 1)
        val fb = (endMs / 10).toInt().coerceIn(fa + 1, n)
        for (k in fa until fb) {
            if (rms[k] > thr) {
                sumSq += (rms[k] * rms[k]).toDouble()
                cnt++
                sumLow += low[k]
                sumAll += rms[k]
            }
        }
        val level = if (cnt > 0) sqrt(sumSq / cnt).toFloat() else ref
        val gain = (0.16f / max(level, 0.01f)).coerceIn(0.4f, 1f)
        val e1 = (level / 0.25f).coerceIn(0f, 1f)
        val e2 = if (sumAll > 0) (sumLow / sumAll / 0.8).toFloat().coerceIn(0f, 1f) else 0.5f
        var onsetDensity = 0f
        run {
            var c2 = 0
            for (k in fa until fb) if (onset[k] > 0.15f) c2++
            onsetDensity = ((c2 / (fb - fa).toFloat()) * 4f).coerceIn(0f, 1f)
        }
        val energy = (0.45f * e1 + 0.25f * e2 + 0.30f * onsetDensity).coerceIn(0f, 1f)

        // 7) tempo (autocorrelation of the onset curve, with harmonic support)
        val a0 = (startMs / 10).toInt().coerceIn(0, n - 1)
        val a1 = min(n, (endMs / 10).toInt())
        var bpm = 0f
        var periodFrames = 0f
        var wStart = a0
        var wEnd = a1
        if (wEnd - wStart > 12_000) {
            wStart = a0 + (wEnd - wStart - 12_000) / 2
            wEnd = wStart + 12_000
        }
        val len = wEnd - wStart
        if (len > 1500) {
            var ac0 = 0.0
            for (k in 0 until len) ac0 += (onset[wStart + k] * onset[wStart + k]).toDouble()
            ac0 /= len
            if (ac0 > 1e-12) {
                val minLag = 30
                val maxLag = 100
                val top = min(2 * maxLag + 1, len - 200)
                val ac = DoubleArray(top + 2)
                for (lag in minLag - 1..top) {
                    var sum = 0.0
                    for (k in 0 until len - lag) sum += (onset[wStart + k] * onset[wStart + k + lag]).toDouble()
                    ac[lag] = sum / (len - lag)
                }
                var best = -1.0
                var bestLag = 0
                for (lag in minLag..maxLag) {
                    val b = 6000.0 / lag
                    val oct = ln(b / 122.0) / ln(2.0) / 0.9
                    val prior = exp(-0.5 * oct * oct)
                    var sc = ac[lag]
                    if (2 * lag <= top) sc += 0.5 * ac[2 * lag]
                    val score = sc * prior
                    if (score > best) {
                        best = score
                        bestLag = lag
                    }
                }
                val conf = ac[bestLag] / ac0
                if (bestLag > 0 && conf > 0.10) {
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

        // 8) beat phase and bar lines (start and end of the song)
        var startBeat = 0f
        var endBeat = 0f
        var startBar = 0f
        var endBar = 0f
        if (bpm > 0f && periodFrames > 0f) {
            val f0 = beatFrame(onset, a0, min(n, a0 + 3000), periodFrames)
            val k0 = Math.ceil(((startMs / 10.0) - f0) / periodFrames).toInt()
            val sb = f0 + k0 * periodFrames
            startBeat = sb * 10f
            startBar = (sb + barOffsetForward(onset, sb, periodFrames, n) * periodFrames) * 10f

            val we = max(0, min(n, a1) - 3000)
            val fe = beatFrame(onset, we, min(n, we + 3000), periodFrames)
            endBeat = fe * 10f
            endBar = (fe + barOffsetBackward(onset, fe, periodFrames, a0) * periodFrames) * 10f
        }

        // 9) musical key
        val key = detectKey(env)

        return MixInfo(
            id, dur, true, startMs, endMs,
            if (bpm > 0f) bpm else 0f, periodFrames * 10f, startBeat, endBeat, skips,
            outMs, inMs, if (bpm > 0f) startBar else 0f, if (bpm > 0f) endBar else 0f,
            key, gain, energy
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
    private fun speechLike(rms: FloatArray, onset: FloatArray, from: Int, thr: Float): Boolean {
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

    private fun beatStrength(onset: FloatArray, frame: Float): Float {
        val c = frame.roundToInt()
        var m = 0f
        for (d in -2..2) {
            val k = c + d
            if (k >= 0 && k < onset.size && onset[k] > m) m = onset[k]
        }
        return m
    }

    /** Which of the first 4 beats (0..3) is the bar line, counting forward from [first]. */
    private fun barOffsetForward(onset: FloatArray, first: Float, period: Float, n: Int): Int {
        val sums = FloatArray(4)
        var k = 0
        while (k < 32) {
            val f = first + k * period
            if (f >= n - 3) break
            sums[k % 4] += beatStrength(onset, f)
            k++
        }
        sums[0] *= 1.2f   // songs usually start on the bar line
        var best = 0
        for (g in 1 until 4) if (sums[g] > sums[best]) best = g
        return best
    }

    /** Offset (0 or negative, in beats) from [last] to the nearest earlier bar line. */
    private fun barOffsetBackward(onset: FloatArray, last: Float, period: Float, minFrame: Int): Int {
        val sums = FloatArray(4)
        var k = 0
        while (k < 32) {
            val f = last - k * period
            if (f < minFrame + 3) break
            sums[k % 4] += beatStrength(onset, f)
            k++
        }
        var best = 0
        for (g in 1 until 4) if (sums[g] > sums[best]) best = g
        return -best
    }

    // ---------------- musical key ----------------

    private val MAJOR = doubleArrayOf(6.35, 2.23, 3.48, 2.33, 4.38, 4.09, 2.52, 5.19, 2.39, 3.66, 2.29, 2.88)
    private val MINOR = doubleArrayOf(6.33, 2.68, 3.52, 5.38, 2.60, 3.53, 2.54, 4.75, 3.98, 2.69, 3.34, 3.17)

    /** Returns wheel * 2 + mode (0 major, 1 minor), or -1 when unsure. */
    private fun detectKey(env: Envelope): Int {
        val buf = env.keyBuf ?: return -1
        val n = env.keyN
        val rate = env.keyRate
        val win = 8192
        if (n < win * 6) return -1
        val chroma = DoubleArray(12)
        val first = 40   // E2
        val last = 88    // E6
        val coeffs = DoubleArray(last - first + 1) { 2.0 * cos(2.0 * PI * 440.0 * 2.0.pow((first + it - 69) / 12.0) / rate) }
        val hann = FloatArray(win) { (0.5 - 0.5 * cos(2.0 * PI * it / (win - 1))).toFloat() }
        val tmp = FloatArray(win)
        var pos = 0
        var windows = 0
        while (pos + win <= n && windows < 80) {
            for (k in 0 until win) tmp[k] = buf[pos + k] * hann[k]
            for (m in first..last) {
                val c = coeffs[m - first]
                var s1 = 0.0
                var s2 = 0.0
                for (k in 0 until win) {
                    val s0 = tmp[k] + c * s1 - s2
                    s2 = s1
                    s1 = s0
                }
                val power = s1 * s1 + s2 * s2 - c * s1 * s2
                chroma[m % 12] += sqrt(max(0.0, power))
            }
            pos += win
            windows++
        }
        var total = 0.0
        for (v in chroma) total += v
        if (total <= 1e-9) return -1
        var bestScore = -2.0
        var second = -2.0
        var bestTonic = 0
        var bestMode = 0
        for (mode in 0..1) {
            val prof = if (mode == 0) MAJOR else MINOR
            for (t in 0 until 12) {
                val c = correlate(chroma, prof, t)
                if (c > bestScore) {
                    second = bestScore
                    bestScore = c
                    bestTonic = t
                    bestMode = mode
                } else if (c > second) {
                    second = c
                }
            }
        }
        if (bestScore < 0.45 || bestScore - second < 0.02) return -1
        val relMajor = if (bestMode == 0) bestTonic else (bestTonic + 3) % 12
        val wheel = (relMajor * 7) % 12
        return wheel * 2 + bestMode
    }

    private fun correlate(chroma: DoubleArray, prof: DoubleArray, tonic: Int): Double {
        var mx = 0.0
        var my = 0.0
        for (i in 0 until 12) {
            mx += chroma[(tonic + i) % 12]
            my += prof[i]
        }
        mx /= 12
        my /= 12
        var sxy = 0.0
        var sxx = 0.0
        var syy = 0.0
        for (i in 0 until 12) {
            val dx = chroma[(tonic + i) % 12] - mx
            val dy = prof[i] - my
            sxy += dx * dy
            sxx += dx * dx
            syy += dy * dy
        }
        return if (sxx <= 0 || syy <= 0) 0.0 else sxy / sqrt(sxx * syy)
    }

    /** 0 = same key or relative key, ~1 = neighbour on the wheel, up to ~3.5 = clash. */
    fun keyDistance(a: Int, b: Int): Float {
        if (a < 0 || b < 0) return 1.2f
        val wa = a / 2
        val wb = b / 2
        val d = abs(wa - wb).let { min(it, 12 - it) }
        val modeDiff = (a % 2) != (b % 2)
        return when {
            d == 0 && !modeDiff -> 0f
            d == 0 -> 0.3f
            else -> d + (if (modeDiff) 0.6f else 0f)
        }
    }
}
