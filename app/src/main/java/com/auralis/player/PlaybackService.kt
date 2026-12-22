package com.auralis.player

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import org.json.JSONArray
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin

/**
 * Keeps music playing in the background and blends songs together.
 *
 * Design: [main] owns the queue, shuffle, notification and lock screen.
 * A second, hidden player ([helper]) prepares the next song. The transition has these steps:
 *
 *  1. PREPARING  helper loads the next song (paused, a little BEFORE the planned entry point).
 *  2. ROLL       helper plays silently and is phase-locked to the beat grid of the current song
 *                (tiny speed trims while nobody can hear it), so the beats really line up.
 *  3. FADING     equal-power blend, with a bass swap on club-style transitions.
 *  4. HANDOFF    main jumps into the next song MUTED, phase-locks itself to the helper
 *                (same trick), and only when both are aligned within a few milliseconds
 *  5.            a short LINEAR fade passes the sound from helper to main. Linear, because
 *                both play identical audio, so the level stays constant (no bump, no echo).
 */
class PlaybackService : MediaSessionService() {

    private enum class Phase { IDLE, PREPARING, ROLL, FADING, HANDOFF }
    private enum class HStage { SEEK, WARM, LOCK, FADE }

    private lateinit var main: ExoPlayer
    private lateinit var helper: ExoPlayer
    private lateinit var mainFx: FxProcessor
    private lateinit var helperFx: FxProcessor
    private var session: MediaSession? = null
    private val handler = Handler(Looper.getMainLooper())

    private var phase = Phase.IDLE
    private var hStage = HStage.SEEK
    private var plan: Plan? = null
    private var plannedKey = ""
    private var failedPair = ""
    private var nextIdx = C.INDEX_UNSET
    private var prepStartedAt = 0L
    private var handoffStartedAt = 0L
    private var seekIssuedAt = 0L
    private var warmIssuedAt = 0L
    private var lockStartedAt = 0L
    private var lockOk = 0
    private var fadeStartedAt = 0L
    private var baseSpeed = 1f
    private var rampingSpeed = false
    private var rampRunnable: Runnable? = null

    private var targetGain = 1f
    private var trimDone = false
    private var skipTo = -1L
    private var skipTries = 0
    private var lastEnsure = 0L
    private var lastSave = 0L
    private var tickDelay = 120L
    private var previewJumped = false

    // phase-lock bookkeeping
    private var helperSpeed = 1f
    private var mainSpeed = 1f
    private var lastSpeedChange = 0L
    private var leadLearned = false
    private var helperSeenPlayingAt = 0L
    private var helperLead = 140f     // ms: how early the helper must start to sound on time
    private var seekLead = 260f       // ms: how long main takes to jump into a cold song
    private var warmLead = 70f        // ms: how long main takes to re-seek inside a warm song

    private val attrs = AudioAttributes.Builder()
        .setUsage(C.USAGE_MEDIA)
        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
        .build()

