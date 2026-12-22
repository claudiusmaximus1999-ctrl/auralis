package com.auralis.player

import android.content.ContentUris
import android.content.Context
import android.provider.MediaStore
import java.io.File

/** Reads every audio file the system has indexed (mp3, flac, ogg, opus, m4a, wav, aac, ...). */
object AudioScanner {

    @Suppress("DEPRECATION")
    fun scan(context: Context): List<Track> {
        val out = ArrayList<Track>()
        val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.ALBUM_ID,
            MediaStore.Audio.Media.DATA,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.DATE_ADDED
        )
        // No IS_MUSIC filter: include ringtones, recordings, podcasts, audiobooks too.
        context.contentResolver.query(collection, projection, null, null, null)?.use { c ->
            val idCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            val titleCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
            val artistCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
            val albumCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
            val albumIdCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)
            val dataCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DATA)
            val durCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
            val addedCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_ADDED)
            while (c.moveToNext()) {
                val id = c.getLong(idCol)
                val artist = c.getString(artistCol)
                val album = c.getString(albumCol)
                val data = c.getString(dataCol)
                out.add(
                    Track(
                        id = id,
                        uri = ContentUris.withAppendedId(collection, id),
                        title = c.getString(titleCol) ?: "Unknown",
                        artist = if (artist.isNullOrBlank() || artist == "<unknown>") context.getString(R.string.unknown_artist) else artist,
                        album = if (album.isNullOrBlank()) context.getString(R.string.unknown_album) else album,
                        albumId = c.getLong(albumIdCol),
                        folder = (if (data.isNullOrBlank()) null else File(data).parent) ?: context.getString(R.string.unknown_folder),
                        durationMs = c.getLong(durCol),
                        dateAdded = c.getLong(addedCol),
                        fileName = if (data.isNullOrBlank()) "" else File(data).name
                    )
                )
            }
        }
        return out
    }
}
