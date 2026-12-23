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

    // ---------------- favourites (a normal playlist with a fixed id) ----------------

    companion object {
        const val FAV_ID = "fav"
    }

    fun favourites(name: String): Playlist {
        var p = get(FAV_ID)
        if (p == null) {
            p = Playlist(FAV_ID, name, ArrayList())
            playlists.add(0, p)
            save()
        } else if (p.name != name) {
            p.name = name
        }
        return p
    }

    fun isFav(id: Long): Boolean = get(FAV_ID)?.trackIds?.contains(id) == true

    /** Returns true if the song is now a favourite. */
    fun toggleFav(id: Long, name: String): Boolean {
        val p = favourites(name)
        val now = if (p.trackIds.contains(id)) {
            p.trackIds.remove(id)
            false
        } else {
            p.trackIds.add(0, id)
            true
        }
        save()
        return now
    }

    /** Put one playlist back (used by Undo). */
    fun restore(p: Playlist, index: Int) {
        if (get(p.id) == null) playlists.add(index.coerceIn(0, playlists.size), p)
        save()
    }

    fun insertAt(p: Playlist, index: Int, id: Long) {
        if (!p.trackIds.contains(id)) p.trackIds.add(index.coerceIn(0, p.trackIds.size), id)
        save()
    }

    // ---------------- recent searches ----------------

    fun recents(): List<String> {
        return try {
            val arr = JSONArray(prefs.getString("recents", "[]"))
            (0 until arr.length()).map { arr.getString(it) }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun addRecent(q: String) {
        val t = q.trim()
        if (t.length < 2) return
        val list = ArrayList(recents())
        list.removeAll { it.equals(t, ignoreCase = true) }
        list.add(0, t)
        val arr = JSONArray()
        list.take(8).forEach { arr.put(it) }
        prefs.edit().putString("recents", arr.toString()).apply()
    }

    fun clearRecents() = prefs.edit().remove("recents").apply()

    // ---------------- per-song transition override: 0 auto, 1 hard cut, 2 long blend ----------------

    fun overrides(): Map<Long, Int> {
        return try {
            val o = JSONObject(prefs.getString("overrides", "{}"))
            val m = HashMap<Long, Int>()
            for (k in o.keys()) m[k.toLong()] = o.getInt(k)
            m
        } catch (e: Exception) {
            emptyMap()
        }
    }

    fun setOverride(id: Long, mode: Int) {
        val m = HashMap(overrides())
        if (mode == 0) m.remove(id) else m[id] = mode
        val o = JSONObject()
        m.forEach { (k, v) -> o.put(k.toString(), v) }
        prefs.edit().putString("overrides", o.toString()).apply()
        MixState.overrides = m
    }

    /** Push every saved setting into the shared state used by the player service. */
    fun applyAll() {
        MixState.crossfadeSec = crossfadeSec
        MixState.smartTrim = smartTrim
        MixState.beatMatch = beatMatch
        MixState.skipSilence = skipSilence
        MixState.levelVolume = levelVolume
        MixState.overrides = overrides()
        Fx.setAll(eqGains)
        Fx.setOn(eqOn)
    }

    // ---------------- more settings ----------------

    var levelVolume: Boolean
        get() = prefs.getBoolean("level_volume", false)
        set(v) = prefs.edit().putBoolean("level_volume", v).apply()

    var energyArc: Boolean
        get() = prefs.getBoolean("energy_arc", false)
        set(v) = prefs.edit().putBoolean("energy_arc", v).apply()

    /** 0 dark, 1 amoled black, 2 light */
    var theme: Int
        get() = prefs.getInt("theme", 0)
        set(v) = prefs.edit().putInt("theme", v).apply()

    var artTint: Boolean
        get() = prefs.getBoolean("art_tint", true)
        set(v) = prefs.edit().putBoolean("art_tint", v).apply()

    var eqOn: Boolean
        get() = prefs.getBoolean("eq_on", false)
        set(v) = prefs.edit().putBoolean("eq_on", v).apply()

    var eqGains: FloatArray
        get() {
            val parts = (prefs.getString("eq_gains10", "") ?: "").split(",")
            return FloatArray(10) { parts.getOrNull(it)?.toFloatOrNull() ?: 0f }
        }
        set(v) = prefs.edit().putString("eq_gains10", v.joinToString(",")).apply()

    /** Name of the last chosen equalizer preset tile ("custom" when moved by hand). */
    var eqPreset: String
        get() = prefs.getString("eq_preset", "normal") ?: "normal"
        set(v) = prefs.edit().putString("eq_preset", v).apply()

    /** Folder the person picked for .lrc lyric files (a content:// tree URI). */
    var lyricsTree: String?
        get() = prefs.getString("lyrics_tree", null)
        set(v) = prefs.edit().putString("lyrics_tree", v).apply()
}
