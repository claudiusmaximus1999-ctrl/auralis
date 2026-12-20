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
    val skips: List<LongArray> // silent gaps inside the song: [from, to]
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
            return MixInfo(
                o.getLong("id"), o.getLong("d"), o.getBoolean("ok"),
                o.getLong("s"), o.getLong("e"),
                o.getDouble("b").toFloat(), o.getDouble("p").toFloat(),
                o.getDouble("sb").toFloat(), o.getDouble("eb").toFloat(), sk
            )
        }
    }
}
