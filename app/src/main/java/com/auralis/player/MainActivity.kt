package com.auralis.player

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.widget.Button
import android.widget.EditText
import android.widget.SeekBar
import android.widget.TextView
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

    private var allTracks: List<Track> = emptyList()
    private var shown: List<Track> = emptyList()
    private lateinit var adapter: TrackAdapter

    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private var pendingUri: Uri? = null

    private val ui = Handler(Looper.getMainLooper())
    private var userSeeking = false

    private lateinit var status: TextView
    private lateinit var nowTitle: TextView
    private lateinit var nowArtist: TextView
    private lateinit var seek: SeekBar
    private lateinit var btnPlay: Button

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
                    seek.max = d.toInt()
                    seek.progress = c.currentPosition.toInt()
                }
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

        status = findViewById(R.id.status)
        nowTitle = findViewById(R.id.nowTitle)
        nowArtist = findViewById(R.id.nowArtist)
        seek = findViewById(R.id.seek)
        btnPlay = findViewById(R.id.btnPlay)

        adapter = TrackAdapter { pos -> playFromList(pos) }
        findViewById<RecyclerView>(R.id.list).apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = this@MainActivity.adapter
        }

        findViewById<EditText>(R.id.search).addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) = applyFilter(s?.toString().orEmpty())
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })

        btnPlay.setOnClickListener {
            controller?.let { if (it.isPlaying) it.pause() else it.play() }
        }
        findViewById<Button>(R.id.btnNext).setOnClickListener { controller?.seekToNextMediaItem() }
        findViewById<Button>(R.id.btnPrev).setOnClickListener { controller?.seekToPreviousMediaItem() }
        findViewById<Button>(R.id.btnShuffle).setOnClickListener {
            controller?.let { it.shuffleModeEnabled = !it.shuffleModeEnabled }
        }
        findViewById<Button>(R.id.btnRepeat).setOnClickListener {
            controller?.let {
                it.repeatMode = when (it.repeatMode) {
                    Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                    Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                    else -> Player.REPEAT_MODE_OFF
                }
            }
        }
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {}
            override fun onStartTrackingTouch(s: SeekBar?) { userSeeking = true }
            override fun onStopTrackingTouch(s: SeekBar?) {
                controller?.seekTo(seek.progress.toLong())
                userSeeking = false
            }
        })

        pendingUri = intent?.data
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
                applyFilter(findViewById<EditText>(R.id.search).text.toString())
            }
        }.start()
    }

    private fun applyFilter(q: String) {
        val query = q.trim().lowercase()
        shown = if (query.isEmpty()) allTracks else allTracks.filter {
            it.title.lowercase().contains(query) || it.artist.lowercase().contains(query)
        }
        adapter.submit(shown)
        status.text = "${shown.size} tracks"
    }

    private fun toItem(t: Track) = MediaItem.Builder()
        .setMediaId(t.id.toString())
        .setUri(t.uri)
        .setMediaMetadata(
            MediaMetadata.Builder().setTitle(t.title).setArtist(t.artist).build()
        ).build()

    private fun playFromList(position: Int) {
        val c = controller ?: return
        c.setMediaItems(shown.map { toItem(it) }, position, 0L)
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
        nowTitle.text = md.title ?: "Nothing playing"
        nowArtist.text = md.artist ?: ""
        btnPlay.text = if (c.isPlaying) "Pause" else "Play"
    }
}