    private val listener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            if (phase == Phase.HANDOFF) return          // our own jump
            if (phase != Phase.IDLE) abortMix(replan = true)
            plan = null
            plannedKey = ""
            onNewItem()
            saveState()
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int
        ) {
            if (phase == Phase.PREPARING || phase == Phase.ROLL || phase == Phase.FADING) {
                if (reason == Player.DISCONTINUITY_REASON_SEEK ||
                    reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT
                ) abortMix(replan = true)
            }
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (phase == Phase.ROLL || phase == Phase.FADING || phase == Phase.HANDOFF) {
                helper.playWhenReady = playWhenReady
            }
        }

        override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
            if (!rampingSpeed && phase == Phase.IDLE) baseSpeed = playbackParameters.speed
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (!isPlaying) saveState()
        }

        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            saveState()
        }

        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
            saveState()
        }

        override fun onRepeatModeChanged(repeatMode: Int) {
            saveState()
        }
    }

    private val tick = object : Runnable {
        override fun run() {
            try {
                step()
            } catch (e: Exception) {
                abortMix(replan = false)
            }
            handler.postDelayed(this, tickDelay)
        }
    }

    override fun onCreate() {
        super.onCreate()
        MixAnalyzer.init(this)
        Store(this).applyAll()
        val ep = getSharedPreferences("auralis_engine", MODE_PRIVATE)
        helperLead = ep.getFloat("helper_lead", 140f)
        seekLead = ep.getFloat("seek_lead", 260f)
        warmLead = ep.getFloat("warm_lead", 70f)
        mainFx = FxProcessor(meter = true)
        helperFx = FxProcessor(meter = false)
        main = ExoPlayer.Builder(this, FxRenderersFactory(this, mainFx))
            .setMediaSourceFactory(sourceFactory())
            .setAudioAttributes(attrs, /* handleAudioFocus = */ true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
        helper = ExoPlayer.Builder(this, FxRenderersFactory(this, helperFx))
            .setMediaSourceFactory(sourceFactory())
            .setAudioAttributes(attrs, /* handleAudioFocus = */ false)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
        main.addListener(listener)
        session = MediaSession.Builder(this, main).build()
        handler.post(tick)
    }

    /** Accurate seeking in constant-bitrate files, so silence skips and beat alignment land on target. */
    private fun sourceFactory() = DefaultMediaSourceFactory(
        this, DefaultExtractorsFactory().setConstantBitrateSeekingEnabled(true)
    )

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onDestroy() {
        saveState()
        handler.removeCallbacksAndMessages(null)
        helper.release()
        session?.run {
            player.release()
            release()
        }
        session = null
        super.onDestroy()
    }

    // ---------------- saved state (resume) ----------------

    private fun saveState() {
        try {
            val m = main
            val n = m.mediaItemCount
            if (n == 0 || phase == Phase.HANDOFF) return
            val ids = JSONArray()
            for (i in 0 until n) {
                val id = m.getMediaItemAt(i).mediaId.toLongOrNull() ?: return
                ids.put(id)
            }
            getSharedPreferences("auralis_state", MODE_PRIVATE).edit()
                .putString("ids", ids.toString())
                .putInt("index", m.currentMediaItemIndex)
                .putLong("pos", m.currentPosition)
                .putBoolean("shuffle", m.shuffleModeEnabled)
                .putInt("repeat", m.repeatMode)
                .putBoolean("auto", MixState.autoMix)
                .apply()
            lastSave = SystemClock.elapsedRealtime()
        } catch (e: Exception) {
            // never let saving break playback
        }
    }

    // ---------------- helpers ----------------

    private fun trimOn() = MixState.smartTrim && (MixState.autoMix || MixState.skipSilence)

    private fun currentInfo(): MixInfo? {
        val id = main.currentMediaItem?.mediaId?.toLongOrNull() ?: return null
        return MixAnalyzer.get(id)
    }

    private fun onNewItem() {
        trimDone = false
        skipTo = -1L
        skipTries = 0
        failedPair = ""
        previewJumped = false
        applyStartTrim()
    }

    /** Jump over silence / talking at the very start (as soon as we know about the song). */
    private fun applyStartTrim() {
        if (trimDone || !trimOn()) return
        val pos = main.currentPosition
        val info = currentInfo()
        if (info == null) {
            if (pos > 8000) trimDone = true       // too late to matter
            return
        }
        trimDone = true
        if (info.ok && info.startMs > 300 && pos < info.startMs - 200) main.seekTo(info.startMs)
    }

    /** Make sure the playing song and the next three are analysed (the queue jumps to them first). */
    private fun ensureLookahead() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastEnsure < 1500) return
        lastEnsure = now
        val m = main
        val found = ArrayList<MediaItem>()
        var i = m.currentMediaItemIndex
        var left = 4
        while (i != C.INDEX_UNSET && i >= 0 && i < m.mediaItemCount && left > 0) {
            found.add(m.getMediaItemAt(i))
            i = m.currentTimeline.getNextWindowIndex(i, m.repeatMode, m.shuffleModeEnabled)
            left--
        }
        for (item in found.asReversed()) {
            val id = item.mediaId.toLongOrNull() ?: continue
            val uri = item.localConfiguration?.uri ?: continue
            val d = item.mediaMetadata.durationMs ?: continue
            MixAnalyzer.ensure(id, uri, d, front = true)
        }
    }

    private fun clearFilters() {
        mainFx.highPassHz = 0f
        helperFx.highPassHz = 0f
    }

    private fun abortMix(replan: Boolean) {
        if (phase != Phase.IDLE) {
            helper.volume = 0f
            helper.stop()
            helper.clearMediaItems()
            clearFilters()
            main.volume = targetGain
        }
        if (phase == Phase.HANDOFF) {
            trimDone = true
            if (!rampingSpeed) main.setPlaybackSpeed(baseSpeed)
        }
        phase = Phase.IDLE
        plan = null
        if (replan) plannedKey = ""
    }

    private fun rampSpeed(from: Float, to: Float) {
        rampRunnable?.let { handler.removeCallbacks(it) }
        rampingSpeed = true
        var i = 0
        val steps = 10
        val r = object : Runnable {
            override fun run() {
                i++
                val v = from + (to - from) * i / steps
                main.setPlaybackSpeed(v)
                if (i < steps) {
                    handler.postDelayed(this, 600)
                } else {
                    rampingSpeed = false
                    baseSpeed = to
                }
            }
        }
        rampRunnable = r
        handler.postDelayed(r, 800)
    }

    /** Gentle S-curve so both ends of a fade are soft. */
    private fun ease(f: Float): Float = f * f * (3f - 2f * f)

    // ---------------- the mix engine ----------------

    private fun step() {
        val auto = MixState.autoMix
        val cross = MixState.crossfadeSec
        val mixOn = auto || cross > 0
        if (!mixOn && phase != Phase.IDLE) abortMix(replan = false)
        tickDelay = when (phase) {
            Phase.ROLL, Phase.FADING, Phase.HANDOFF -> 30L
            Phase.PREPARING -> 60L
            Phase.IDLE -> 120L
        }
        if (auto || MixState.skipSilence || MixState.levelVolume) ensureLookahead()
        if (main.isPlaying && SystemClock.elapsedRealtime() - lastSave > 8000) saveState()
        when (phase) {
            Phase.IDLE -> stepIdle(auto, cross, mixOn)
            Phase.PREPARING -> stepPreparing()
            Phase.ROLL -> stepRoll()
            Phase.FADING -> stepFading()
            Phase.HANDOFF -> stepHandoff()
        }
    }

    private fun preRollMs(p: Plan): Long {
        if (!p.synced) return 0L
        val avail = (p.posB0 / max(0.5f, p.speedB)).toLong()
        val r = minOf(1600L, avail)
        return if (r < 350L) 0L else r
    }

    private fun triggerPos(p: Plan): Long {
        val lead = if (p.synced) (helperLead * baseSpeed).toLong() else 0L
        return p.tStartA - preRollMs(p) - lead
    }

    private fun stepIdle(auto: Boolean, cross: Int, mixOn: Boolean) {
        val m = main
        if (!m.isPlaying) return
        val item = m.currentMediaItem ?: return
        val id = item.mediaId.toLongOrNull()
        val pos = m.currentPosition
        val dur = m.duration
        if (dur == C.TIME_UNSET || dur <= 0) return
        val info = if (id != null) MixAnalyzer.get(id) else null

        // volume levelling (smooth)
        targetGain = if ((auto || MixState.levelVolume) && info != null && info.ok) info.gain else 1f
        if (abs(m.volume - targetGain) > 0.004f) m.volume = m.volume + (targetGain - m.volume) * 0.25f

        // silence / talking: start, middle gaps, dead air at the end
        if (trimOn()) {
            applyStartTrim()
            if (info != null && info.ok) {
                for (r in info.skips) {
                    val ahead = r[0] - pos
                    if (ahead in 0L..400L) tickDelay = 40L
                    if (pos >= r[0] && pos < r[1] - 150) {
                        if (skipTo == r[1]) skipTries++ else {
                            skipTo = r[1]
                            skipTries = 1
                        }
                        if (skipTries <= 3) m.seekTo(r[1])
                        return
                    }
                }
                if (skipTo >= 0 && pos >= skipTo) skipTries = 0
                if (info.endMs < dur - 1200 && pos >= info.endMs &&
                    m.hasNextMediaItem() && m.repeatMode != Player.REPEAT_MODE_ONE
                ) {
                    m.seekToNextMediaItem()
                    return
                }
            }
        }

        if (!mixOn) return
        if (m.repeatMode == Player.REPEAT_MODE_ONE) return
        val ni = m.nextMediaItemIndex
        if (ni == C.INDEX_UNSET || ni == m.currentMediaItemIndex) return
        val nextItem = m.getMediaItemAt(ni)
        if ("${item.mediaId}>${nextItem.mediaId}" == failedPair) return
        val nid = nextItem.mediaId.toLongOrNull()
        val nInfo = if (nid != null) MixAnalyzer.get(nid) else null
        val key = "${item.mediaId}>${nextItem.mediaId}|${info != null}|${nInfo != null}|" +
            "$auto|$cross|${MixState.smartTrim}|${MixState.beatMatch}|${MixState.overrides[nid ?: -1L]}"
        if (plannedKey != key) {
            val bDur = nextItem.mediaMetadata.durationMs ?: nInfo?.durationMs ?: 600_000L
            plan = MixPlanner.plan(
                a = info, b = nInfo,
                aDur = dur, bDur = bDur,
                autoMix = auto, crossSec = cross,
                nowPos = pos,
                smartTrim = MixState.smartTrim, beatMatch = MixState.beatMatch,
                bId = nid ?: -1L
            )
            plannedKey = key
        }
        val p = plan ?: return
        nextIdx = ni

        // transition preview: skip straight to the seconds before the junction
        if (MixState.preview && !previewJumped) {
            val target = p.tStartA - 6000L
            previewJumped = true
            if (target > pos + 1500L) {
                m.seekTo(target.coerceAtLeast(0L))
                return
            }
        }

        if (pos >= triggerPos(p) - 6000) {
            val roll = preRollMs(p)
            val startPos = (p.posB0 - (p.speedB * roll).toLong()).coerceAtLeast(0L)
            helper.stop()
            helper.clearMediaItems()
            helper.setMediaItem(nextItem, startPos)
            helper.volume = 0f
            helperSpeed = baseSpeed * p.speedB
            helper.setPlaybackSpeed(helperSpeed)
            helper.playWhenReady = false
            clearFilters()
            helper.prepare()
            prepStartedAt = SystemClock.elapsedRealtime()
            phase = Phase.PREPARING
        }
    }

    private fun failPair() {
        val m = main
        val idx = nextIdx
        abortMix(replan = false)
        if (idx in 0 until m.mediaItemCount) {
            failedPair = "${m.currentMediaItem?.mediaId}>${m.getMediaItemAt(idx).mediaId}"
        }
    }

    private fun stepPreparing() {
        val m = main
        val p = plan
        if (p == null || m.nextMediaItemIndex != nextIdx) {
            abortMix(replan = true)
            return
        }
        val pos = m.currentPosition
        if (pos < triggerPos(p) - 9000) {            // user went back in the song
            abortMix(replan = true)
            return
        }
        if (helper.playerError != null) {          // could not load: play normally
            failPair()
            return
        }
        if (!m.playWhenReady) return                // paused: wait
        if (pos >= triggerPos(p)) {
            if (helper.playbackState == Player.STATE_READY) {
                helper.volume = 0f
                helper.playWhenReady = true
                leadLearned = false
                helperSeenPlayingAt = 0L
                lastSpeedChange = 0L
                phase = Phase.ROLL
            } else if (SystemClock.elapsedRealtime() - prepStartedAt > 4000) {
                failPair()                          // too slow: skip the mix for this pair
            }
        }
    }

    /** Keeps the helper on A's beat grid by trimming its speed a little (while it is still silent). */
    private fun lockHelper(p: Plan, pos: Long) {
        val h = helper
        if (!h.isPlaying || !main.isPlaying) return
        val now = SystemClock.elapsedRealtime()
        if (helperSeenPlayingAt == 0L) helperSeenPlayingAt = now
        val target = p.posB0 + ((pos - p.tStartA) * p.speedB).toLong()
        val err = target - h.currentPosition                  // > 0: helper is behind
        val nominal = baseSpeed * p.speedB
        if (!leadLearned && now - helperSeenPlayingAt > 250) {
            leadLearned = true
            val lateReal = err / max(0.3f, nominal)
            helperLead = (helperLead + 0.6f * lateReal).coerceIn(0f, 700f)
        }
        var want = nominal
        if (abs(err) > 7) want = nominal * (1f + (err / 600f).coerceIn(-0.06f, 0.06f))
        if (abs(want - helperSpeed) > 0.004f && now - lastSpeedChange > 220) {
            h.setPlaybackSpeed(want)
            helperSpeed = want
            lastSpeedChange = now
        }
    }

    private fun stepRoll() {
        val m = main
        val p = plan
        if (p == null || m.nextMediaItemIndex != nextIdx) {
            abortMix(replan = true)
            return
        }
        if (helper.playerError != null) {
            failPair()
            return
        }
        val pos = m.currentPosition
        if (p.synced) lockHelper(p, pos)
        if (pos >= p.tStartA) {
            fadeStartedAt = SystemClock.elapsedRealtime()
            phase = Phase.FADING
        }
    }

    private fun stepFading() {
        val m = main
        val p = plan
        if (p == null || m.nextMediaItemIndex != nextIdx) {
            abortMix(replan = true)
            return
        }
        val pos = m.currentPosition
        val lin = ((pos - p.tStartA).toFloat() / p.lengthMs).coerceIn(0f, 1f)
        val f = ease(lin)
        m.volume = p.gainA * cos(f * PI / 2).toFloat()
        helper.volume = p.gainB * sin(f * PI / 2).toFloat()
        if (p.synced && lin < 0.2f) lockHelper(p, pos)
        if (p.bassSwap) applyBassSwap(lin)
        if (helper.playWhenReady != m.playWhenReady) helper.playWhenReady = m.playWhenReady
        if (pos >= p.tStartA + p.lengthMs) beginHandoff(p)
    }

    /** A loses its low end first, then B gets its low end: no muddy double bass. */
    private fun applyBassSwap(f: Float) {
        val a = when {
            f < 0.30f -> 0f
            f < 0.55f -> 20f * 16f.pow((f - 0.30f) / 0.25f)
            else -> 320f
        }
        val b = when {
            f < 0.45f -> 320f
            f < 0.65f -> 320f * 0.0625f.pow((f - 0.45f) / 0.20f)
            else -> 0f
        }
        mainFx.highPassHz = a
        helperFx.highPassHz = b
    }

    private fun beginHandoff(p: Plan) {
        val m = main
        if (nextIdx !in 0 until m.mediaItemCount) {
            abortMix(replan = true)
            return
        }
        val nominal = baseSpeed * p.speedB
        if (abs(helperSpeed - nominal) > 0.001f) {
            helper.setPlaybackSpeed(nominal)
            helperSpeed = nominal
        }
        clearFilters()
        val hp = helper.currentPosition
        phase = Phase.HANDOFF                       // listener ignores the jump below
        hStage = HStage.SEEK
        handoffStartedAt = SystemClock.elapsedRealtime()
        seekIssuedAt = handoffStartedAt
        m.volume = 0f
        m.setPlaybackSpeed(nominal)
        mainSpeed = nominal
        lastSpeedChange = 0L
        m.seekTo(nextIdx, hp + (seekLead * nominal).toLong())
    }

    private fun stepHandoff() {
        val m = main
        val p = plan
        if (p == null) {
            abortMix(replan = true)
            return
        }
        val now = SystemClock.elapsedRealtime()
        val nominal = baseSpeed * p.speedB
        if (helper.playWhenReady != m.playWhenReady) helper.playWhenReady = m.playWhenReady
        if (hStage != HStage.SEEK && m.currentMediaItemIndex != nextIdx) {   // user skipped meanwhile
            abortMix(replan = true)
            return
        }
        val mainRunning = m.playbackState == Player.STATE_READY && m.isPlaying
        when (hStage) {
            HStage.SEEK -> {
                if (m.currentMediaItemIndex == nextIdx && mainRunning) {
                    val latency = (now - seekIssuedAt).toFloat()
                    seekLead = (0.6f * seekLead + 0.4f * latency).coerceIn(60f, 800f)
                    // the song is warm now: a second, quick seek lands much closer
                    warmIssuedAt = now
                    m.seekTo(helper.currentPosition + (warmLead * nominal).toLong())
                    hStage = HStage.WARM
                } else if (now - handoffStartedAt > 3500) {
                    finishHandoff()
                }
            }
            HStage.WARM -> {
                if (mainRunning && now - warmIssuedAt > 60) {
                    val d = helper.currentPosition - m.currentPosition      // > 0: main is behind
                    warmLead = (warmLead + 0.5f * d / max(0.3f, nominal)).coerceIn(0f, 400f)
                    lockOk = 0
                    lockStartedAt = now
                    hStage = HStage.LOCK
                } else if (now - warmIssuedAt > 2500) {
                    finishHandoff()
                }
            }
            HStage.LOCK -> {
                if (!mainRunning) return                      // rebuffering: wait
                val d = helper.currentPosition - m.currentPosition
                if (abs(d) <= 14) lockOk++ else lockOk = 0
                var want = nominal
                if (abs(d) > 8) want = nominal * (1f + (d / 500f).coerceIn(-0.07f, 0.07f))
                if (abs(want - mainSpeed) > 0.004f && now - lastSpeedChange > 200) {
                    m.setPlaybackSpeed(want)
                    mainSpeed = want
                    lastSpeedChange = now
                }
                if (lockOk >= 4 || now - lockStartedAt > 6000) {
                    if (abs(mainSpeed - nominal) > 0.001f) {
                        m.setPlaybackSpeed(nominal)
                        mainSpeed = nominal
                    }
                    fadeStartedAt = now
                    hStage = HStage.FADE
                }
            }
            HStage.FADE -> {
                // identical audio on both players: LINEAR fade keeps the level constant
                val f = ((now - fadeStartedAt) / 320f).coerceIn(0f, 1f)
                m.volume = p.gainB * f
                helper.volume = p.gainB * (1f - f)
                if (f >= 1f) finishHandoff()
            }
        }
    }

    private fun finishHandoff() {
        val p = plan
        val speedB = p?.speedB ?: 1f
        val gB = p?.gainB ?: 1f
        helper.volume = 0f
        helper.stop()
        helper.clearMediaItems()
        clearFilters()
        targetGain = gB
        main.volume = gB
        phase = Phase.IDLE
        plan = null
        plannedKey = ""
        trimDone = true                              // B was already started at the right place
        skipTo = -1L
        skipTries = 0
        previewJumped = false
        getSharedPreferences("auralis_engine", MODE_PRIVATE).edit()
            .putFloat("helper_lead", helperLead)
            .putFloat("seek_lead", seekLead)
            .putFloat("warm_lead", warmLead)
            .apply()
        if (speedB != 1f) rampSpeed(baseSpeed * speedB, baseSpeed)
        saveState()
    }
}
