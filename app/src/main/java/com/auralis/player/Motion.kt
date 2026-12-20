package com.auralis.player

import android.view.animation.PathInterpolator

/** One calm motion language for the whole app: long, soft, no bounce. */
object Motion {
    /** Fast start, very gentle landing (things arriving). */
    val calm = PathInterpolator(0.22f, 1f, 0.36f, 1f)

    /** Soft ease in and out (things leaving or swapping). */
    val soft = PathInterpolator(0.4f, 0f, 0.2f, 1f)

    const val IN = 460L
    const val OUT = 320L
    const val FADE = 380L
}
