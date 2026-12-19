package com.auralis.player

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.util.Size
import android.widget.ImageView
import java.util.concurrent.Executors

/** Loads album art in the background and caches it. */
object ArtLoader {
    private val cache = LruCache<String, Bitmap>(60)
    private val pool = Executors.newFixedThreadPool(3)
    private val main = Handler(Looper.getMainLooper())

    fun load(ctx: Context, t: Track?, view: ImageView, sizePx: Int) {
        val app = ctx.applicationContext
        view.setImageResource(R.drawable.ic_art_placeholder)
        if (t == null) { view.tag = null; return }
        val key = "${t.id}_$sizePx"
        view.tag = key
        cache.get(key)?.let { view.setImageBitmap(it); return }
        pool.execute {
            val bmp = decode(app, t, sizePx)
            if (bmp != null) {
                cache.put(key, bmp)
                main.post { if (view.tag == key) view.setImageBitmap(bmp) }
            }
        }
    }

    /** Hands back the raw bitmap (used to pick colors for the Now Playing screen). */
    fun bitmap(ctx: Context, t: Track, sizePx: Int, cb: (Bitmap?) -> Unit) {
        val app = ctx.applicationContext
        val key = "${t.id}_$sizePx"
        cache.get(key)?.let { cb(it); return }
        pool.execute {
            val b = decode(app, t, sizePx)
            if (b != null) cache.put(key, b)
            main.post { cb(b) }
        }
    }

    private fun decode(ctx: Context, t: Track, sizePx: Int): Bitmap? = try {
        if (Build.VERSION.SDK_INT >= 29) {
            ctx.contentResolver.loadThumbnail(t.uri, Size(sizePx, sizePx), null)
        } else {
            val u = ContentUris.withAppendedId(Uri.parse("content://media/external/audio/albumart"), t.albumId)
            ctx.contentResolver.openInputStream(u)?.use { BitmapFactory.decodeStream(it) }
        }
    } catch (e: Exception) {
        null
    }
}
