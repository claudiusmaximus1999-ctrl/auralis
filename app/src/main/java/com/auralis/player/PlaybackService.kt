package com.auralis.player

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Keeps music playing in the background and blends songs together.
 *
 * Design: [main] owns the queue, shuffle, notification and lock screen.
 * A second, hidden player ([helper]) prepares the next song. When the transition starts the
 * helper fades the next song IN while [main] fades the current one OUT; at the end [main]
 * jumps to the next song (under a very short overlap) so the queue always stays correct.
 */
class PlaybackService : MediaSessionService() {

    private enum class Phase { IDLE, PREPARING, FADING, HANDOFF }

    private lateinit var main: ExoPlayer
    private lateinit var helper: ExoPlayer
    private var session: MediaSession? = null
    private val handler = Handler(Looper.getMainLooper())

    private var phase = Phase.IDLE
    private var plan: Plan? = null
    private var plannedKey = ""
    private var nextIdx = C.INDEX_UNSET
    private var prepStartedAt = 0L
    private var handoffStartedAt = 0L
    private var microStart = 0L
    private var baseSpeed = 1f
    private var rampingSpeed = false
    private var rampRunnable: Runnable? = null

    private var targetGain = 1f
    private var trimDone = false
    private var skipTo = -1L
    private var skipTries = 0
    private var lastEnsure = 0L
    private var tickDelay = 120L
    private var failedPair = ""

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
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int
        ) {
            if (phase == Phase.PREPARING || phase == Phase.FADING) {
                if (reason == Player.DISCONTINUITY_REASON_SEEK ||
                    reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT
                ) abortMix(replan = true)
            }
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (phase == Phase.FADING || phase == Phase.HANDOFF) helper.playWhenReady = playWhenReady
        }

        override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
            if (!rampingSpeed && phase != Phase.HANDOFF) baseSpeed = playbackParameters.speed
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
        main = ExoPlayer.Builder(this)
            .setMediaSourceFactory(sourceFactory())
            .setAudioAttributes(attrs, /* handleAudioFocus = */ true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
        helper = ExoPlayer.Builder(this)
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
        handler.removeCallbacksAndMessages(null)
        helper.release()
        session?.run {
            player.release()
            release()
        }
        session = null
        super.onDestroy()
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

    private fun abortMix(replan: Boolean) {
        if (phase != Phase.IDLE) {
            helper.volume = 0f
            helper.stop()
            helper.clearMediaItems()
            main.volume = targetGain
        }
        if (phase == Phase.HANDOFF && !rampingSpeed) main.setPlaybackSpeed(baseSpeed)
        phase = Phase.IDLE
        plan = null
        if (replan) plannedKey = ""
    }

    private fun rampSpeed(from: Float, to: Float) {
        rampRunnable?.let { handler.removeCallbacks(it) }
        rampingSpeed = true
        var i = 0
        val steps = 16
        val r = object : Runnable {
            override fun run() {
                i++
                val v = from + (to - from) * i / steps
                main.setPlaybackSpeed(v)
                if (i < steps) {
                    handler.postDelayed(this, 400)
                } else {
                    rampingSpeed = false
                    baseSpeed = to
                }
            }
        }
        rampRunnable = r
        handler.post(r)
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
            Phase.FADING, Phase.HANDOFF -> 40L
            Phase.PREPARING -> 80L
            Phase.IDLE -> 120L
        }
        if (auto || MixState.skipSilence) ensureLookahead()
        when (phase) {
            Phase.IDLE -> stepIdle(auto, cross, mixOn)
            Phase.PREPARING -> stepPreparing()
            Phase.FADING -> stepFading()
            Phase.HANDOFF -> stepHandoff()
        }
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

        // volume levelling (smooth), only inside AutoMix
        targetGain = if (auto && info != null && info.ok) info.gain else 1f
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
            "$auto|$cross|${MixState.smartTrim}|${MixState.beatMatch}"
        if (plannedKey != key) {
            val bDur = nextItem.mediaMetadata.durationMs ?: nInfo?.durationMs ?: 600_000L
            plan = MixPlanner.plan(
                a = info, b = nInfo,
                aDur = dur, bDur = bDur,
                autoMix = auto, crossSec = cross,
                nowPos = pos,
                smartTrim = MixState.smartTrim, beatMatch = MixState.beatMatch
            )
            plannedKey = key
        }
        val p = plan ?: return
        nextIdx = ni
        if (pos >= p.tStartA - 6000) {
            helper.stop()
            helper.clearMediaItems()
            helper.setMediaItem(nextItem, p.posB0)
            helper.volume = 0f
            helper.setPlaybackSpeed(baseSpeed * p.speedB)
            helper.playWhenReady = false
            helper.prepare()
            prepStartedAt = SystemClock.elapsedRealtime()
            phase = Phase.PREPARING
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
        if (pos < p.tStartA - 9000) {            // user went back in the song
            abortMix(replan = true)
            return
        }
        if (helper.playerError != null) {          // could not load: play normally
            abortMix(replan = false)
            failedPair = "${m.currentMediaItem?.mediaId}>${m.getMediaItemAt(nextIdx).mediaId}"
            return
        }
        if (!m.playWhenReady) return                // paused: wait
        if (pos >= p.tStartA) {
            if (helper.playbackState == Player.STATE_READY) {
                helper.volume = 0f
                helper.playWhenReady = true
                phase = Phase.FADING
            } else if (SystemClock.elapsedRealtime() - prepStartedAt > 4000) {
                abortMix(replan = false)            // too slow: skip the mix for this pair
                failedPair = "${m.currentMediaItem?.mediaId}>${m.getMediaItemAt(nextIdx).mediaId}"
            }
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
        val f = ease(((pos - p.tStartA).toFloat() / p.lengthMs).coerceIn(0f, 1f))
        m.volume = p.gainA * cos(f * PI / 2).toFloat()
        helper.volume = p.gainB * sin(f * PI / 2).toFloat()
        if (helper.playWhenReady != m.playWhenReady) helper.playWhenReady = m.playWhenReady
        if (pos >= p.tStartA + p.lengthMs) beginHandoff(p)
    }

    private fun beginHandoff(p: Plan) {
        val m = main
        if (nextIdx !in 0 until m.mediaItemCount) {
            abortMix(replan = true)
            return
        }
        val hp = helper.currentPosition + 120L
        phase = Phase.HANDOFF                       // listener ignores the jump below
        handoffStartedAt = SystemClock.elapsedRealtime()
        microStart = 0L
        m.volume = 0f
        m.setPlaybackSpeed(baseSpeed * p.speedB)
        m.seekTo(nextIdx, hp)
    }

    private fun stepHandoff() {
        val m = main
        val gB = plan?.gainB ?: 1f
        val now = SystemClock.elapsedRealtime()
        if (helper.playWhenReady != m.playWhenReady) helper.playWhenReady = m.playWhenReady
        if (microStart == 0L) {
            val ready = m.currentMediaItemIndex == nextIdx &&
                m.playbackState == Player.STATE_READY && m.isPlaying
            if (ready) {
                microStart = now
            } else if (now - handoffStartedAt > 3000) {
                finishHandoff()
            }
            return
        }
        val f = ((now - microStart) / 150f).coerceIn(0f, 1f)
        m.volume = gB * sin(f * PI / 2).toFloat()
        helper.volume = gB * cos(f * PI / 2).toFloat()
        if (f >= 1f) finishHandoff()
    }

    private fun finishHandoff() {
        val speedB = plan?.speedB ?: 1f
        val gB = plan?.gainB ?: 1f
        helper.volume = 0f
        helper.stop()
        helper.clearMediaItems()
        targetGain = gB
        main.volume = gB
        phase = Phase.IDLE
        plan = null
        plannedKey = ""
        trimDone = true                              // B was already started at the right place
        skipTo = -1L
        skipTries = 0
        if (speedB != 1f) rampSpeed(baseSpeed * speedB, baseSpeed)
    }
}
