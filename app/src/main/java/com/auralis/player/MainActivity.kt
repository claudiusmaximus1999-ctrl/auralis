package com.auralis.player

import android.Manifest
import android.animation.ArgbEvaluator
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.GradientDrawable
import android.media.audiofx.AudioEffect
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.EditText
import android.widget.ImageView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.palette.graphics.Palette
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import java.util.Calendar

class MainActivity : AppCompatActivity() {

    // ---- library state ----
    private var allTracks: List<Track> = emptyList()
    private var byId: Map<Long, Track> = emptyMap()
    private var playable: List<Track> = emptyList()
    private var tab = 0
    private var drillTitle: String? = null
    private var drillTracks: List<Track>? = null
    private var query = ""
    private var gridMode = false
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

    private val defaultColor = 0xFF2A0B5E.toInt()
    private val baseColor = 0xFF0B0615.toInt()
    private var overlayColor = defaultColor
    private var lastArtId = -2L
    private var obPermanentDenied = false
    private lateinit var spin: ObjectAnimator
    private lateinit var pulse: ObjectAnimator

    // ---- views ----
    private lateinit var listView: RecyclerView
    private lateinit var status: TextView
    private lateinit var stats: TextView
    private lateinit var tabs: List<TextView>
    private lateinit var overlay: View
    private lateinit var onboard: View
    private lateinit var obBody: TextView
    private lateinit var obAllow: TextView
    private lateinit var miniArt: ImageView
    private lateinit var miniFill: View
    private lateinit var miniEq: VisualizerView
    private lateinit var nowTitle: TextView
    private lateinit var nowArtist: TextView
    private lateinit var miniPlay: TextView
    private lateinit var ovArt: ImageView
    private lateinit var ovViz: VisualizerView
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
                refresh(animate = true)
            }
            updateBack()
        }
    }

    private val audioPermission: String
        get() = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
        else Manifest.permission.READ_EXTERNAL_STORAGE

    private fun hasAudio() =
        ContextCompat.checkSelfPermission(this, audioPermission) == PackageManager.PERMISSION_GRANTED

    private val askAudio =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                onboard.visibility = View.GONE
                pulse.cancel()
                loadTracks()
                askNotificationsIfNeeded()
            } else {
                showOnboarding(afterDenial = true)
            }
        }
    private val askNotif =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    private val ticker = object : Runnable {
        override fun run() {
            val c = controller
            if (c != null) {
                val d = c.duration
                val p = c.currentPosition
                if (d > 0) {
                    miniFill.pivotX = 0f
                    miniFill.scaleX = (p.toFloat() / d).coerceIn(0f, 1f)
                    if (!userSeeking) {
                        ovSeek.max = d.toInt()
                        ovSeek.progress = p.toInt()
                        ovDur.text = RowAdapter.format(d)
                    }
                }
                if (!userSeeking) ovPos.text = RowAdapter.format(p)
            }
            ui.postDelayed(this, 400)
        }
    }

    private val playerListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = refreshNowPlaying()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        onBackPressedDispatcher.addCallback(this, backCallback)

        listView = findViewById(R.id.list)
        status = findViewById(R.id.status)
        stats = findViewById(R.id.stats)
        overlay = findViewById(R.id.overlay)
        onboard = findViewById(R.id.onboard)
        obBody = findViewById(R.id.obBody)
        obAllow = findViewById(R.id.obAllow)
        miniArt = findViewById(R.id.miniArt)
        miniFill = findViewById(R.id.miniFill)
        miniEq = findViewById(R.id.miniEq)
        nowTitle = findViewById(R.id.nowTitle)
        nowArtist = findViewById(R.id.nowArtist)
        miniPlay = findViewById(R.id.miniPlay)
        ovArt = findViewById(R.id.ovArt)
        ovViz = findViewById(R.id.ovViz)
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

        miniEq.barCount = 5
        ovViz.barCount = 32
        listView.adapter = adapter
        findViewById<TextView>(R.id.greeting).text = greeting()
        applyOverlayBackground(defaultColor)

        // vinyl that spins while music plays
        spin = ObjectAnimator.ofFloat(ovArt, View.ROTATION, 0f, 360f).apply {
            duration = 18_000
            interpolator = LinearInterpolator()
            repeatCount = ValueAnimator.INFINITE
        }
        // breathing logo on the permission screen
        pulse = ObjectAnimator.ofPropertyValuesHolder(
            findViewById<View>(R.id.obLogo),
            android.animation.PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, 1.18f),
            android.animation.PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, 1.18f)
        ).apply {
            duration = 900
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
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
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                tab = i
                drillTracks = null
                drillTitle = null
                refresh(animate = true)
            }
        }
        status.setOnClickListener {
            if (drillTracks != null) {
                drillTracks = null
                drillTitle = null
                refresh(animate = true)
            }
        }
        findViewById<View>(R.id.shuffleAll).setOnClickListener { shuffleAll() }

        findViewById<View>(R.id.miniBar).setOnClickListener {
            overlay.visibility = View.VISIBLE
            updateBack()
        }
        findViewById<View>(R.id.ovClose).setOnClickListener {
            overlay.visibility = View.GONE
            updateBack()
        }

        val togglePlay = View.OnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            controller?.let { c -> if (c.isPlaying) c.pause() else c.play() }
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

        obAllow.setOnClickListener {
            if (obPermanentDenied) {
                startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                        .setData(Uri.fromParts("package", packageName, null))
                )
            } else {
                askAudio.launch(audioPermission)
            }
        }

        pendingUri = intent?.data
        refresh()

        // Ask for audio access the moment the app opens.
        if (hasAudio()) {
            loadTracks()
            askNotificationsIfNeeded()
        } else {
            showOnboarding(afterDenial = false)
            askAudio.launch(audioPermission)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.data?.let { playSingle(it) }
    }

    override fun onStart() {
        super.onStart()
        // Came back from system settings after granting access?
        if (hasAudio() && onboard.visibility == View.VISIBLE) {
            onboard.visibility = View.GONE
            pulse.cancel()
            loadTracks()
            askNotificationsIfNeeded()
        }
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

    override fun onDestroy() {
        spin.cancel()
        pulse.cancel()
        ui.removeCallbacks(sleepRunnable)
        super.onDestroy()
    }

    // ---------------- permissions ----------------

    private fun showOnboarding(afterDenial: Boolean) {
        onboard.visibility = View.VISIBLE
        if (!pulse.isStarted) pulse.start()
        if (afterDenial) {
            obPermanentDenied = !ActivityCompat.shouldShowRequestPermissionRationale(this, audioPermission)
            if (obPermanentDenied) {
                obBody.text = "Audio access is turned off. Open settings, tap Permissions, and allow Music and audio."
                obAllow.text = "Open settings"
            } else {
                obBody.text = "Without access Auralis can't see your songs. Tap below and choose Allow."
                obAllow.text = "Allow access"
            }
        }
    }

    private fun askNotificationsIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) askNotif.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun loadTracks() {
        status.text = "Scanning your music…"
        Thread {
            val list = AudioScanner.scan(this)
            runOnUiThread {
                allTracks = list
                byId = list.associateBy { it.id }
                stats.text = "${list.size} songs · ${list.map { it.artist }.toSet().size} artists · " +
                    "${list.map { it.album }.toSet().size} albums"
                refresh(animate = true)
            }
        }.start()
    }

    private fun greeting(): String {
        val h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        return when {
            h < 5 -> "Late night vibes 🌙"
            h < 12 -> "Good morning ☀️"
            h < 18 -> "Good afternoon 🎧"
            else -> "Good evening 🌆"
        }
    }

    // ---------------- list building ----------------

    private fun highlightTabs() {
        tabs.forEachIndexed { i, v ->
            v.setBackgroundResource(if (i == tab) R.drawable.bg_btn_grad else R.drawable.bg_chip)
            v.setTextColor(if (i == tab) 0xFFFFFFFF.toInt() else 0xFF9E8FBF.toInt())
        }
    }

    private fun trackRow(t: Track, index: Int) = Row(
        title = t.title,
        sub = "${t.artist} • ${RowAdapter.format(t.durationMs)}",
        artTrack = t,
        trackId = t.id,
        onClick = { playFromList(index) }
    )

    private fun refresh(animate: Boolean = false) {
        highlightTabs()
        val q = query.trim().lowercase()
        fun matches(t: Track) = q.isEmpty() ||
            t.title.lowercase().contains(q) ||
            t.artist.lowercase().contains(q) ||
            t.album.lowercase().contains(q)

        val rows = ArrayList<Row>()
        val drilled = drillTracks
        val wantGrid = drilled == null && tab != 0
        if (wantGrid != gridMode || listView.layoutManager == null) {
            gridMode = wantGrid
            adapter.grid = wantGrid
            listView.layoutManager =
                if (wantGrid) GridLayoutManager(this, 2) else LinearLayoutManager(this)
        }

        if (drilled != null) {
            val list = drilled.filter { matches(it) }
            playable = list
            list.forEachIndexed { i, t -> rows.add(trackRow(t, i)) }
            status.text = "‹ Back    ${drillTitle ?: ""} · ${list.size} songs"
        } else {
            val base = allTracks.filter { matches(it) }
            if (tab == 0) {
                playable = base
                base.forEachIndexed { i, t -> rows.add(trackRow(t, i)) }
                status.text = if (allTracks.isEmpty() && hasAudio()) "No audio files found" else "${base.size} songs"
            } else {
                val groups: Map<String, List<Track>> = when (tab) {
                    1 -> base.groupBy { it.album }
                    2 -> base.groupBy { it.artist }
                    else -> base.groupBy { it.folder }
                }
                for ((key, list) in groups.toSortedMap(String.CASE_INSENSITIVE_ORDER)) {
                    val name = if (tab == 3) key.substringAfterLast('/') else key
                    val sub = if (tab == 3) "${list.size} songs" else "${list.size} songs"
                    rows.add(Row(name, sub, list.first(), null) {
                        drillTitle = name
                        drillTracks = list
                        refresh(animate = true)
                    })
                }
                status.text = "${rows.size} ${listOf("", "albums", "artists", "folders")[tab]}"
            }
        }
        adapter.submit(rows)
        if (animate) listView.scheduleLayoutAnimation()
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

    private fun shuffleAll() {
        val c = controller ?: return
        if (allTracks.isEmpty()) {
            Toast.makeText(this, "No songs yet", Toast.LENGTH_SHORT).show()
            return
        }
        c.shuffleModeEnabled = true
        c.setMediaItems(allTracks.map { toItem(it) }, allTracks.indices.random(), 0L)
        c.prepare()
        c.play()
    }

    private fun playSingle(uri: Uri) {
        val c = controller ?: run { pendingUri = uri; return }
        c.setMediaItem(MediaItem.fromUri(uri))
        c.prepare()
        c.play()
    }

    private fun applyOverlayBackground(color: Int) {
        overlayColor = color
        overlay.background =
            GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(color, baseColor))
    }

    private fun animateOverlayColor(target: Int) {
        ValueAnimator.ofObject(ArgbEvaluator(), overlayColor, target).apply {
            duration = 600
            addUpdateListener { applyOverlayBackground(it.animatedValue as Int) }
            start()
        }
    }

    private fun refreshNowPlaying() {
        val c = controller ?: return
        val md = c.mediaMetadata
        val track = c.currentMediaItem?.mediaId?.toLongOrNull()?.let { byId[it] }
        val playing = c.isPlaying

        nowTitle.text = md.title ?: "Nothing playing"
        nowArtist.text = md.artist ?: "Tap a song to start"
        ovTitle.text = md.title ?: "Nothing playing"
        ovArtist.text = md.artist ?: ""

        val artId = track?.id ?: -1L
        if (artId != lastArtId) {
            lastArtId = artId
            ArtLoader.load(this, track, ovArt, 512)
            ArtLoader.load(this, track, miniArt, 160)
            if (track != null) {
                ArtLoader.bitmap(this, track, 256) { bmp ->
                    if (bmp != null) {
                        Palette.from(bmp).generate { p ->
                            val picked = p?.getDarkVibrantColor(p.getDarkMutedColor(defaultColor)) ?: defaultColor
                            animateOverlayColor(picked)
                        }
                    } else {
                        animateOverlayColor(defaultColor)
                    }
                }
            } else {
                animateOverlayColor(defaultColor)
            }
        }

        val symbol = if (playing) "⏸" else "▶"
        miniPlay.text = symbol
        ovPlay.text = symbol
        miniEq.active = playing
        ovViz.active = playing
        adapter.setPlaying(track?.id, playing)

        if (playing) {
            if (!spin.isStarted) spin.start() else if (spin.isPaused) spin.resume()
        } else if (spin.isRunning) {
            spin.pause()
        }

        ovShuffle.alpha = if (c.shuffleModeEnabled) 1f else 0.4f
        ovRepeat.text = if (c.repeatMode == Player.REPEAT_MODE_ONE) "🔂" else "🔁"
        ovRepeat.alpha = if (c.repeatMode == Player.REPEAT_MODE_OFF) 0.4f else 1f
    }
}
