package com.auralis.player

/** Mix settings shared between the screen and the playback service (same process). */
object MixState {
    /** 0 = off, otherwise the crossfade length in seconds (used for normal playback). */
    @Volatile var crossfadeSec = 0

    /** True while an AutoMix session is playing. */
    @Volatile var autoMix = false

    /** AutoMix: skip silence and talking-only parts. */
    @Volatile var smartTrim = true

    /** AutoMix: match tempo and line up beats. */
    @Volatile var beatMatch = true

    /** Skip silence in normal playback too (not only in AutoMix). */
    @Volatile var skipSilence = false

    /** Volume levelling in normal playback too. */
    @Volatile var levelVolume = false

    /** Per-song transition override: id -> 1 hard cut, 2 long blend. */
    @Volatile var overrides: Map<Long, Int> = emptyMap()

    /** Transition preview: plays only the seconds around each song junction. */
    @Volatile var preview = false
}
