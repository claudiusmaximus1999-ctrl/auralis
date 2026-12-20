package com.auralis.player

import org.json.JSONArray
import org.json.JSONObject

/** What the analyzer learned about one song. All times are in milliseconds. */
class MixInfo(
    val id: Long,
    val durationMs: Long,
    val ok: Boolean,
    val startMs: Long,        // where the real music starts (after silence / talking)
    val endMs: Long,          // where the real music ends
    val bpm: Float,           // 0 = unknown
    val periodMs: Float,      // length of one beat
    val startBeatMs: Float,   // a beat at/after startMs
    val endBeatMs: Float,     // a beat near the end (the beat grid is endBeatMs + k * periodMs)
    val skips: List<LongArray>, // silent gaps inside the song: [from, to]
    val outMs: Long = endMs,  // where the ending is clearly on its way out (fade-outs)
    val inMs: Long = startMs, // where the intro becomes clearly audible
    val startBarMs: Float = startBeatMs, // first beat of a bar near the start
    val endBarMs: Float = endBeatMs,     // a bar line near the end (grid: + k * 4 beats)
    val key: Int = -1,        // harmonic key on the circle of fifths: wheel * 2 + (0 major | 1 minor)
    val gain: Float = 1f,     // volume levelling (<= 1)
    val energy: Float = 0.5f  // 0 calm .. 1 intense
) {
    val hasBeat: Boolean get() = ok && bpm > 0f && periodMs > 0f

    fun toJson(): JSONObject {
        val sk = JSONArray()
        skips.forEach { sk.put(JSONArray().put(it[0]).put(it[1])) }
        return JSONObject()
            .put("id", id).put("d", durationMs).put("ok", ok)
            .put("s", startMs).put("e", endMs)
            .put("b", bpm.toDouble()).put("p", periodMs.toDouble())
            .put("sb", startBeatMs.toDouble()).put("eb", endBeatMs.toDouble())
            .put("k", sk)
            .put("o", outMs).put("i", inMs)
            .put("sbar", startBarMs.toDouble()).put("ebar", endBarMs.toDouble())
            .put("key", key).put("g", gain.toDouble()).put("en", energy.toDouble())
    }

    companion object {
        fun failed(id: Long, durationMs: Long) =
            MixInfo(id, durationMs, false, 0L, durationMs, 0f, 0f, 0f, 0f, emptyList())

        fun fromJson(o: JSONObject): MixInfo {
            val sk = ArrayList<LongArray>()
            val arr = o.optJSONArray("k")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val a = arr.getJSONArray(i)
                    sk.add(longArrayOf(a.getLong(0), a.getLong(1)))
                }
            }
            val s = o.getLong("s")
            val e = o.getLong("e")
            val sb = o.getDouble("sb").toFloat()
            val eb = o.getDouble("eb").toFloat()
            return MixInfo(
                o.getLong("id"), o.getLong("d"), o.getBoolean("ok"),
                s, e,
                o.getDouble("b").toFloat(), o.getDouble("p").toFloat(),
                sb, eb, sk,
                o.optLong("o", e), o.optLong("i", s),
                o.optDouble("sbar", sb.toDouble()).toFloat(),
                o.optDouble("ebar", eb.toDouble()).toFloat(),
                o.optInt("key", -1),
                o.optDouble("g", 1.0).toFloat(),
                o.optDouble("en", 0.5).toFloat()
            )
        }
    }
}
