package com.auralis.player

import android.content.Context
import android.util.TypedValue
import java.text.Normalizer

/** Resolves a colour from the current theme (dark / AMOLED / light). */
fun Context.themeColor(attr: Int): Int {
    val tv = TypedValue()
    theme.resolveAttribute(attr, tv, true)
    return tv.data
}

object Text {
    private val accents = Regex("\\p{InCombiningDiacriticalMarks}+")

    /** Lower case, accents removed: "Édith" matches "edith". */
    fun norm(s: String): String =
        Normalizer.normalize(s, Normalizer.Form.NFD).replace(accents, "").lowercase().trim()
}
