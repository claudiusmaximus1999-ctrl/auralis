package com.auralis.player

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

class Playlist(val id: String, var name: String, val trackIds: MutableList<Long>)

/** Saves playlists and preferences on the phone (SharedPreferences). */
class Store(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences("auralis", Context.MODE_PRIVATE)
    val playlists = ArrayList<Playlist>()

    init {
        try {
            val raw = prefs.getString("playlists", null)
            if (raw != null) {
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val ids = o.getJSONArray("t")
                    val list = ArrayList<Long>()
                    for (j in 0 until ids.length()) list.add(ids.getLong(j))
                    playlists.add(Playlist(o.getString("id"), o.getString("n"), list))
                }
            }
        } catch (e: Exception) {
            // corrupted data: start fresh
        }
    }

    private fun save() {
        val arr = JSONArray()
        for (p in playlists) {
            val ids = JSONArray()
            p.trackIds.forEach { ids.put(it) }
            arr.put(JSONObject().put("id", p.id).put("n", p.name).put("t", ids))
        }
        prefs.edit().putString("playlists", arr.toString()).apply()
    }

    fun get(id: String?): Playlist? = playlists.firstOrNull { it.id == id }

    fun create(name: String): Playlist {
        val p = Playlist(UUID.randomUUID().toString(), name, ArrayList())
        playlists.add(p)
        save()
        return p
    }

    fun rename(p: Playlist, name: String) {
        p.name = name
        save()
    }

    fun delete(p: Playlist) {
        playlists.remove(p)
        save()
    }

    /** Returns how many songs were really added (duplicates are skipped). */
    fun addTracks(p: Playlist, ids: Collection<Long>): Int {
        var added = 0
        for (id in ids) {
            if (!p.trackIds.contains(id)) {
                p.trackIds.add(id)
                added++
            }
        }
        save()
        return added
    }

    fun removeTracks(p: Playlist, ids: Collection<Long>) {
        p.trackIds.removeAll(ids.toSet())
        save()
    }

    /** Replace the order of a playlist (used after drag and drop). */
    fun setOrder(p: Playlist, ids: List<Long>) {
        p.trackIds.clear()
        p.trackIds.addAll(ids)
        save()
    }

    /** Forget songs that were deleted from the phone. */
    fun purge(ids: Set<Long>) {
        playlists.forEach { it.trackIds.removeAll(ids) }
        save()
    }

    /** 0 A-Z, 1 Z-A, 2 oldest, 3 newest, 4 shortest, 5 longest */
    var sortMode: Int
        get() = prefs.getInt("sort", 0)
        set(v) = prefs.edit().putInt("sort", v).apply()

    var showWhatsApp: Boolean
        get() = prefs.getBoolean("whatsapp", false)
        set(v) = prefs.edit().putBoolean("whatsapp", v).apply()

    /** 0 = off, otherwise seconds of crossfade for normal playback. */
    var crossfadeSec: Int
        get() = prefs.getInt("crossfade", 0)
        set(v) = prefs.edit().putInt("crossfade", v).apply()

    var smartOrder: Boolean
        get() = prefs.getBoolean("smart_order", true)
        set(v) = prefs.edit().putBoolean("smart_order", v).apply()

    var smartTrim: Boolean
        get() = prefs.getBoolean("smart_trim", true)
        set(v) = prefs.edit().putBoolean("smart_trim", v).apply()

    var beatMatch: Boolean
        get() = prefs.getBoolean("beat_match", true)
        set(v) = prefs.edit().putBoolean("beat_match", v).apply()

    var skipSilence: Boolean
        get() = prefs.getBoolean("skip_silence", false)
        set(v) = prefs.edit().putBoolean("skip_silence", v).apply()
}
