package com.auralis.player

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import java.io.BufferedReader
import java.io.InputStreamReader

class LyricLine(val timeMs: Long, val text: String)

class LyricsData(val lines: List<LyricLine>, val synced: Boolean)

/**
 * Offline lyrics: reads .lrc (timed) or .txt files from ONE folder the person picks
 * (no special storage permission needed). Files are matched by name with the song.
 */
object Lyrics {

    private var indexedTree: String? = null
    private var index: Map<String, Uri> = emptyMap()
    private val tag = Regex("\\[(\\d{1,3}):(\\d{1,2})(?:[.:](\\d{1,3}))?]")

    @Synchronized
    fun ensureIndex(ctx: Context, treeUri: String?) {
        if (treeUri == null) {
            index = emptyMap()
            indexedTree = null
            return
        }
        if (indexedTree == treeUri) return
        val map = HashMap<String, Uri>()
        try {
            val tree = Uri.parse(treeUri)
            val rootId = DocumentsContract.getTreeDocumentId(tree)
            walk(ctx, tree, rootId, map, 0)
        } catch (e: Exception) {
            // unreadable folder: no lyrics
        }
        index = map
        indexedTree = treeUri
    }

    private fun walk(ctx: Context, tree: Uri, docId: String, out: MutableMap<String, Uri>, depth: Int) {
        if (depth > 6 || out.size > 30_000) return
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
        val cols = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE
        )
        val folders = ArrayList<String>()
        ctx.contentResolver.query(children, cols, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0)
                val name = c.getString(1) ?: continue
                val mime = c.getString(2)
                if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                    folders.add(id)
                } else {
                    val lower = name.lowercase()
                    if (lower.endsWith(".lrc") || lower.endsWith(".txt")) {
                        val base = Text.norm(name.substringBeforeLast('.'))
                        // .lrc wins over .txt
                        if (lower.endsWith(".lrc") || !out.containsKey(base)) {
                            out[base] = DocumentsContract.buildDocumentUriUsingTree(tree, id)
                        }
                    }
                }
            }
        }
        for (f in folders) walk(ctx, tree, f, out, depth + 1)
    }

    private fun keysOf(t: Track): List<String> {
        val keys = ArrayList<String>()
        if (t.fileName.isNotEmpty()) keys.add(Text.norm(t.fileName.substringBeforeLast('.')))
        keys.add(Text.norm("${t.artist} - ${t.title}"))
        keys.add(Text.norm(t.title))
        return keys
    }

    /** Quick check (no file reading) used for the little lyrics badge in lists. */
    fun has(t: Track): Boolean {
        val map = index
        if (map.isEmpty()) return false
        return keysOf(t).any { map.containsKey(it) }
    }

    /** Call from a background thread. */
    fun find(ctx: Context, t: Track): LyricsData? {
        val map = index
        if (map.isEmpty()) return null
        val uri = keysOf(t).firstNotNullOfOrNull { map[it] } ?: return null
        return try {
            val text = ctx.contentResolver.openInputStream(uri)?.use { ins ->
                BufferedReader(InputStreamReader(ins, Charsets.UTF_8)).readText()
            } ?: return null
            parse(text)
        } catch (e: Exception) {
            null
        }
    }

    fun parse(raw: String): LyricsData? {
        val timed = ArrayList<LyricLine>()
        val plain = ArrayList<LyricLine>()
        for (line in raw.replace("\r", "").split('\n')) {
            val matches = tag.findAll(line).toList()
            if (matches.isNotEmpty()) {
                val text = line.substring(matches.last().range.last + 1).trim()
                for (m in matches) {
                    val min = m.groupValues[1].toLong()
                    val sec = m.groupValues[2].toLong()
                    val frac = m.groupValues[3]
                    val ms = when (frac.length) {
                        0 -> 0L
                        1 -> frac.toLong() * 100
                        2 -> frac.toLong() * 10
                        else -> frac.take(3).toLong()
                    }
                    timed.add(LyricLine(min * 60_000 + sec * 1000 + ms, text))
                }
            } else {
                val t = line.trim()
                if (t.isNotEmpty() && !(t.startsWith("[") && t.endsWith("]") && t.contains(':'))) {
                    plain.add(LyricLine(0L, t))
                }
            }
        }
        if (timed.size >= 2) return LyricsData(timed.sortedBy { it.timeMs }, true)
        if (plain.isNotEmpty()) return LyricsData(plain, false)
        return null
    }

    /** Index of the line that is being sung at [posMs], or -1 before the first line. */
    fun currentIndex(d: LyricsData, posMs: Long): Int {
        if (!d.synced) return -1
        var lo = 0
        var hi = d.lines.size - 1
        var ans = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (d.lines[mid].timeMs <= posMs + 150) {
                ans = mid
                lo = mid + 1
            } else hi = mid - 1
        }
        return ans
    }
}
