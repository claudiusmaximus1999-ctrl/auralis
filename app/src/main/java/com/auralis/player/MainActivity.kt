package com.auralis.player

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.media.audiofx.AudioEffect
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors

class MainActivity : AppCompatActivity() {

    // ---- library state ----
    private var allTracks: List<Track> = emptyList()
    private var byId: Map<Long, Track> = emptyMap()
    private var playable: List<Track> = emptyList()
    private var tab = 0
    private var drillTitle: String? = null
    private var drillTracks: List<Track>? = null
    private var query = ""
    private val adapter = RowAdapter()

    // ---- player state ----
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private var pendingUri: Uri? = null
    private val ui = Handler(Looper.getMainLooper())
    private var userSeeking = false

    private val speeds = floatArrayOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f)
    private var speedIdx = 2
    private val sleepOptions = intArrayOf(0, 15, 30, 60)
    private var sleepIdx = 0
    private val sleepRunnable = Runnable {
        controller?.pause()
        sleepIdx = 0
        ovSleep.text = "Sleep: off"
    }

    // ---- views ----
    private lateinit var status: TextView
    private lateinit var tabs: List<TextView>
    private lateinit var overlay: View
    private lateinit var miniArt: ImageView
    private lateinit var nowTitle: TextView
    private lateinit var nowArtist: TextView
    private lateinit var miniPlay: TextView
    private lateinit var ovArt: ImageView
    private lateinit var ovTitle: TextView
    private lateinit var ovArtist: TextView
    private lateinit var ovSeek: SeekBar
    private lateinit var ovPos: TextView
    private lateinit var ovDur: TextView
    private lateinit var ovPlay: TextView
    private lateinit var ovShuffle: TextView
    private lateinit var ovRepeat: TextView
    private lateinit var ovSpeed: TextView
    private lateinit var ovSleep: TextView

    private val backCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            if (overlay.visibility == View.VISIBLE) {
                overlay.visibility = View.GONE
            } else if (drillTracks != null) {
                drillTracks = null
                drillTitle = null
                refresh()
            }
            updateBack()
        }
    }

    private val audioPermission: String
        get() = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
        else Manifest.permission.READ_EXTERNAL_STORAGE

    private val askAudio =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) loadTracks() else status.text = "Allow audio access to see your music."
        }
    private val askNotif =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    private val ticker = object : Runnable {
        override fun run() {
            val c = controller
            if (c != null && !userSeeking) {
                val d = c.duration
                if (d > 0) {
                    ovSeek.max = d.toInt()
                    ovSeek.progress = c.currentPosition.toInt()
                    ovDur.text = RowAdapter.format(d)
                }
                ovPos.text = RowAdapter.format(c.currentPosition)
            }
            ui.postDelayed(this, 500)
        }
    }

    private val playerListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = refreshNowPlaying()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        onBackPressedDispatcher.addCallback(this, backCallback)

        status = findViewById(R.id.status)
        overlay = findViewById(R.id.overlay)
        miniArt = findViewById(R.id.miniArt)
        nowTitle = findViewById(R.id.nowTitle)
        nowArtist = findViewById(R.id.nowArtist)
        miniPlay = findViewById(R.id.miniPlay)
        ovArt = findViewById(R.id.ovArt)
        ovTitle = findViewById(R.id.ovTitle)
        ovArtist = findViewById(R.id.ovArtist)
        ovSeek = findViewById(R.id.ovSeek)
        ovPos = findViewById(R.id.ovPos)
        ovDur = findViewById(R.id.ovDur)
        ovPlay = findViewById(R.id.ovPlay)
        ovShuffle = findViewById(R.id.ovShuffle)
        ovRepeat = findViewById(R.id.ovRepeat)
        ovSpeed = findViewById(R.id.ovSpeed)
        ovSleep = findViewById(R.id.ovSleep)

        findViewById<RecyclerView>(R.id.list).apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = this@MainActivity.adapter
        }

        findViewById<EditText>(R.id.search).addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) {
                query = s?.toString().orEmpty()
                refresh()
            }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })

        tabs = listOf(R.id.tab0, R.id.tab1, R.id.tab2, R.id.tab3).map { findViewById<TextView>(it) }
        tabs.forEachIndexed { i, v ->
            v.setOnClickListener {
                tab = i
                drillTracks = null
                drillTitle = null
                refresh()
            }
        }
        status.setOnClickListener {
            if (drillTracks != null) {
                drillTracks = null
                drillTitle = null
                refresh()
            }
        }

        findViewById<View>(R.id.miniBar).setOnClickListener {
            overlay.visibility = View.VISIBLE
            updateBack()
        }
        findViewById<View>(R.id.ovClose).setOnClickListener {
            overlay.visibility = View.GONE
            updateBack()
        }

        val togglePlay = View.OnClickListener {
            controller?.let { if (it.isPlaying) it.pause() else it.play() }
        }
        miniPlay.setOnClickListener(togglePlay)
        ovPlay.setOnClickListener(togglePlay)
        findViewById<View>(R.id.ovNext).setOnClickListener { controller?.seekToNextMediaItem() }
        findViewById<View>(R.id.ovPrev).setOnClickListener { controller?.seekToPreviousMediaItem() }
        ovShuffle.setOnClickListener {
            controller?.let { it.shuffleModeEnabled = !it.shuffleModeEnabled }
        }
        ovRepeat.setOnClickListener {
            controller?.let {
                it.repeatMode = when (it.repeatMode) {
                    Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                    Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                    else -> Player.REPEAT_MODE_OFF
                }
            }
        }
        ovSpeed.setOnClickListener {
            speedIdx = (speedIdx + 1) % speeds.size
            controller?.setPlaybackSpeed(speeds[speedIdx])
            ovSpeed.text = "Speed ${speeds[speedIdx]}x"
        }
        ovSleep.setOnClickListener {
            sleepIdx = (sleepIdx + 1) % sleepOptions.size
            ui.removeCallbacks(sleepRunnable)
            val minutes = sleepOptions[sleepIdx]
            if (minutes > 0) {
                ui.postDelayed(sleepRunnable, minutes * 60_000L)
                ovSleep.text = "Sleep: ${minutes}m"
            } else {
                ovSleep.text = "Sleep: off"
            }
        }
        findViewById<View>(R.id.ovEq).setOnClickListener {
            val i = Intent(AudioEffect.ACTION_DISPLAY_AUDIO_EFFECT_CONTROL_PANEL)
                .putExtra(AudioEffect.EXTRA_PACKAGE_NAME, packageName)
                .putExtra(AudioEffect.EXTRA_CONTENT_TYPE, AudioEffect.CONTENT_TYPE_MUSIC)
                .putExtra(AudioEffect.EXTRA_AUDIO_SESSION, 0)
            try {
                startActivity(i)
            } catch (e: ActivityNotFoundException) {
                Toast.makeText(this, "No system equalizer found on this phone", Toast.LENGTH_LONG).show()
            }
        }
        ovSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                if (fromUser) ovPos.text = RowAdapter.format(p.toLong())
            }
            override fun onStartTrackingTouch(s: SeekBar?) { userSeeking = true }
            override fun onStopTrackingTouch(s: SeekBar?) {
                controller?.seekTo(ovSeek.progress.toLong())
                userSeeking = false
            }
        })

        pendingUri = intent?.data
        highlightTabs()
        ensurePermissions()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.data?.let { playSingle(it) }
    }

    override fun onStart() {
        super.onStart()
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        val f = MediaController.Builder(this, token).buildAsync()
        controllerFuture = f
        f.addListener({
            controller = f.get().also {
                it.addListener(playerListener)
                refreshNowPlaying()
            }
            pendingUri?.let { u -> playSingle(u); pendingUri = null }
        }, MoreExecutors.directExecutor())
        ui.post(ticker)
    }

    override fun onStop() {
        ui.removeCallbacks(ticker)
        controller?.removeListener(playerListener)
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controller = null
        super.onStop()
    }

    private fun ensurePermissions() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) askNotif.launch(Manifest.permission.POST_NOTIFICATIONS)

        if (ContextCompat.checkSelfPermission(this, audioPermission) == PackageManager.PERMISSION_GRANTED)
            loadTracks() else askAudio.launch(audioPermission)
    }

    private fun loadTracks() {
        status.text = "Scanning…"
        Thread {
            val list = AudioScanner.scan(this)
            runOnUiThread {
                allTracks = list
                byId = list.associateBy { it.id }
                refresh()
            }
        }.start()
    }

    // ---------------- list building ----------------

    private fun highlightTabs() {
        tabs.forEachIndexed { i, v ->
            v.setTextColor(if (i == tab) 0xFFFF4DA6.toInt() else 0xFF9E8FBF.toInt())
        }
    }

    private fun trackRow(t: Track, index: Int) = Row(
        title = t.title,
        sub = "${t.artist} • ${RowAdapter.format(t.durationMs)}",
        artTrack = t,
        onClick = { playFromList(index) }
    )

    private fun refresh() {
        highlightTabs()
        val q = query.trim().lowercase()
        fun matches(t: Track) = q.isEmpty() ||
            t.title.lowercase().contains(q) ||
            t.artist.lowercase().contains(q) ||
            t.album.lowercase().contains(q)

        val rows = ArrayList<Row>()
        val drilled = drillTracks
        if (drilled != null) {
            val list = drilled.filter { matches(it) }
            playable = list
            list.forEachIndexed { i, t -> rows.add(trackRow(t, i)) }
            status.text = "‹ Back   ${drillTitle ?: ""} · ${list.size} songs"
        } else {
            val base = allTracks.filter { matches(it) }
            if (tab == 0) {
                playable = base
                base.forEachIndexed { i, t -> rows.add(trackRow(t, i)) }
                status.text = "${base.size} songs"
            } else {
                val groups: Map<String, List<Track>> = when (tab) {
                    1 -> base.groupBy { it.album }
                    2 -> base.groupBy { it.artist }
                    else -> base.groupBy { it.folder }
                }
                for ((key, list) in groups.toSortedMap(String.CASE_INSENSITIVE_ORDER)) {
                    val name = if (tab == 3) key.substringAfterLast('/') else key
                    val sub = if (tab == 3) "${list.size} songs · $key" else "${list.size} songs"
                    rows.add(Row(name, sub, list.first()) {
                        drillTitle = name
                        drillTracks = list
                        refresh()
                    })
                }
                status.text = "${rows.size} ${listOf("", "albums", "artists", "folders")[tab]}"
            }
        }
        adapter.submit(rows)
        updateBack()
    }

    private fun updateBack() {
        backCallback.isEnabled = overlay.visibility == View.VISIBLE || drillTracks != null
    }

    // ---------------- playback ----------------

    private fun toItem(t: Track) = MediaItem.Builder()
        .setMediaId(t.id.toString())
        .setUri(t.uri)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(t.title)
                .setArtist(t.artist)
                .setAlbumTitle(t.album)
                .build()
        ).build()

    private fun playFromList(position: Int) {
        val c = controller ?: return
        if (position !in playable.indices) return
        c.setMediaItems(playable.map { toItem(it) }, position, 0L)
        c.prepare()
        c.play()
    }

    private fun playSingle(uri: Uri) {
        val c = controller ?: run { pendingUri = uri; return }
        c.setMediaItem(MediaItem.fromUri(uri))
        c.prepare()
        c.play()
    }

    private fun refreshNowPlaying() {
        val c = controller ?: return
        val md = c.mediaMetadata
        val track = c.currentMediaItem?.mediaId?.toLongOrNull()?.let { byId[it] }
        val title = md.title ?: "Nothing playing"
        val artist = md.artist ?: ""
        nowTitle.text = title
        nowArtist.text = artist
        ovTitle.text = title
        ovArtist.text = artist
        if (ovArt.tag != "${track?.id}_512") ArtLoader.load(this, track, ovArt, 512)
        if (miniArt.tag != "${track?.id}_160") ArtLoader.load(this, track, miniArt, 160)
        val symbol = if (c.isPlaying) "⏸" else "▶"
        miniPlay.text = symbol
        ovPlay.text = symbol
        ovShuffle.alpha = if (c.shuffleModeEnabled) 1f else 0.4f
        ovRepeat.text = if (c.repeatMode == Player.REPEAT_MODE_ONE) "🔂" else "🔁"
        ovRepeat.alpha = if (c.repeatMode == Player.REPEAT_MODE_OFF) 0.4f else 1f
    }
}
