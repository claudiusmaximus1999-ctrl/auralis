package com.auralis.player

import android.Manifest
import android.animation.ArgbEvaluator
import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
import android.app.RecoverableSecurityException
import android.content.ActivityNotFoundException
import android.content.ClipData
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
import android.provider.MediaStore
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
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

    private val store by lazy { Store(this) }

    // ---- library state ----
    private var scanned: List<Track> = emptyList()      // everything on the phone
    private var allTracks: List<Track> = emptyList()    // what the user can see (WhatsApp hidden)
    private var byId: Map<Long, Track> = emptyMap()
    private var playable: List<Track> = emptyList()
    private var tab = 0
    private var drillTitle: String? = null
    private var drillSource: (() -> List<Track>)? = null
    private var drillPlaylistId: String? = null
    private var query = ""
    private var gridMode = false
    private val adapter = RowAdapter()

    // ---- selection ----
    private var selectionMode = false
    private val selected = LinkedHashSet<Long>()

    // ---- delete ----
    private var deleting: List<Track> = emptyList()
    private val legacyQueue = ArrayList<Track>()
    private val legacyDeleted = HashSet<Long>()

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
        ovSleep.setText(R.string.sleep_off)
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
    private lateinit var sortBtn: TextView
    private lateinit var tabs: List<TextView>
    private lateinit var selBar: View
    private lateinit var selCount: TextView
    private lateinit var actionBar: View
    private lateinit var actRemove: View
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
            when {
                selectionMode -> exitSelection()
                overlay.visibility == View.VISIBLE -> overlay.visibility = View.GONE
                drillSource != null -> {
                    clearDrill()
                    refresh(animate = true)
                }
            }
            updateBack()
        }
    }

    // ---------------- permissions & result launchers ----------------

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

    private val askWrite =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
            if (ok) startDelete(deleting) else toast(R.string.del_cancelled)
        }

    private val deleteLauncher =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
            if (Build.VERSION.SDK_INT >= 30) {
                if (res.resultCode == RESULT_OK) finishDelete(deleting) else toast(R.string.del_cancelled)
            } else {
                if (res.resultCode == RESULT_OK) {
                    legacyDeleteNext()
                } else {
                    legacyQueue.clear()
                    finishDelete(deleting.filter { it.id in legacyDeleted })
                }
            }
        }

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

    // ---------------- lifecycle ----------------

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        onBackPressedDispatcher.addCallback(this, backCallback)

        listView = findViewById(R.id.list)
        status = findViewById(R.id.status)
        stats = findViewById(R.id.stats)
        sortBtn = findViewById(R.id.sortBtn)
        selBar = findViewById(R.id.selBar)
        selCount = findViewById(R.id.selCount)
        actionBar = findViewById(R.id.actionBar)
        actRemove = findViewById(R.id.actRemove)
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

        spin = ObjectAnimator.ofFloat(ovArt, View.ROTATION, 0f, 360f).apply {
            duration = 18_000
            interpolator = LinearInterpolator()
            repeatCount = ValueAnimator.INFINITE
        }
        pulse = ObjectAnimator.ofPropertyValuesHolder(
            findViewById<View>(R.id.obLogo),
            PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, 1.18f),
            PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, 1.18f)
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

        tabs = listOf(R.id.tab0, R.id.tab1, R.id.tab2, R.id.tab3, R.id.tab4)
            .map { findViewById<TextView>(it) }
        tabs.forEachIndexed { i, v ->
            v.setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                if (selectionMode) exitSelection()
                tab = i
                clearDrill()
                refresh(animate = true)
            }
        }
        status.setOnClickListener {
            if (drillSource != null) {
                if (selectionMode) exitSelection()
                clearDrill()
                refresh(animate = true)
            }
        }
        findViewById<View>(R.id.shuffleAll).setOnClickListener { shuffleAll() }
        findViewById<View>(R.id.settingsBtn).setOnClickListener { showSettings() }
        sortBtn.setOnClickListener { showSortDialog() }

        // selection bars
        findViewById<View>(R.id.selClose).setOnClickListener { exitSelection() }
        findViewById<View>(R.id.selAll).setOnClickListener { selectAll() }
        findViewById<View>(R.id.actAdd).setOnClickListener { showAddToPlaylist() }
        findViewById<View>(R.id.actShare).setOnClickListener { shareSelected() }
        findViewById<View>(R.id.actDelete).setOnClickListener { confirmDelete() }
        actRemove.setOnClickListener { removeFromPlaylist() }

        // player UI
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
            ovSpeed.text = getString(R.string.speed_fmt, speeds[speedIdx].toString())
        }
        ovSleep.setOnClickListener {
            sleepIdx = (sleepIdx + 1) % sleepOptions.size
            ui.removeCallbacks(sleepRunnable)
            val minutes = sleepOptions[sleepIdx]
            if (minutes > 0) {
                ui.postDelayed(sleepRunnable, minutes * 60_000L)
                ovSleep.text = getString(R.string.sleep_fmt, minutes)
            } else {
                ovSleep.setText(R.string.sleep_off)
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
                toast(R.string.no_eq)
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
        updateSortLabel()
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

    // ---------------- helpers ----------------

    private fun toast(res: Int) = Toast.makeText(this, res, Toast.LENGTH_SHORT).show()
    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun greeting(): String {
        val h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        return getString(
            when {
                h < 5 -> R.string.greet_night
                h < 12 -> R.string.greet_morning
                h < 18 -> R.string.greet_afternoon
                else -> R.string.greet_evening
            }
        )
    }

    private fun isWhatsApp(t: Track) = t.folder.contains("whatsapp", ignoreCase = true)
    private fun visible(t: Track) = store.showWhatsApp || !isWhatsApp(t)

    private fun clearDrill() {
        drillSource = null
        drillTitle = null
        drillPlaylistId = null
    }

    // ---------------- permission screen ----------------

    private fun showOnboarding(afterDenial: Boolean) {
        onboard.visibility = View.VISIBLE
        if (!pulse.isStarted) pulse.start()
        if (afterDenial) {
            obPermanentDenied = !ActivityCompat.shouldShowRequestPermissionRationale(this, audioPermission)
            if (obPermanentDenied) {
                obBody.setText(R.string.ob_denied_perm)
                obAllow.setText(R.string.ob_open_settings)
            } else {
                obBody.setText(R.string.ob_denied)
                obAllow.setText(R.string.ob_allow)
            }
        }
    }

    private fun askNotificationsIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) askNotif.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    // ---------------- loading, filtering, sorting ----------------

    private fun loadTracks() {
        status.setText(R.string.scanning)
        Thread {
            val list = AudioScanner.scan(this)
            runOnUiThread {
                scanned = list
                byId = list.associateBy { it.id }
                applyVisibility()
                refresh(animate = true)
            }
        }.start()
    }

    private fun applyVisibility() {
        allTracks = scanned.filter { visible(it) }
        stats.text = getString(
            R.string.stats_fmt,
            allTracks.size,
            allTracks.map { it.artist }.toSet().size,
            allTracks.map { it.album }.toSet().size
        )
    }

    private fun sortTracks(list: List<Track>): List<Track> = when (store.sortMode) {
        1 -> list.sortedByDescending { it.title.lowercase() }
        2 -> list.sortedBy { it.dateAdded }
        3 -> list.sortedByDescending { it.dateAdded }
        4 -> list.sortedBy { it.durationMs }
        5 -> list.sortedByDescending { it.durationMs }
        else -> list.sortedBy { it.title.lowercase() }
    }

    private fun sortLabels() = arrayOf(
        getString(R.string.sort_az), getString(R.string.sort_za),
        getString(R.string.sort_oldest), getString(R.string.sort_newest),
        getString(R.string.sort_shortest), getString(R.string.sort_longest)
    )

    private fun updateSortLabel() {
        val short = listOf(
            R.string.sort_short_az, R.string.sort_short_za,
            R.string.sort_short_oldest, R.string.sort_short_newest,
            R.string.sort_short_shortest, R.string.sort_short_longest
        )[store.sortMode.coerceIn(0, 5)]
        sortBtn.text = "⇅ " + getString(short)
    }

    private fun showSortDialog() {
        AlertDialog.Builder(this)
            .setTitle(R.string.sort_title)
            .setSingleChoiceItems(sortLabels(), store.sortMode) { dialog, which ->
                store.sortMode = which
                updateSortLabel()
                dialog.dismiss()
                refresh(animate = true)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun showSettings() {
        AlertDialog.Builder(this)
            .setTitle(R.string.settings_title)
            .setMultiChoiceItems(
                arrayOf(getString(R.string.set_whatsapp)),
                booleanArrayOf(store.showWhatsApp)
            ) { _, _, checked ->
                store.showWhatsApp = checked
                applyVisibility()
                refresh(animate = true)
            }
            .setPositiveButton(R.string.ok, null)
            .show()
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
        onClick = { if (selectionMode) toggle(t.id) else playFromList(index) },
        onLongClick = { if (selectionMode) toggle(t.id) else startSelection(t.id) }
    )

    private fun openDrill(title: String, playlistId: String?, source: () -> List<Track>) {
        drillTitle = title
        drillPlaylistId = playlistId
        drillSource = source
        refresh(animate = true)
    }

    private fun refresh(animate: Boolean = false) {
        highlightTabs()
        val q = query.trim().lowercase()
        fun matches(t: Track) = q.isEmpty() ||
            t.title.lowercase().contains(q) ||
            t.artist.lowercase().contains(q) ||
            t.album.lowercase().contains(q)

        val rows = ArrayList<Row>()
        val src = drillSource
        val wantGrid = src == null && tab != 0
        if (wantGrid != gridMode || listView.layoutManager == null) {
            gridMode = wantGrid
            adapter.grid = wantGrid
            listView.layoutManager =
                if (wantGrid) GridLayoutManager(this, 2) else LinearLayoutManager(this)
        }
        sortBtn.visibility = if (wantGrid) View.GONE else View.VISIBLE

        if (src != null) {
            val list = sortTracks(src().filter { matches(it) })
            playable = list
            list.forEachIndexed { i, t -> rows.add(trackRow(t, i)) }
            status.text = getString(R.string.back_prefix) + "    ${drillTitle ?: ""} · " +
                getString(R.string.songs_fmt, list.size)
        } else if (tab == 0) {
            val base = sortTracks(allTracks.filter { matches(it) })
            playable = base
            base.forEachIndexed { i, t -> rows.add(trackRow(t, i)) }
            status.text = if (allTracks.isEmpty() && hasAudio() && scanned.isNotEmpty())
                getString(R.string.no_audio)
            else getString(R.string.songs_hint_fmt, base.size)
        } else if (tab == 4) {
            rows.add(
                Row(
                    title = getString(R.string.pl_new_card),
                    sub = "",
                    artTrack = null,
                    trackId = null,
                    onClick = { askPlaylistName(null) { name -> store.create(name); refresh(animate = true) } }
                )
            )
            for (pl in store.playlists) {
                val first = pl.trackIds.mapNotNull { byId[it] }.firstOrNull { visible(it) }
                rows.add(
                    Row(
                        title = pl.name,
                        sub = getString(R.string.songs_fmt, pl.trackIds.size),
                        artTrack = first,
                        trackId = null,
                        onClick = {
                            openDrill(pl.name, pl.id) {
                                (store.get(pl.id)?.trackIds ?: emptyList<Long>())
                                    .mapNotNull { byId[it] }.filter { visible(it) }
                            }
                        },
                        onLongClick = { showPlaylistOptions(pl) }
                    )
                )
            }
            status.text = getString(R.string.playlists_fmt, store.playlists.size)
        } else {
            val base = allTracks.filter { matches(it) }
            val groups: Map<String, List<Track>> = when (tab) {
                1 -> base.groupBy { it.album }
                2 -> base.groupBy { it.artist }
                else -> base.groupBy { it.folder }
            }
            for ((key, list) in groups.toSortedMap(String.CASE_INSENSITIVE_ORDER)) {
                val name = if (tab == 3) key.substringAfterLast('/') else key
                rows.add(
                    Row(
                        title = name,
                        sub = getString(R.string.songs_fmt, list.size),
                        artTrack = list.first(),
                        trackId = null,
                        onClick = {
                            openDrill(name, null) {
                                allTracks.filter {
                                    when (tab) {
                                        1 -> it.album == key
                                        2 -> it.artist == key
                                        else -> it.folder == key
                                    }
                                }
                            }
                        }
                    )
                )
            }
            status.text = getString(
                when (tab) {
                    1 -> R.string.albums_fmt
                    2 -> R.string.artists_fmt
                    else -> R.string.folders_fmt
                },
                rows.size
            )
        }
        adapter.submit(rows)
        if (animate) listView.scheduleLayoutAnimation()
        updateBack()
    }

    private fun updateBack() {
        backCallback.isEnabled =
            selectionMode || overlay.visibility == View.VISIBLE || drillSource != null
    }

    // ---------------- selection ----------------

    private fun startSelection(id: Long) {
        listView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        selectionMode = true
        selected.clear()
        selected.add(id)
        updateSelectionUi()
    }

    private fun toggle(id: Long) {
        if (!selected.remove(id)) selected.add(id)
        if (selected.isEmpty()) selectionMode = false
        updateSelectionUi()
    }

    private fun selectAll() {
        playable.forEach { selected.add(it.id) }
        updateSelectionUi()
    }

    private fun exitSelection() {
        selectionMode = false
        selected.clear()
        updateSelectionUi()
    }

    private fun updateSelectionUi() {
        val v = if (selectionMode) View.VISIBLE else View.GONE
        selBar.visibility = v
        actionBar.visibility = v
        actRemove.visibility = if (drillPlaylistId != null) View.VISIBLE else View.GONE
        selCount.text = getString(R.string.sel_count, selected.size)
        adapter.setSelection(selectionMode, selected)
        updateBack()
    }

    private fun selectedTracks(): List<Track> = selected.mapNotNull { byId[it] }

    // ---------------- playlists ----------------

    private fun askPlaylistName(initial: String?, onOk: (String) -> Unit) {
        val edit = EditText(this).apply {
            hint = getString(R.string.pl_name_hint)
            setText(initial ?: "")
            setSingleLine()
            selectAll()
        }
        val box = FrameLayout(this).apply {
            setPadding(dp(22), dp(8), dp(22), 0)
            addView(edit)
        }
        AlertDialog.Builder(this)
            .setTitle(if (initial == null) R.string.pl_new else R.string.pl_rename_title)
            .setView(box)
            .setPositiveButton(R.string.ok) { _, _ ->
                val name = edit.text.toString().trim()
                if (name.isNotEmpty()) onOk(name)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun showAddToPlaylist() {
        val ids = selected.toList()
        if (ids.isEmpty()) return
        val lists = store.playlists.toList()
        val names = ArrayList<String>()
        names.add(getString(R.string.pl_new_card))
        lists.forEach { names.add("${it.name}  (${it.trackIds.size})") }
        AlertDialog.Builder(this)
            .setTitle(R.string.act_add_title)
            .setItems(names.toTypedArray()) { _, which ->
                if (which == 0) {
                    askPlaylistName(null) { name -> addTo(store.create(name), ids) }
                } else {
                    addTo(lists[which - 1], ids)
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun addTo(pl: Playlist, ids: List<Long>) {
        val added = store.addTracks(pl, ids)
        if (added == 0) toast(getString(R.string.pl_already, pl.name))
        else toast(getString(R.string.pl_added_fmt, added, pl.name))
        exitSelection()
        refresh()
    }

    private fun removeFromPlaylist() {
        val pl = store.get(drillPlaylistId) ?: return
        store.removeTracks(pl, selected.toList())
        toast(R.string.pl_removed)
        exitSelection()
        refresh()
    }

    private fun showPlaylistOptions(pl: Playlist) {
        AlertDialog.Builder(this)
            .setTitle(pl.name)
            .setItems(arrayOf(getString(R.string.pl_rename), getString(R.string.pl_delete))) { _, which ->
                if (which == 0) {
                    askPlaylistName(pl.name) { name -> store.rename(pl, name); refresh() }
                } else {
                    AlertDialog.Builder(this)
                        .setMessage(R.string.pl_delete_q)
                        .setPositiveButton(R.string.del_confirm) { _, _ -> store.delete(pl); refresh() }
                        .setNegativeButton(R.string.cancel, null)
                        .show()
                }
            }
            .show()
    }

    // ---------------- share & delete ----------------

    private fun shareSelected() {
        val uris = ArrayList<Uri>(selectedTracks().map { it.uri })
        if (uris.isEmpty()) return
        val intent = if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        }
        intent.type = "audio/*"
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val clip = ClipData.newRawUri("audio", uris[0])
        for (i in 1 until uris.size) clip.addItem(ClipData.Item(uris[i]))
        intent.clipData = clip
        startActivity(Intent.createChooser(intent, getString(R.string.share_title)))
    }

    private fun confirmDelete() {
        val tracks = selectedTracks()
        if (tracks.isEmpty()) return
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.del_title_fmt, tracks.size))
            .setMessage(R.string.del_msg)
            .setPositiveButton(R.string.del_confirm) { _, _ -> startDelete(tracks) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun startDelete(tracks: List<Track>) {
        deleting = tracks
        if (Build.VERSION.SDK_INT >= 30) {
            val pi = MediaStore.createDeleteRequest(contentResolver, tracks.map { it.uri })
            deleteLauncher.launch(IntentSenderRequest.Builder(pi.intentSender).build())
        } else {
            if (Build.VERSION.SDK_INT < 29 &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED
            ) {
                askWrite.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                return
            }
            legacyQueue.clear()
            legacyQueue.addAll(tracks)
            legacyDeleted.clear()
            legacyDeleteNext()
        }
    }

    private fun legacyDeleteNext() {
        while (legacyQueue.isNotEmpty()) {
            val t = legacyQueue[0]
            try {
                contentResolver.delete(t.uri, null, null)
                legacyQueue.removeAt(0)
                legacyDeleted.add(t.id)
            } catch (e: SecurityException) {
                if (Build.VERSION.SDK_INT >= 29 && e is RecoverableSecurityException) {
                    deleteLauncher.launch(
                        IntentSenderRequest.Builder(e.userAction.actionIntent.intentSender).build()
                    )
                    return
                }
                toast(R.string.del_error)
                legacyQueue.clear()
                break
            }
        }
        finishDelete(deleting.filter { it.id in legacyDeleted })
    }

    private fun finishDelete(done: List<Track>) {
        if (done.isNotEmpty()) {
            store.purge(done.map { it.id }.toSet())
            toast(getString(R.string.del_done_fmt, done.size))
        }
        exitSelection()
        loadTracks()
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
            toast(R.string.no_songs_yet)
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

        val title = md.title?.toString() ?: getString(R.string.nothing_playing)
        nowTitle.text = title
        nowArtist.text = md.artist ?: getString(R.string.tap_to_start)
        ovTitle.text = title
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
