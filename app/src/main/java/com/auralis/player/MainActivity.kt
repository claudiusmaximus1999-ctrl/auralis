package com.auralis.player

import android.Manifest
import android.animation.ArgbEvaluator
import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
import android.app.RecoverableSecurityException
import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Rect
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.Settings
import android.text.Editable
import android.text.SpannableString
import android.text.Spanned
import android.text.style.RelativeSizeSpan
import android.text.TextWatcher
import android.util.TypedValue
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.palette.graphics.Palette
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import kotlin.math.abs
import org.json.JSONArray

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
    private var viewMode = -1
    private var plScreen = false
    private var searchOpen = false
    private var overlayOpen = false
    private val adapter = RowAdapter()

    // ---- selection ----
    private var selectionMode = false
    private var selShown = false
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
    }

    private val defaultColor = 0xFF2A2A2C.toInt()
    private val defaultFg = 0xFFE4E4E8.toInt()
    private var overlayFg = 0xFFE4E4E8.toInt()
    private var mixLabel = ""
    private val baseColor: Int get() = if (store.theme == 1) 0xFF000000.toInt() else 0xFF0B0615.toInt()
    private var overlayColor = defaultColor
    private var lastArtId = -2L
    private var obPermanentDenied = false
    private lateinit var pulse: ObjectAnimator
    private lateinit var sheet: Sheet

    // ---- views ----
    private lateinit var listView: RecyclerView
    private lateinit var mainTop: View
    private lateinit var plTop: View
    private lateinit var plMixBox: View
    private lateinit var plMixText: TextView
    private lateinit var plProgress: ProgressBarView
    private var amUpdate: (() -> Unit)? = null

    // ---- v1.6 state ----
    private val hay = HashMap<Long, String>()
    private var resumeDone = false
    private var miniScrub = false
    private var tintColor = 0
    private var undoAction: (() -> Unit)? = null
    private val undoHide = Runnable { hideUndo() }
    private var lyricsOn = false
    private var lyrics: LyricsData? = null
    private var lyricsTrackId = -1L
    private val lyricViews = ArrayList<TextView>()
    private var lyricIdx = -2
    private var marksKey = ""
    private var slideDir = 1
    private lateinit var searchRow: View
    private lateinit var searchEdit: EditText
    private lateinit var status: TextView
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
    private lateinit var miniPlay: ImageView
    private lateinit var ovArt: ImageView
    private lateinit var ovViz: VisualizerView
    private lateinit var ovTitle: TextView
    private lateinit var ovArtist: TextView
    private lateinit var ovSeek: SeekBar
    private lateinit var ovPos: TextView
    private lateinit var ovDur: TextView
    private lateinit var ovPlay: ImageView
    private lateinit var ovPrev: ImageView
    private lateinit var ovNext: ImageView
    private lateinit var ovEq: ImageView
    private lateinit var ovQueue: ImageView
    private lateinit var ovMore: ImageView
    private lateinit var ovClose: ImageView
    private lateinit var ovLyricLine: TextView
    private lateinit var ovArtBox: View
    private lateinit var ovPageHost: View
    private lateinit var ovPage: View
    private lateinit var ovGhost: View
    private lateinit var gArt: ImageView
    private lateinit var gTitle: TextView
    private lateinit var gArtist: TextView
    private var pageAnimating = false
    private var ghostDir = 0
    private var pageArtId = -2L
    private lateinit var queuePanel: View
    private lateinit var queueList: RecyclerView
    private lateinit var qCount: TextView
    private lateinit var qRepeatAll: ImageView
    private lateinit var qRepeatOne: ImageView
    private lateinit var qShuffle: ImageView
    private val qAdapter = RowAdapter().apply { mode = 2 }
    private var queueOpen = false
    private var qFrom = -1
    private var qTo = -1
    private val qTouch = ItemTouchHelper(object : ItemTouchHelper.Callback() {
        override fun isLongPressDragEnabled() = false
        override fun isItemViewSwipeEnabled() = false
        override fun getMovementFlags(rv: RecyclerView, vh: RecyclerView.ViewHolder): Int =
            ItemTouchHelper.Callback.makeMovementFlags(ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0)

        override fun onMove(
            rv: RecyclerView, vh: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder
        ): Boolean {
            val f = vh.bindingAdapterPosition
            val t = target.bindingAdapterPosition
            if (qFrom < 0) qFrom = f
            qTo = t
            return qAdapter.moveItem(f, t)
        }

        override fun onSwiped(vh: RecyclerView.ViewHolder, direction: Int) {}

        override fun clearView(rv: RecyclerView, vh: RecyclerView.ViewHolder) {
            super.clearView(rv, vh)
            val a = qFrom
            val b = qTo
            qFrom = -1
            qTo = -1
            if (a >= 0 && b >= 0 && a != b) controller?.moveMediaItem(a, b)
        }
    })
    private lateinit var miniShuffle: ImageView
    private lateinit var root: View
    private lateinit var miniBar: View
    private lateinit var miniSeek: View
    private lateinit var ovFav: ImageView
    private lateinit var ovLyricsScroll: ScrollView
    private lateinit var ovLyricsBody: LinearLayout
    private lateinit var ovMarks: SkipMarksView
    private lateinit var undoBar: View
    private lateinit var undoText: TextView
    private lateinit var plArt: ImageView
    private lateinit var plName: TextView
    private lateinit var plMeta: TextView

    private val touchHelper = ItemTouchHelper(object : ItemTouchHelper.Callback() {
        override fun isLongPressDragEnabled() = false
        override fun isItemViewSwipeEnabled() = false
        override fun getMovementFlags(rv: RecyclerView, vh: RecyclerView.ViewHolder): Int =
            if (adapter.mode == 2) ItemTouchHelper.Callback.makeMovementFlags(
                ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0
            ) else 0

        override fun onMove(
            rv: RecyclerView, vh: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder
        ): Boolean = adapter.moveItem(vh.bindingAdapterPosition, target.bindingAdapterPosition)

        override fun onSwiped(vh: RecyclerView.ViewHolder, direction: Int) {}

        override fun clearView(rv: RecyclerView, vh: RecyclerView.ViewHolder) {
            super.clearView(rv, vh)
            onReorderFinished()
        }
    })

    private val backCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            when {
                sheet.isOpen -> sheet.hide()
                queueOpen -> closeQueue()
                selectionMode -> exitSelection()
                overlayOpen -> closeOverlay()
                searchOpen -> closeSearch()
                drillSource != null -> {
                    slideDir = -1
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

    private val pickLyrics =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri != null) {
                try {
                    contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } catch (e: Exception) {
                    // some providers do not allow it: the folder still works for this session
                }
                store.lyricsTree = uri.toString()
                toast(R.string.lyr_folder_set)
                lyricsTrackId = -1L
                reindexLyrics()
                if (store.lyricsTree != null) loadLyrics()
            }
        }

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
                    if (!miniScrub) miniFill.scaleX = (p.toFloat() / d).coerceIn(0f, 1f)
                    if (!userSeeking) {
                        ovSeek.max = d.toInt()
                        ovSeek.progress = p.toInt()
                        ovDur.text = RowAdapter.format(d)
                    }
                }
                if (!userSeeking) ovPos.text = RowAdapter.format(p)
                tickLyrics(p)
            }
            ui.postDelayed(this, 400)
        }
    }

    private val playerListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = refreshNowPlaying()
    }

    // ---------------- lifecycle ----------------

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(
            when (store.theme) {
                1 -> R.style.Theme_Auralis_Amoled
                2 -> R.style.Theme_Auralis_Light
                else -> R.style.Theme_Auralis
            }
        )
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        store.favourites(getString(R.string.fav_name))
        onBackPressedDispatcher.addCallback(this, backCallback)
        MixAnalyzer.init(this)
        syncMixState()

        root = findViewById(R.id.root)
        miniBar = findViewById(R.id.miniBar)
        miniSeek = findViewById(R.id.miniSeek)
        ovFav = findViewById(R.id.ovFav)
        ovLyricsScroll = findViewById(R.id.ovLyricsScroll)
        ovLyricsBody = findViewById(R.id.ovLyricsBody)
        ovMarks = findViewById(R.id.ovMarks)
        undoBar = findViewById(R.id.undoBar)
        undoText = findViewById(R.id.undoText)
        listView = findViewById(R.id.list)
        mainTop = findViewById(R.id.mainTop)
        plTop = findViewById(R.id.plTop)
        plMixBox = findViewById(R.id.plMixBox)
        plMixText = findViewById(R.id.plMixText)
        plProgress = findViewById(R.id.plProgress)
        MixAnalyzer.onProgress = { runOnUiThread { onMixProgress() } }
        searchRow = findViewById(R.id.searchRow)
        searchEdit = findViewById(R.id.search)
        status = findViewById(R.id.status)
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
        ovPrev = findViewById(R.id.ovPrev)
        ovNext = findViewById(R.id.ovNext)
        ovEq = findViewById(R.id.ovEq)
        ovQueue = findViewById(R.id.ovQueue)
        ovMore = findViewById(R.id.ovMore)
        ovClose = findViewById(R.id.ovClose)
        ovLyricLine = findViewById(R.id.ovLyricLine)
        ovArtBox = findViewById(R.id.ovArtBox)
        ovPageHost = findViewById(R.id.ovPageHost)
        ovPage = findViewById(R.id.ovPage)
        ovGhost = findViewById(R.id.ovGhost)
        gArt = ovGhost.findViewById(R.id.ovArt)
        gTitle = ovGhost.findViewById(R.id.ovTitle)
        gArtist = ovGhost.findViewById(R.id.ovArtist)
        queuePanel = findViewById(R.id.queuePanel)
        queueList = findViewById(R.id.queueList)
        qCount = findViewById(R.id.qCount)
        qRepeatAll = findViewById(R.id.qRepeatAll)
        qRepeatOne = findViewById(R.id.qRepeatOne)
        qShuffle = findViewById(R.id.qShuffle)
        miniShuffle = findViewById(R.id.miniShuffle)
        plArt = findViewById(R.id.plArt)
        plName = findViewById(R.id.plName)
        plMeta = findViewById(R.id.plMeta)

        sheet = Sheet(
            findViewById(R.id.sheetHost), findViewById(R.id.sheetScrim),
            findViewById(R.id.sheetPanel), findViewById(R.id.sheetTitle),
            findViewById(R.id.sheetScroll), findViewById(R.id.sheetBody)
        )

        miniEq.barCount = 5
        ovViz.barCount = 32
        listView.adapter = adapter
        touchHelper.attachToRecyclerView(listView)
        adapter.dragStarter = { vh -> touchHelper.startDrag(vh) }
        applyOverlayBackground(defaultColor)
        updateMixChip()
        ovSeek.post { ovMarks.setPadding(ovSeek.paddingLeft, 0, ovSeek.paddingRight, 0) }
        tintColor = themeColor(R.attr.cBg1)
        for (id in intArrayOf(R.id.actAdd, R.id.actQueue, R.id.actFav, R.id.actShare, R.id.actTrans, R.id.actDelete, R.id.actRemove)) {
            bigIcon(findViewById(id))
        }

        ovArtBox.addOnLayoutChangeListener { _, l, t, r, b, _, _, _, _ ->
            val side = minOf(r - l, b - t)
            if (side > 0 && ovArt.layoutParams.width != side) {
                ovArt.layoutParams.width = side
                ovArt.requestLayout()
            }
        }
        ovGhost.findViewById<View>(R.id.ovArtBox).addOnLayoutChangeListener { _, l, t, r, b, _, _, _, _ ->
            val side = minOf(r - l, b - t)
            if (side > 0 && gArt.layoutParams.width != side) {
                gArt.layoutParams.width = side
                gArt.requestLayout()
            }
        }
        applyFg(defaultFg)
        queueList.layoutManager = LinearLayoutManager(this)
        queueList.adapter = qAdapter
        qTouch.attachToRecyclerView(queueList)
        qAdapter.dragStarter = { vh -> qTouch.startDrag(vh) }
        findViewById<View>(R.id.qClose).setOnClickListener { closeQueue() }
        qRepeatAll.setOnClickListener {
            controller?.let {
                it.repeatMode = if (it.repeatMode == Player.REPEAT_MODE_ALL) Player.REPEAT_MODE_OFF else Player.REPEAT_MODE_ALL
            }
        }
        qRepeatOne.setOnClickListener {
            controller?.let {
                it.repeatMode = if (it.repeatMode == Player.REPEAT_MODE_ONE) Player.REPEAT_MODE_OFF else Player.REPEAT_MODE_ONE
            }
        }
        qShuffle.setOnClickListener {
            controller?.let { it.shuffleModeEnabled = !it.shuffleModeEnabled }
        }
        plName.setOnClickListener {
            store.get(drillPlaylistId)?.let { pl ->
                if (pl.id != Store.FAV_ID) askPlaylistName(pl.name) { n -> store.rename(pl, n); refresh() }
            }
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

        // header
        findViewById<View>(R.id.searchBtn).setOnClickListener { if (searchOpen) closeSearch() else openSearch() }
        findViewById<View>(R.id.searchClose).setOnClickListener { closeSearch() }
        findViewById<View>(R.id.settingsBtn).setOnClickListener { showSettings() }
        sortBtn.setOnClickListener { showSortSheet() }
        searchEdit.addTextChangedListener(object : TextWatcher {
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
                slideDir = if (i >= tab) 1 else -1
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

        // playlist screen
        findViewById<View>(R.id.plBack).setOnClickListener {
            slideDir = -1
            if (selectionMode) exitSelection()
            clearDrill()
            refresh(animate = true)
        }
        findViewById<View>(R.id.plMore).setOnClickListener {
            store.get(drillPlaylistId)?.let { if (it.id != Store.FAV_ID) showPlaylistOptions(it) }
        }
        findViewById<View>(R.id.plPlay).setOnClickListener { playPlaylist(shuffle = false) }
        findViewById<View>(R.id.plShuffle).setOnClickListener { playPlaylist(shuffle = true) }
        findViewById<View>(R.id.plAutoMix).setOnClickListener {
            store.get(drillPlaylistId)?.let { showAutoMixSheet(it) }
        }

        // selection bars
        findViewById<View>(R.id.selClose).setOnClickListener { exitSelection() }
        findViewById<View>(R.id.selAll).setOnClickListener { selectAll() }
        findViewById<View>(R.id.actAdd).setOnClickListener { showAddToPlaylist() }
        findViewById<View>(R.id.actQueue).setOnClickListener { showQueueSheet() }
        findViewById<View>(R.id.actFav).setOnClickListener { favSelected() }
        findViewById<View>(R.id.actTrans).setOnClickListener { showTransitionSheet() }
        findViewById<View>(R.id.actShare).setOnClickListener { shareSelected() }
        findViewById<View>(R.id.actDelete).setOnClickListener { confirmDelete() }
        actRemove.setOnClickListener { removeFromPlaylist() }
        findViewById<View>(R.id.undoBtn).setOnClickListener {
            val a = undoAction
            hideUndo()
            a?.invoke()
        }

        // player UI
        miniBar.setOnClickListener { openOverlay() }
        setupMiniGestures()
        setupOverlayDrag()
        ovFav.setOnClickListener { favCurrent() }
        ovLyricLine.setOnClickListener { onLyricsChip() }
        ovMore.setOnClickListener { showPlayerMenu() }
        ovQueue.setOnClickListener { openQueue() }
        miniShuffle.setOnClickListener {
            controller?.let { it.shuffleModeEnabled = !it.shuffleModeEnabled }
        }
        ovClose.setOnClickListener { closeOverlay() }
        val togglePlay = View.OnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            controller?.let { c -> if (c.isPlaying) c.pause() else c.play() }
        }
        miniPlay.setOnClickListener(togglePlay)
        ovPlay.setOnClickListener(togglePlay)
        ovNext.setOnClickListener { slidePage(-1) }
        ovPrev.setOnClickListener { slidePage(1) }
        ovEq.setOnClickListener { showEqSheet() }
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
            if (f.isCancelled) return@addListener
            val c = try { f.get() } catch (e: Exception) { return@addListener }
            controller = c.also {
                it.addListener(playerListener)
                refreshNowPlaying()
            }
            pendingUri?.let { u -> playSingle(u); pendingUri = null }
            tryResume()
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
        pulse.cancel()
        ui.removeCallbacks(sleepRunnable)
        ui.removeCallbacks(undoHide)
        MixAnalyzer.onProgress = null
        super.onDestroy()
    }

    // ---------------- helpers ----------------

    private fun toast(res: Int) = Toast.makeText(this, res, Toast.LENGTH_SHORT).show()
    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun isWhatsApp(t: Track) = t.folder.contains("whatsapp", ignoreCase = true)
    private fun visible(t: Track) = store.showWhatsApp || !isWhatsApp(t)

    private fun clearDrill() {
        drillSource = null
        drillTitle = null
        drillPlaylistId = null
    }

    private fun syncMixState() {
        store.applyAll()
    }

    private fun onMixProgress() {
        updateMarks()
        amUpdate?.invoke()
        updatePlMix(enqueue = false)
    }

    /** Slim loading bar on the playlist screen while its songs are being analysed. */
    private fun updatePlMix(enqueue: Boolean) {
        if (!plScreen) return
        val pl = store.get(drillPlaylistId) ?: return
        val tracks = pl.trackIds.mapNotNull { byId[it] }.filter { visible(it) }
        if (enqueue) MixAnalyzer.enqueue(tracks)
        val p = MixAnalyzer.progressOf(tracks)
        if (tracks.isNotEmpty() && p < 0.999f) {
            plMixText.text = getString(R.string.mix_preparing_fmt, (p * 100).toInt())
            plProgress.setProgress(p)
            if (plMixBox.visibility != View.VISIBLE) {
                plMixBox.animate().cancel()
                plMixBox.alpha = 0f
                plMixBox.visibility = View.VISIBLE
                plMixBox.animate().setStartDelay(0).alpha(1f).setDuration(Motion.IN)
                    .setInterpolator(Motion.calm).start()
            } else if (plMixBox.alpha < 1f) {
                plMixBox.animate().cancel()
                plMixBox.alpha = 1f
            }
        } else if (plMixBox.visibility == View.VISIBLE && plMixText.tag != "done") {
            plMixText.tag = "done"
            plMixText.text = getString(R.string.mix_ready)
            plProgress.setProgress(1f)
            plMixBox.animate().setStartDelay(1500).alpha(0f).setDuration(Motion.OUT)
                .setInterpolator(Motion.soft).withEndAction {
                    plMixBox.visibility = View.GONE
                    plMixBox.alpha = 1f
                    plMixText.tag = null
                }.start()
        }
    }

    private fun formatTotal(ms: Long): String {
        val minutes = (ms / 60_000L).toInt()
        return if (minutes >= 60) getString(R.string.dur_hm, minutes / 60, minutes % 60)
        else getString(R.string.dur_m, minutes)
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
            val list = try { AudioScanner.scan(this) } catch (e: Exception) { emptyList() }
            runOnUiThread {
                scanned = list
                byId = list.associateBy { it.id }
                hay.clear()
                applyVisibility()
                refresh(animate = true)
                tryResume()
                reindexLyrics()
                // analyse songs that are in playlists in the background (works offline)
                val inPlaylists = store.playlists.flatMap { it.trackIds }.toSet()
                MixAnalyzer.enqueue(list.filter { it.id in inPlaylists })
            }
        }.start()
    }

    private fun applyVisibility() {
        allTracks = scanned.filter { visible(it) }
    }

    private fun sortTracks(list: List<Track>): List<Track> = when (store.sortMode) {
        1 -> list.sortedByDescending { it.title.lowercase() }
        2 -> list.sortedBy { it.dateAdded }
        3 -> list.sortedByDescending { it.dateAdded }
        4 -> list.sortedBy { it.durationMs }
        5 -> list.sortedByDescending { it.durationMs }
        else -> list.sortedBy { it.title.lowercase() }
    }

    private fun updateSortLabel() {
        val short = listOf(
            R.string.sort_short_az, R.string.sort_short_za,
            R.string.sort_short_oldest, R.string.sort_short_newest,
            R.string.sort_short_shortest, R.string.sort_short_longest
        )[store.sortMode.coerceIn(0, 5)]
        sortBtn.text = getString(short)
    }

    // ---------------- search ----------------

    private fun openSearch() {
        if (searchOpen) return
        searchOpen = true
        searchRow.alpha = 0f
        searchRow.translationY = -dp(12).toFloat()
        searchRow.visibility = View.VISIBLE
        searchRow.animate().alpha(1f).translationY(0f).setDuration(Motion.IN).setInterpolator(Motion.calm).start()
        refresh()
        searchEdit.requestFocus()
        searchEdit.postDelayed({
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showSoftInput(searchEdit, InputMethodManager.SHOW_IMPLICIT)
        }, 200)
        updateBack()
    }

    private fun closeSearch() {
        if (!searchOpen) return
        searchOpen = false
        store.addRecent(query)
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(searchEdit.windowToken, 0)
        searchEdit.setText("")
        searchRow.animate().alpha(0f).translationY(-dp(12).toFloat()).setDuration(Motion.OUT).setInterpolator(Motion.soft)
            .withEndAction { if (!searchOpen) searchRow.visibility = View.GONE }.start()
        refresh()
        updateBack()
    }

    // ---------------- bottom sheets ----------------

    private fun sheetRow(
        parent: LinearLayout, label: String, checked: Boolean? = null, onClick: () -> Unit
    ): TextView {
        val tv = TextView(this)
        tv.text = (if (checked == true) "✓  " else if (checked == false) "○  " else "") + label
        tv.setTextColor(if (checked == true) 0xFF3AA0FF.toInt() else themeColor(R.attr.cTextHi))
        tv.textSize = 16f
        tv.setPadding(dp(4), dp(14), dp(4), dp(14))
        val out = TypedValue()
        theme.resolveAttribute(android.R.attr.selectableItemBackground, out, true)
        tv.setBackgroundResource(out.resourceId)
        tv.setOnClickListener { onClick() }
        parent.addView(tv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return tv
    }

    private fun sheetText(parent: LinearLayout, text: String): TextView {
        val tv = TextView(this)
        tv.text = text
        tv.setTextColor(themeColor(R.attr.cTextSoft))
        tv.textSize = 14f
        tv.setPadding(dp(4), dp(4), dp(4), dp(10))
        parent.addView(tv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return tv
    }

    private fun sheetButton(parent: LinearLayout, label: String, onClick: () -> Unit): TextView {
        val tv = TextView(this)
        tv.text = label
        tv.setTextColor(Color.WHITE)
        tv.textSize = 16f
        tv.gravity = android.view.Gravity.CENTER
        tv.setPadding(dp(16), dp(14), dp(16), dp(14))
        tv.setBackgroundResource(R.drawable.bg_btn_grad)
        tv.setOnClickListener { onClick() }
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.topMargin = dp(12)
        parent.addView(tv, lp)
        return tv
    }

    private fun showSortSheet() {
        val labels = listOf(
            R.string.sort_az, R.string.sort_za, R.string.sort_oldest,
            R.string.sort_newest, R.string.sort_shortest, R.string.sort_longest
        )
        sheet.show(getString(R.string.sort_title)) { body ->
            labels.forEachIndexed { i, res ->
                sheetRow(body, getString(res), checked = store.sortMode == i) {
                    store.sortMode = i
                    updateSortLabel()
                    sheet.hide { refresh(animate = true) }
                }
            }
        }
    }

    private fun fillSettings(body: LinearLayout) {
        sheetRow(body, getString(R.string.set_whatsapp), checked = store.showWhatsApp) {
            store.showWhatsApp = !store.showWhatsApp
            applyVisibility()
            refresh(animate = true)
            sheet.refill(::fillSettings)
        }
        val cf = if (store.crossfadeSec == 0) getString(R.string.mix_off)
        else getString(R.string.mix_sec_fmt, store.crossfadeSec)
        sheetRow(body, getString(R.string.mix_crossfade) + ":  " + cf) {
            sheet.hide { showMixSheet() }
        }
        sheetText(body, getString(R.string.mix_automix_title))
        sheetRow(body, getString(R.string.mix_smart_order), checked = store.smartOrder) {
            store.smartOrder = !store.smartOrder
            sheet.refill(::fillSettings)
        }
        sheetRow(body, getString(R.string.mix_smart_trim), checked = store.smartTrim) {
            store.smartTrim = !store.smartTrim
            syncMixState()
            sheet.refill(::fillSettings)
        }
        sheetRow(body, getString(R.string.mix_beat), checked = store.beatMatch) {
            store.beatMatch = !store.beatMatch
            syncMixState()
            sheet.refill(::fillSettings)
        }
        sheetRow(body, getString(R.string.set_skip_silence), checked = store.skipSilence) {
            store.skipSilence = !store.skipSilence
            syncMixState()
            sheet.refill(::fillSettings)
        }
        sheetRow(body, getString(R.string.set_level), checked = store.levelVolume) {
            store.levelVolume = !store.levelVolume
            syncMixState()
            sheet.refill(::fillSettings)
        }
        sheetRow(body, getString(R.string.mix_arc), checked = store.energyArc) {
            store.energyArc = !store.energyArc
            sheet.refill(::fillSettings)
        }
        val themeName = getString(
            when (store.theme) { 1 -> R.string.theme_amoled; 2 -> R.string.theme_light; else -> R.string.theme_dark }
        )
        sheetRow(body, getString(R.string.set_theme) + ":  " + themeName) {
            sheet.hide { showThemeSheet() }
        }
        sheetRow(body, getString(R.string.set_art_tint), checked = store.artTint) {
            store.artTint = !store.artTint
            lastArtId = -2L
            refreshNowPlaying()
            if (!store.artTint) animateTint(themeColor(R.attr.cBg1))
            sheet.refill(::fillSettings)
        }
        sheetRow(body, getString(R.string.set_lyrics)) {
            sheet.hide { pickLyrics.launch(null) }
        }
    }

    private fun showThemeSheet() {
        val names = listOf(R.string.theme_dark, R.string.theme_amoled, R.string.theme_light)
        sheet.show(getString(R.string.set_theme)) { body ->
            names.forEachIndexed { i, res ->
                sheetRow(body, getString(res), checked = store.theme == i) {
                    if (store.theme != i) {
                        store.theme = i
                        sheet.hide { recreate() }
                    } else sheet.hide()
                }
            }
        }
    }

    private fun showSettings() = sheet.show(getString(R.string.settings_title), ::fillSettings)

    private fun updateMixChip() {
        updateMarks()
        mixLabel = when {
            MixState.autoMix -> getString(R.string.mix_chip_am)
            MixState.crossfadeSec > 0 -> getString(R.string.mix_chip_cf_fmt, MixState.crossfadeSec)
            else -> getString(R.string.mix_chip_off)
        }
    }

    private fun showMixSheet() {
        sheet.show(getString(R.string.mix_title)) { body ->
            if (MixState.autoMix) {
                sheetRow(body, getString(R.string.mix_stop)) {
                    MixState.autoMix = false
                    updateMixChip()
                    sheet.hide()
                }
            }
            if (MixState.preview) {
                sheetRow(body, getString(R.string.mix_preview_stop)) {
                    MixState.preview = false
                    sheet.hide()
                }
            }
            sheetText(body, getString(R.string.mix_crossfade))
            val options = intArrayOf(0, 2, 4, 6, 8, 10, 12)
            for (sec in options) {
                val label = if (sec == 0) getString(R.string.mix_off) else getString(R.string.mix_sec_fmt, sec)
                sheetRow(body, label, checked = store.crossfadeSec == sec) {
                    store.crossfadeSec = sec
                    MixState.crossfadeSec = sec
                    updateMixChip()
                    sheet.hide()
                }
            }
        }
    }

    private fun showAutoMixSheet(pl: Playlist) {
        val tracks = pl.trackIds.mapNotNull { byId[it] }.filter { visible(it) }
        MixAnalyzer.enqueue(tracks, front = true)
        var waiting = false
        var label: TextView? = null
        var bar: ProgressBarView? = null
        var startBtn: TextView? = null

        fun begin() {
            amUpdate = null
            sheet.hide { startAutoMix(tracks) }
        }

        fun update(animate: Boolean) {
            val p = MixAnalyzer.progressOf(tracks)
            label?.text = when {
                p >= 0.999f -> getString(R.string.mix_ready)
                waiting -> getString(R.string.mix_preparing_fmt, (p * 100).toInt())
                else -> getString(R.string.mix_listening_fmt, MixAnalyzer.analyzedCount(tracks), tracks.size)
            }
            bar?.setProgress(p, animate)
            startBtn?.text = getString(if (waiting && p < 0.999f) R.string.mix_start_now else R.string.mix_start)
            if (waiting && p >= 0.999f) begin()
        }

        fun fill(body: LinearLayout) {
            sheetText(body, getString(R.string.mix_automix_desc))
            sheetRow(body, getString(R.string.mix_smart_order), checked = store.smartOrder) {
                store.smartOrder = !store.smartOrder
                sheet.refill(::fill)
            }
            sheetRow(body, getString(R.string.mix_smart_trim), checked = store.smartTrim) {
                store.smartTrim = !store.smartTrim
                syncMixState()
                sheet.refill(::fill)
            }
            sheetRow(body, getString(R.string.mix_beat), checked = store.beatMatch) {
                store.beatMatch = !store.beatMatch
                syncMixState()
                sheet.refill(::fill)
            }
            sheetRow(body, getString(R.string.mix_arc), checked = store.energyArc) {
                store.energyArc = !store.energyArc
                sheet.refill(::fill)
            }
            sheetRow(body, getString(R.string.set_level), checked = store.levelVolume) {
                store.levelVolume = !store.levelVolume
                syncMixState()
                sheet.refill(::fill)
            }
            sheetRow(body, getString(R.string.mix_preview)) {
                amUpdate = null
                sheet.hide { startAutoMix(tracks, preview = true) }
            }
            label = sheetText(body, "")
            val pb = ProgressBarView(this)
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(6))
            lp.bottomMargin = dp(4)
            body.addView(pb, lp)
            bar = pb
            startBtn = sheetButton(body, getString(R.string.mix_start)) {
                // a smart order needs the songs analysed first: wait for the bar, or start right now
                if (waiting || !(store.smartOrder || store.energyArc) || MixAnalyzer.progressOf(tracks) >= 0.999f) {
                    begin()
                } else {
                    waiting = true
                    update(animate = true)
                }
            }
            update(animate = false)
        }
        sheet.onHidden = { amUpdate = null }
        amUpdate = { if (sheet.isOpen) update(animate = true) }
        sheet.show(getString(R.string.mix_automix_title)) { body -> fill(body) }
    }

    private fun askPlaylistName(initial: String?, onOk: (String) -> Unit) {
        val title = getString(if (initial == null) R.string.pl_new else R.string.pl_rename_title)
        sheet.show(title) { body ->
            val edit = EditText(this)
            edit.hint = getString(R.string.pl_name_hint)
            edit.setText(initial ?: "")
            edit.setSingleLine()
            edit.setTextColor(themeColor(R.attr.cTextHi))
            edit.setHintTextColor(themeColor(R.attr.cHint))
            edit.setBackgroundResource(R.drawable.bg_card)
            edit.setPadding(dp(14), dp(13), dp(14), dp(13))
            body.addView(edit, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            sheetButton(body, getString(R.string.ok)) {
                val name = edit.text.toString().trim()
                if (name.isNotEmpty()) sheet.hide { onOk(name) }
            }
            edit.requestFocus()
            edit.postDelayed({
                val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                imm.showSoftInput(edit, InputMethodManager.SHOW_IMPLICIT)
            }, 320)
        }
    }

    // ---------------- list building ----------------

    private fun highlightTabs() {
        tabs.forEachIndexed { i, v ->
            v.setBackgroundResource(if (i == tab) R.drawable.bg_btn_grad else R.drawable.bg_chip)
            v.setTextColor(if (i == tab) 0xFFFFFFFF.toInt() else themeColor(R.attr.cTextMid))
        }
    }

    private fun trackRow(t: Track) = Row(
        title = t.title,
        sub = "${t.artist} • ${RowAdapter.format(t.durationMs)}",
        artTrack = t,
        trackId = t.id,
        badge = Lyrics.has(t),
        onClick = {
            if (selectionMode) toggle(t.id) else {
                playFromList(playable.indexOfFirst { it.id == t.id })
                openOverlay()
            }
        },
        onLongClick = { if (selectionMode) toggle(t.id) else startSelection(t.id) }
    )

    private fun openDrill(title: String, playlistId: String?, source: () -> List<Track>) {
        drillTitle = title
        drillPlaylistId = playlistId
        drillSource = source
        slideDir = 1
        refresh(animate = true)
    }

    private fun swapHeaders() {
        val show = if (plScreen) plTop else mainTop
        val hide = if (plScreen) mainTop else plTop
        show.animate().cancel()
        hide.animate().cancel()
        show.alpha = 0f
        show.visibility = View.VISIBLE
        show.animate().alpha(1f).setDuration(Motion.IN).setInterpolator(Motion.calm).start()
        hide.animate().alpha(0f).setDuration(Motion.OUT).setInterpolator(Motion.soft).withEndAction {
            hide.visibility = View.GONE
            hide.alpha = 1f
        }.start()
    }

    private fun refresh(animate: Boolean = false) {
        highlightTabs()
        val rows = ArrayList<Row>()
        val words = Text.norm(query).split(' ').filter { it.isNotEmpty() }
        fun matches(t: Track): Boolean {
            if (words.isEmpty()) return true
            val h = hay.getOrPut(t.id) { Text.norm("${t.title} ${t.artist} ${t.album}") }
            return words.all { h.contains(it) }
        }
        val showRecents = searchOpen && words.isEmpty() && store.recents().isNotEmpty() &&
            (drillSource == null || drillPlaylistId == null) && (tab == 0 || drillSource != null)
        fun addRecentRows() {
            if (!showRecents) return
            for (r in store.recents()) {
                rows.add(Row(
                    title = r, sub = getString(R.string.search_recent), artTrack = null, trackId = null,
                    onClick = {
                        searchEdit.setText(r)
                        searchEdit.setSelection(r.length)
                    }
                ))
            }
            rows.add(Row(
                title = getString(R.string.search_clear), sub = "", artTrack = null, trackId = null,
                onClick = { store.clearRecents(); refresh() }
            ))
        }

        val src = drillSource
        val inPlaylist = src != null && drillPlaylistId != null
        val wantMode = when {
            inPlaylist -> 2
            src == null && tab == 4 -> 3
            src == null && tab != 0 -> 1
            else -> 0
        }
        if (wantMode != viewMode || listView.layoutManager == null) {
            viewMode = wantMode
            adapter.mode = wantMode
            listView.layoutManager =
                if (wantMode == 1) GridLayoutManager(this, 2) else LinearLayoutManager(this)
            if (wantMode == 2) {
                listView.setBackgroundResource(R.drawable.bg_panel)
                listView.setPadding(dp(4), dp(10), dp(4), dp(8))
            } else {
                listView.background = null
                listView.setPadding(dp(4), 0, dp(4), 0)
            }
        }
        if (inPlaylist != plScreen) {
            plScreen = inPlaylist
            swapHeaders()
        }
        sortBtn.visibility = if (wantMode == 1 || wantMode == 3) View.GONE else View.VISIBLE

        if (src != null) {
            val raw = src()
            val list = if (inPlaylist) raw else sortTracks(raw.filter { matches(it) })
            playable = list
            addRecentRows()
            list.forEach { rows.add(trackRow(it)) }
            if (inPlaylist) {
                val pl = store.get(drillPlaylistId)
                plName.text = (pl?.name ?: "") + ""
                plMeta.text = getString(R.string.pl_meta_fmt, list.size, formatTotal(list.sumOf { it.durationMs }))
                ArtLoader.load(this, list.firstOrNull(), plArt, 256)
            } else {
                status.text = getString(R.string.back_prefix) + "    ${drillTitle ?: ""} · " +
                    getString(R.string.songs_fmt, list.size)
            }
        } else if (tab == 0) {
            val base = sortTracks(allTracks.filter { matches(it) })
            playable = base
            addRecentRows()
            base.forEach { rows.add(trackRow(it)) }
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
                    isNew = true,
                    onClick = { askPlaylistName(null) { name -> store.create(name); refresh(animate = true) } }
                )
            )
            store.favourites(getString(R.string.fav_name))
            for (pl in store.playlists) {
                val first = pl.trackIds.mapNotNull { byId[it] }.firstOrNull { visible(it) }
                rows.add(
                    Row(
                        title = pl.name,
                        sub = pl.trackIds.mapNotNull { byId[it] }.filter { visible(it) }.take(2)
                            .joinToString("\n") { "• " + it.title },
                        count = pl.trackIds.size.toString(),
                        artTrack = first,
                        trackId = null,
                        onClick = {
                            openDrill(pl.name, pl.id) {
                                (store.get(pl.id)?.trackIds ?: emptyList<Long>())
                                    .mapNotNull { byId[it] }.filter { visible(it) }
                            }
                        },
                        onLongClick = { if (pl.id != Store.FAV_ID) showPlaylistOptions(pl) }
                    )
                )
            }
            status.text = getString(R.string.playlists_fmt, store.playlists.size)
        } else {
            val base = allTracks.filter { matches(it) }
            val keyOf: (Track) -> String = when (tab) {
                1 -> { t -> t.album }
                2 -> { t -> t.artist }
                else -> { t -> t.folder }
            }
            val groups = base.groupBy { keyOf(it).lowercase() }.values
                .sortedBy { keyOf(it.first()).lowercase() }
            for (list in groups) {
                val key = keyOf(list.first())
                val name = if (tab == 3) key.substringAfterLast('/') else key
                rows.add(
                    Row(
                        title = name,
                        sub = getString(R.string.songs_fmt, list.size),
                        artTrack = list.first(),
                        trackId = null,
                        onClick = {
                            val kind = tab
                            openDrill(name, null) {
                                allTracks.filter {
                                    when (kind) {
                                        1 -> it.album.equals(key, ignoreCase = true)
                                        2 -> it.artist.equals(key, ignoreCase = true)
                                        else -> it.folder.equals(key, ignoreCase = true)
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
        updatePlMix(enqueue = true)
        if (animate) {
            listView.alpha = 0f
            listView.translationX = dp(30).toFloat() * slideDir
            listView.animate().alpha(1f).translationX(0f).setDuration(Motion.IN).setInterpolator(Motion.calm).start()
            listView.scheduleLayoutAnimation()
        }
        updateBack()
    }

    private fun updateBack() {
        backCallback.isEnabled = sheet.isOpen || queueOpen || selectionMode || overlayOpen || searchOpen || drillSource != null
    }

    private fun onReorderFinished() {
        val pl = store.get(drillPlaylistId) ?: return
        val newVisible = adapter.orderedTrackIds()
        val it = newVisible.iterator()
        val full = pl.trackIds.map { id ->
            val t = byId[id]
            if (t != null && visible(t) && it.hasNext()) it.next() else id
        }
        store.setOrder(pl, full)
        playable = newVisible.mapNotNull { byId[it] }
    }

    // ---------------- now playing screen ----------------

    private fun openOverlay() {
        if (overlayOpen) return
        overlayOpen = true
        overlay.animate().cancel()
        overlay.visibility = View.VISIBLE
        overlay.alpha = 0f
        overlay.translationY = dp(56).toFloat()
        overlay.animate().alpha(1f).translationY(0f).setDuration(420).setInterpolator(Motion.calm).start()
        ovPage.scaleX = 0.93f
        ovPage.scaleY = 0.93f
        ovPage.animate().scaleX(1f).scaleY(1f).setStartDelay(70).setDuration(520).setInterpolator(Motion.calm).start()
        updateBack()
    }

    private fun closeOverlay() {
        if (!overlayOpen) return
        overlayOpen = false
        overlay.animate().alpha(0f).translationY(dp(56).toFloat())
            .setDuration(300).setInterpolator(Motion.soft).withEndAction {
                if (!overlayOpen) {
                    overlay.visibility = View.GONE
                    overlay.alpha = 1f
                    overlay.translationY = 0f
                }
            }.start()
        updateBack()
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

    private fun animateBars(show: Boolean) {
        if (show == selShown) return
        selShown = show
        val top = -dp(100).toFloat()
        val bottom = dp(130).toFloat()
        if (show) {
            selBar.visibility = View.VISIBLE
            selBar.translationY = top
            selBar.animate().translationY(0f).setDuration(Motion.IN).setInterpolator(Motion.calm).start()
            actionBar.visibility = View.VISIBLE
            actionBar.translationY = bottom
            actionBar.animate().translationY(0f).setDuration(Motion.IN).setInterpolator(Motion.calm).start()
        } else {
            selBar.animate().translationY(top).setDuration(Motion.OUT).setInterpolator(Motion.soft)
                .withEndAction { if (!selShown) selBar.visibility = View.GONE }.start()
            actionBar.animate().translationY(bottom).setDuration(Motion.OUT).setInterpolator(Motion.soft)
                .withEndAction { if (!selShown) actionBar.visibility = View.GONE }.start()
        }
    }

    private fun updateSelectionUi() {
        animateBars(selectionMode)
        actRemove.visibility = if (drillPlaylistId != null) View.VISIBLE else View.GONE
        findViewById<View>(R.id.actTrans).visibility = if (selected.size == 1) View.VISIBLE else View.GONE
        selCount.text = getString(R.string.sel_count, selected.size)
        adapter.setSelection(selectionMode, selected)
        updateBack()
    }

    private fun selectedTracks(): List<Track> = selected.mapNotNull { byId[it] }

    // ---------------- playlists ----------------

    private fun showAddToPlaylist() = showAddToPlaylistFor(selected.toList())

    private fun showAddToPlaylistFor(ids: List<Long>) {
        if (ids.isEmpty()) return
        val lists = store.playlists.toList()
        sheet.show(getString(R.string.act_add_title)) { body ->
            sheetButton(body, getString(R.string.pl_new_card)) {
                sheet.hide { askPlaylistName(null) { name -> addTo(store.create(name), ids) } }
            }
            lists.forEach { pl ->
                sheetRow(body, "${pl.name}  (${pl.trackIds.size})") {
                    sheet.hide { addTo(pl, ids) }
                }
            }
        }
    }

    private fun addTo(pl: Playlist, ids: List<Long>) {
        val added = store.addTracks(pl, ids)
        if (added == 0) toast(getString(R.string.pl_already, pl.name))
        else toast(getString(R.string.pl_added_fmt, added, pl.name))
        // learn about the new songs right away so transitions stay fresh (works offline)
        MixAnalyzer.enqueue(ids.mapNotNull { byId[it] })
        exitSelection()
        refresh()
    }

    private fun removeFromPlaylist() {
        val pl = store.get(drillPlaylistId) ?: return
        val ids = selected.toList()
        val spots = ids.map { it to pl.trackIds.indexOf(it) }.filter { it.second >= 0 }.sortedBy { it.second }
        store.removeTracks(pl, ids)
        exitSelection()
        refresh()
        showUndo(getString(R.string.undo_removed_fmt, spots.size)) {
            spots.forEach { (id, at) -> store.insertAt(pl, at, id) }
            refresh()
        }
    }

    private fun showPlaylistOptions(pl: Playlist) {
        sheet.show(pl.name) { body ->
            sheetRow(body, getString(R.string.pl_rename)) {
                sheet.hide {
                    askPlaylistName(pl.name) { name -> store.rename(pl, name); refresh() }
                }
            }
            sheetRow(body, getString(R.string.pl_delete)) {
                sheet.hide { deletePlaylistWithUndo(pl) }
            }
        }
    }

    private fun deletePlaylistWithUndo(pl: Playlist) {
        val index = store.playlists.indexOf(pl)
        val wasOpen = drillPlaylistId == pl.id
        store.delete(pl)
        if (wasOpen) clearDrill()
        refresh(animate = true)
        showUndo(getString(R.string.undo_pl_deleted)) {
            store.restore(pl, index)
            refresh(animate = true)
        }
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
        sheet.show(getString(R.string.del_title_fmt, tracks.size)) { body ->
            sheetText(body, getString(R.string.del_msg))
            sheetButton(body, getString(R.string.del_confirm)) {
                sheet.hide { startDelete(tracks) }
            }
            sheetRow(body, getString(R.string.cancel)) { sheet.hide() }
        }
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
                .setDurationMs(t.durationMs)
                .build()
        ).build()

    private fun playFromList(position: Int) {
        val c = controller ?: return
        if (position !in playable.indices) return
        if (query.isNotBlank()) store.addRecent(query)
        MixState.autoMix = false
        MixState.preview = false
        updateMixChip()
        c.setMediaItems(playable.map { toItem(it) }, position, 0L)
        c.prepare()
        c.play()
    }

    /** Play (in order) or shuffle (normal random order) the open playlist. */
    private fun playPlaylist(shuffle: Boolean) {
        val c = controller ?: return
        val list = playable
        if (list.isEmpty()) return
        MixState.autoMix = false
        MixState.preview = false
        updateMixChip()
        c.shuffleModeEnabled = shuffle
        val start = if (shuffle) list.indices.random() else 0
        c.setMediaItems(list.map { toItem(it) }, start, 0L)
        c.prepare()
        c.play()
    }

    private fun startAutoMix(list: List<Track>, preview: Boolean = false) {
        val c = controller ?: return
        if (list.isEmpty()) return
        syncMixState()
        MixState.autoMix = true
        MixState.preview = preview
        updateMixChip()
        val order = if (!preview && (store.smartOrder || store.energyArc)) {
            MixPlanner.smartOrder(list, store.energyArc)
        } else list
        MixAnalyzer.enqueue(order.take(4), front = true)
        MixAnalyzer.enqueue(order)
        c.shuffleModeEnabled = false          // AutoMix has its own order; normal shuffle stays separate
        c.setMediaItems(order.map { toItem(it) }, 0, 0L)
        c.prepare()
        c.play()
        toast(if (preview) R.string.mix_preview_started else R.string.mix_started)
    }

    private fun playSingle(uri: Uri) {
        val c = controller ?: run { pendingUri = uri; return }
        MixState.autoMix = false
        MixState.preview = false
        updateMixChip()
        c.setMediaItem(MediaItem.fromUri(uri))
        c.prepare()
        c.play()
    }

    private fun applyOverlayBackground(color: Int) {
        overlayColor = color
        overlay.background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(color, ColorUtils.blendARGB(color, Color.BLACK, 0.35f))
        )
        queuePanel.background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(color, ColorUtils.blendARGB(color, Color.BLACK, 0.35f))
        )
        miniBar.background = GradientDrawable().apply {
            setColor(ColorUtils.blendARGB(color, Color.BLACK, 0.12f))
            cornerRadius = dp(22).toFloat()
        }
    }

    private fun applyFg(fg: Int) {
        overlayFg = fg
        val tint = ColorStateList.valueOf(fg)
        ovTitle.setTextColor(fg)
        ovLyricLine.setTextColor(fg)
        for (v in listOf(ovPrev, ovPlay, ovNext, ovEq, ovQueue, ovClose)) v.imageTintList = tint
        ovMore.imageTintList = ColorStateList.valueOf(Color.WHITE)
        ovSeek.progressTintList = tint
        ovSeek.thumbTintList = tint
        ovSeek.progressBackgroundTintList = ColorStateList.valueOf(ColorUtils.setAlphaComponent(fg, 70))
    }

    private fun animateTones(bg: Int, fg: Int) {
        val b0 = overlayColor
        val f0 = overlayFg
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 900
            addUpdateListener {
                val t = it.animatedValue as Float
                applyOverlayBackground(ColorUtils.blendARGB(b0, bg, t))
                applyFg(ColorUtils.blendARGB(f0, fg, t))
            }
            start()
        }
    }

    /** Dark background and light text, both taken from the colour of the cover. */
    private fun tonesFrom(p: Palette?): Pair<Int, Int> {
        val base = p?.getDominantColor(defaultColor) ?: defaultColor
        val hsl = FloatArray(3)
        ColorUtils.colorToHSL(base, hsl)
        val bg = ColorUtils.HSLToColor(floatArrayOf(hsl[0], hsl[1].coerceIn(0f, 0.5f), 0.21f))
        val fg = ColorUtils.HSLToColor(floatArrayOf(hsl[0], (hsl[1] * 1.1f).coerceIn(0f, 0.8f), 0.82f))
        return Pair(bg, fg)
    }

    private fun refreshNowPlaying() {
        val c = controller ?: return
        val md = c.mediaMetadata
        val track = c.currentMediaItem?.mediaId?.toLongOrNull()?.let { byId[it] }
        val playing = c.isPlaying

        val title = md.title?.toString() ?: getString(R.string.nothing_playing)
        nowTitle.text = title
        nowArtist.text = md.artist ?: getString(R.string.tap_to_start)
        if (!pageAnimating) {
            ovTitle.text = title
            ovArtist.text = md.artist ?: ""
        }
        updateMixChip()

        val artId = track?.id ?: -1L
        if (artId != lastArtId) {
            lastArtId = artId
            ArtLoader.load(this, track, miniArt, 160)
            if (track != null) {
                ArtLoader.bitmap(this, track, 256) { bmp ->
                    if (bmp != null) {
                        Palette.from(bmp).generate { p ->
                            val tones = tonesFrom(p)
                            animateTones(tones.first, tones.second)
                            tintFrom(tones.first)
                        }
                    } else {
                        animateTones(defaultColor, defaultFg)
                        tintFrom(null)
                    }
                }
            } else {
                animateTones(defaultColor, defaultFg)
                tintFrom(null)
            }
            onTrackChanged(track)
        }
        if (!pageAnimating && pageArtId != artId) {
            pageArtId = artId
            ArtLoader.load(this, track, ovArt, 512)
        }
        updateFavHeart(track)

        miniPlay.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
        ovPlay.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
        miniEq.active = playing
        ovViz.active = playing
        adapter.setPlaying(track?.id, playing)

        miniShuffle.alpha = if (c.shuffleModeEnabled) 1f else 0.45f
        if (queueOpen) {
            if (qAdapter.itemCount != c.mediaItemCount) buildQueueRows()
            qAdapter.setPlaying(track?.id, playing)
            updateQueuePills()
        }
    }

    // ================= v1.6 =================

    /** Make the emoji on the first line of an action cell big and easy to hit. */
    private fun bigIcon(tv: TextView) {
        val t = tv.text.toString()
        val nl = t.indexOf('\n')
        if (nl <= 0) return
        val sp = SpannableString(t)
        sp.setSpan(RelativeSizeSpan(1.9f), 0, nl, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        tv.text = sp
    }

    // ---- queue ----

    private fun showQueueSheet() {
        val tracks = selectedTracks()
        if (tracks.isEmpty()) return
        sheet.show(getString(R.string.q_title)) { body ->
            sheetRow(body, getString(R.string.q_next)) { sheet.hide { enqueue(tracks, next = true) } }
            sheetRow(body, getString(R.string.q_add)) { sheet.hide { enqueue(tracks, next = false) } }
        }
    }

    private fun enqueue(tracks: List<Track>, next: Boolean) {
        val c = controller ?: return
        val items = tracks.map { toItem(it) }
        if (c.mediaItemCount == 0) {
            c.setMediaItems(items, 0, 0L)
            c.prepare()
            c.play()
        } else {
            val at = if (next) (c.currentMediaItemIndex + 1).coerceAtMost(c.mediaItemCount) else c.mediaItemCount
            c.addMediaItems(at, items)
        }
        toast(if (next) R.string.q_added_next else R.string.q_added)
        exitSelection()
    }

    // ---- favourites ----

    private fun favSelected() {
        val ids = selected.toList()
        if (ids.isEmpty()) return
        val name = getString(R.string.fav_name)
        val allFav = ids.all { store.isFav(it) }
        for (id in ids) {
            if (allFav == store.isFav(id)) store.toggleFav(id, name)
        }
        toast(if (allFav) R.string.fav_removed else R.string.fav_added)
        exitSelection()
        refresh()
        updateFavHeart(controller?.currentMediaItem?.mediaId?.toLongOrNull()?.let { byId[it] })
    }

    private fun favCurrent() {
        val id = controller?.currentMediaItem?.mediaId?.toLongOrNull() ?: return
        val now = store.toggleFav(id, getString(R.string.fav_name))
        toast(if (now) R.string.fav_added else R.string.fav_removed)
        ovFav.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        ovFav.animate().scaleX(1.35f).scaleY(1.35f).setDuration(120).withEndAction {
            ovFav.animate().scaleX(1f).scaleY(1f).setDuration(220).setInterpolator(Motion.calm).start()
        }.start()
        updateFavHeart(byId[id])
        if (tab == 4 || drillPlaylistId == Store.FAV_ID) refresh()
    }

    private fun updateFavHeart(t: Track?) {
        val fav = t != null && store.isFav(t.id)
        ovFav.setImageResource(if (fav) R.drawable.ic_heart_filled else R.drawable.ic_heart_outline)
        ovFav.imageTintList = ColorStateList.valueOf(if (fav) 0xFF3AA0FF.toInt() else Color.WHITE)
    }

    // ---- per-song transition override ----

    private fun showTransitionSheet() {
        val id = selected.firstOrNull()
        if (id == null) {
            toast(R.string.sel_pick_one)
            return
        }
        val cur = MixState.overrides[id] ?: 0
        sheet.show(getString(R.string.tr_title)) { body ->
            listOf(0 to R.string.tr_auto, 1 to R.string.tr_cut, 2 to R.string.tr_long).forEach { (mode, res) ->
                sheetRow(body, getString(res), checked = cur == mode) {
                    store.setOverride(id, mode)
                    toast(R.string.tr_set)
                    sheet.hide()
                }
            }
        }
    }

    // ---- undo bar ----

    private fun showUndo(message: String, onUndo: () -> Unit) {
        undoAction = onUndo
        undoText.text = message
        ui.removeCallbacks(undoHide)
        undoBar.animate().cancel()
        if (undoBar.visibility != View.VISIBLE) {
            undoBar.alpha = 0f
            undoBar.translationY = dp(18).toFloat()
            undoBar.visibility = View.VISIBLE
        }
        undoBar.animate().alpha(1f).translationY(0f).setDuration(Motion.IN).setInterpolator(Motion.calm).start()
        ui.postDelayed(undoHide, 5500)
    }

    private fun hideUndo() {
        ui.removeCallbacks(undoHide)
        undoAction = null
        undoBar.animate().cancel()
        undoBar.animate().alpha(0f).translationY(dp(18).toFloat()).setDuration(Motion.OUT)
            .setInterpolator(Motion.soft).withEndAction {
                if (undoAction == null) undoBar.visibility = View.GONE
            }.start()
    }

    // ---- mini player gestures ----

    private fun nudgeMini(dir: Int) {
        miniBar.animate().cancel()
        miniBar.animate().translationX(dir * dp(30).toFloat()).setDuration(110).withEndAction {
            miniBar.animate().translationX(0f).setDuration(Motion.IN).setInterpolator(Motion.calm).start()
        }.start()
    }

    private fun setupMiniGestures() {
        val slop = ViewConfiguration.get(this).scaledTouchSlop * 1.5f
        var downX = 0f
        var downY = 0f
        var mode = 0                       // 0 undecided, 1 sideways, 2 down
        var vt: VelocityTracker? = null
        fun reset() {
            miniBar.animate().cancel()
            miniBar.translationX = 0f
            miniBar.translationY = 0f
            miniBar.alpha = 1f
        }
        miniBar.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX
                    downY = e.rawY
                    mode = 0
                    vt?.recycle()
                    vt = VelocityTracker.obtain().also { it.addMovement(e) }
                    miniBar.animate().cancel()
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    vt?.addMovement(e)
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (mode == 0 && (abs(dx) > slop || dy > slop)) {
                        mode = if (abs(dx) > abs(dy)) 1 else if (dy > 0) 2 else 0
                        if (mode != 0) {
                            v.parent.requestDisallowInterceptTouchEvent(true)
                            v.isPressed = false
                        }
                    }
                    when (mode) {
                        1 -> {
                            miniBar.translationX = dx * 0.85f
                            miniBar.alpha = 1f - (abs(dx) / (v.width * 1.4f)).coerceAtMost(0.6f)
                            true
                        }
                        2 -> {
                            miniBar.translationY = dy.coerceAtLeast(0f) * 0.85f
                            miniBar.alpha = 1f - (dy / (dp(200).toFloat())).coerceIn(0f, 0.7f)
                            true
                        }
                        else -> false
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val t = vt
                    t?.addMovement(e)
                    t?.computeCurrentVelocity(1000)
                    val vx = t?.xVelocity ?: 0f
                    val vy = t?.yVelocity ?: 0f
                    t?.recycle()
                    vt = null
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    val c = controller
                    val up = e.actionMasked == MotionEvent.ACTION_UP
                    if (up && mode == 1 && c != null && (abs(dx) > dp(80) || abs(vx) > 900f)) {
                        val dir = if (dx < 0) -1 else 1          // -1: left = next
                        miniBar.animate().translationX(dir * v.width.toFloat()).alpha(0f).setDuration(170)
                            .setInterpolator(Motion.soft).withEndAction {
                                if (dir < 0) c.seekToNextMediaItem() else c.seekToPreviousMediaItem()
                                miniBar.translationX = -dir * dp(70).toFloat()
                                miniBar.animate().translationX(0f).alpha(1f).setDuration(Motion.IN)
                                    .setInterpolator(Motion.calm).start()
                            }.start()
                        true
                    } else if (up && mode == 2 && c != null && (dy > dp(70) || vy > 1100f)) {
                        miniBar.animate().translationY(dp(140).toFloat()).alpha(0f).setDuration(200)
                            .setInterpolator(Motion.soft).withEndAction {
                                c.pause()
                                c.clearMediaItems()
                                getSharedPreferences("auralis_state", MODE_PRIVATE).edit().clear().apply()
                                miniBar.translationY = dp(30).toFloat()
                                miniBar.animate().translationY(0f).alpha(1f).setDuration(Motion.IN)
                                    .setInterpolator(Motion.calm).start()
                            }.start()
                        true
                    } else if (mode != 0) {
                        miniBar.animate().translationX(0f).translationY(0f).alpha(1f).setDuration(280)
                            .setInterpolator(Motion.calm).start()
                        true
                    } else {
                        reset()
                        false
                    }
                }
                else -> false
            }
        }
        miniSeek.setOnTouchListener { v, e ->
            val c = controller
            val d = c?.duration ?: 0L
            if (c == null || d <= 0L) {
                false
            } else {
                val w = (v.width - v.paddingLeft - v.paddingRight).coerceAtLeast(1)
                val f = ((e.x - v.paddingLeft) / w).coerceIn(0f, 1f)
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        v.parent.requestDisallowInterceptTouchEvent(true)
                        miniScrub = true
                        miniFill.pivotX = 0f
                        miniFill.scaleX = f
                    }
                    MotionEvent.ACTION_MOVE -> {
                        miniFill.pivotX = 0f
                        miniFill.scaleX = f
                    }
                    MotionEvent.ACTION_UP -> {
                        c.seekTo((f * d).toLong())
                        miniScrub = false
                    }
                    MotionEvent.ACTION_CANCEL -> miniScrub = false
                }
                true
            }
        }
    }

    private fun neighbour(dir: Int): Int {
        val c = controller ?: return -1
        val i = if (dir < 0) c.nextMediaItemIndex else c.previousMediaItemIndex
        return if (i == C.INDEX_UNSET) -1 else i
    }

    private fun prepareGhost(dir: Int): Boolean {
        val c = controller ?: return false
        val i = neighbour(dir)
        if (i < 0) {
            ghostDir = 0
            ovGhost.visibility = View.INVISIBLE
            return false
        }
        val item = c.getMediaItemAt(i)
        val t = item.mediaId.toLongOrNull()?.let { byId[it] }
        gTitle.text = item.mediaMetadata.title ?: ""
        gTitle.setTextColor(overlayFg)
        gArtist.text = item.mediaMetadata.artist ?: ""
        ArtLoader.load(this, t, gArt, 512)
        ghostDir = dir
        ovGhost.translationX = -dir * ovPageHost.width.toFloat() + ovPage.translationX
        ovGhost.visibility = View.VISIBLE
        return true
    }

    /** Song change as a page turn: the old page leaves, the next one arrives at the same time. */
    private fun slidePage(dir: Int) {
        val c = controller ?: return
        if (pageAnimating || c.mediaItemCount == 0) return
        if (ghostDir != dir && !prepareGhost(dir)) return
        val w = ovPageHost.width.toFloat()
        pageAnimating = true
        if (dir < 0) c.seekToNextMediaItem() else c.seekToPreviousMediaItem()
        ovPage.animate().cancel()
        ovGhost.animate().cancel()
        ovPage.animate().translationX(dir * w).setDuration(320).setInterpolator(Motion.calm).start()
        ovGhost.animate().translationX(0f).setDuration(320).setInterpolator(Motion.calm)
            .withEndAction { finishPage() }.start()
    }

    private fun finishPage() {
        pageAnimating = false
        ghostDir = 0
        refreshNowPlaying()                 // new song goes into the page that is hidden behind the ghost
        ovPage.translationX = 0f
        ovGhost.postDelayed({
            if (!pageAnimating && ghostDir == 0) {
                ovGhost.visibility = View.INVISIBLE
                ovGhost.translationX = 0f
            }
        }, 160)
    }

    private fun cancelPage() {
        val w = ovPageHost.width.toFloat()
        val d = ghostDir
        ovPage.animate().translationX(0f).setDuration(280).setInterpolator(Motion.calm).start()
        if (d != 0) {
            ovGhost.animate().translationX(-d * w).setDuration(280).setInterpolator(Motion.calm)
                .withEndAction { if (!pageAnimating) { ovGhost.visibility = View.INVISIBLE; ghostDir = 0 } }.start()
        }
    }

    private fun reindexLyrics() {
        val tree = store.lyricsTree ?: return
        Thread {
            Lyrics.ensureIndex(applicationContext, tree)
            runOnUiThread { refresh() }
        }.start()
    }

    private fun setupOverlayDrag() {
        val slop = ViewConfiguration.get(this).scaledTouchSlop * 1.5f
        var downX = 0f
        var downY = 0f
        var mode = 0                         // 0 undecided, 1 pull down to close, 2 swipe the page
        var onArt = false
        var vt: VelocityTracker? = null
        overlay.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX
                    downY = e.rawY
                    mode = 0
                    val r = Rect()
                    onArt = !pageAnimating && ovPageHost.getGlobalVisibleRect(r) &&
                        r.contains(e.rawX.toInt(), e.rawY.toInt())
                    vt?.recycle()
                    vt = VelocityTracker.obtain().also { it.addMovement(e) }
                    overlay.animate().cancel()
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    vt?.addMovement(e)
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (mode == 0) {
                        if (abs(dx) > slop && abs(dx) > abs(dy) && onArt && !lyricsOn) mode = 2
                        else if (dy > slop && dy > abs(dx)) mode = 1
                    }
                    if (mode == 1) overlay.translationY = dy.coerceAtLeast(0f)
                    if (mode == 2) {
                        val w = ovPageHost.width.toFloat()
                        val dir = if (dx < 0) -1 else 1
                        if (dir != ghostDir) prepareGhost(dir)
                        if (ghostDir == dir) {
                            ovPage.translationX = dx
                            ovGhost.translationX = -dir * w + dx
                        } else {
                            ovPage.translationX = dx * 0.3f
                        }
                    }
                    true
                }
                else -> {
                    val t = vt
                    t?.addMovement(e)
                    t?.computeCurrentVelocity(1000)
                    val vx = t?.xVelocity ?: 0f
                    val vy = t?.yVelocity ?: 0f
                    t?.recycle()
                    vt = null
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    val up = e.actionMasked == MotionEvent.ACTION_UP
                    if (mode == 1) {
                        if (up && (dy > dp(150) || vy > 1300f)) closeOverlay()
                        else overlay.animate().translationY(0f).setDuration(300).setInterpolator(Motion.calm).start()
                    } else if (mode == 2) {
                        val dir = if (dx < 0) -1 else 1
                        val far = abs(dx) > ovPageHost.width * 0.28f
                        val fast = abs(vx) > 900f && vx * dx > 0f
                        if (up && ghostDir == dir && (far || fast)) slidePage(dir) else cancelPage()
                    }
                    mode = 0
                    true
                }
            }
        }
    }

    // ---- player menu (the three dots) and a simple queue list ----

    private fun showPlayerMenu() = sheet.show(getString(R.string.menu_title), ::fillPlayerMenu)

    private fun fillPlayerMenu(body: LinearLayout) {
        val c = controller
        sheetRow(body, getString(R.string.speed_fmt, speeds[speedIdx].toString())) {
            speedIdx = (speedIdx + 1) % speeds.size
            controller?.setPlaybackSpeed(speeds[speedIdx])
            sheet.refill(::fillPlayerMenu)
        }
        val minutes = sleepOptions[sleepIdx]
        sheetRow(body, if (minutes > 0) getString(R.string.sleep_fmt, minutes) else getString(R.string.sleep_off)) {
            sleepIdx = (sleepIdx + 1) % sleepOptions.size
            ui.removeCallbacks(sleepRunnable)
            if (sleepOptions[sleepIdx] > 0) ui.postDelayed(sleepRunnable, sleepOptions[sleepIdx] * 60_000L)
            sheet.refill(::fillPlayerMenu)
        }
        sheetRow(body, mixLabel) { sheet.hide { showMixSheet() } }
        sheetRow(body, getString(R.string.menu_shuffle), checked = c?.shuffleModeEnabled == true) {
            controller?.let { it.shuffleModeEnabled = !it.shuffleModeEnabled }
            sheet.refill(::fillPlayerMenu)
        }
        val rep = when (c?.repeatMode) {
            Player.REPEAT_MODE_ALL -> R.string.menu_repeat_all
            Player.REPEAT_MODE_ONE -> R.string.menu_repeat_one
            else -> R.string.menu_repeat_off
        }
        sheetRow(body, getString(rep)) {
            controller?.let {
                it.repeatMode = when (it.repeatMode) {
                    Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                    Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                    else -> Player.REPEAT_MODE_OFF
                }
            }
            sheet.refill(::fillPlayerMenu)
        }
        sheetRow(body, getString(R.string.act_add_title)) {
            val id = controller?.currentMediaItem?.mediaId?.toLongOrNull()
            sheet.hide { if (id != null) showAddToPlaylistFor(listOf(id)) }
        }
    }

    // ---- resume where the person left off ----

    private fun tryResume() {
        if (resumeDone) return
        val c = controller ?: return
        if (byId.isEmpty()) return
        resumeDone = true
        if (pendingUri != null || c.mediaItemCount > 0) return
        val sp = getSharedPreferences("auralis_state", MODE_PRIVATE)
        val raw = sp.getString("ids", null) ?: return
        val ids: List<Long> = try {
            val a = JSONArray(raw)
            (0 until a.length()).map { a.getLong(it) }
        } catch (e: Exception) {
            return
        }
        val curId = ids.getOrNull(sp.getInt("index", 0))
        val tracks = ids.mapNotNull { byId[it] }
        if (tracks.isEmpty()) return
        val idx = tracks.indexOfFirst { it.id == curId }.coerceAtLeast(0)
        c.shuffleModeEnabled = sp.getBoolean("shuffle", false)
        c.repeatMode = sp.getInt("repeat", Player.REPEAT_MODE_OFF)
        MixState.autoMix = sp.getBoolean("auto", false)
        MixState.preview = false
        updateMixChip()
        c.setMediaItems(tracks.map { toItem(it) }, idx, sp.getLong("pos", 0L))
        c.prepare()   // ready, but not playing: the person presses play
    }

    // ---- album-art tint of the whole app ----

    private fun tintFrom(art: Int?) {
        val base = themeColor(R.attr.cBg1)
        val target = if (!store.artTint || store.theme == 2 || art == null) base
        else ColorUtils.blendARGB(base, art, if (store.theme == 1) 0.18f else 0.34f)
        animateTint(target)
    }

    private fun animateTint(target: Int) {
        ValueAnimator.ofObject(ArgbEvaluator(), tintColor, target).apply {
            duration = 1000
            addUpdateListener {
                tintColor = it.animatedValue as Int
                root.background = GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(tintColor, themeColor(R.attr.cBg0))
                )
            }
            start()
        }
    }

    // ---- seek bar markers (where AutoMix / skip-silence will jump) ----

    private fun updateMarks() {
        val id = controller?.currentMediaItem?.mediaId?.toLongOrNull()
        val on = MixState.autoMix || store.skipSilence
        val info = if (id != null && on) MixAnalyzer.get(id) else null
        val key = "$id|$on|${info?.skips?.size}|${info?.startMs}|${info?.endMs}"
        if (key == marksKey) return
        marksKey = key
        val ranges = ArrayList<LongArray>()
        if (info != null && info.ok) {
            if (info.startMs > 1500L) ranges.add(longArrayOf(0L, info.startMs))
            if (info.durationMs - info.endMs > 1500L) ranges.add(longArrayOf(info.endMs, info.durationMs))
            ranges.addAll(info.skips)
        }
        ovMarks.set(info?.durationMs ?: 0L, ranges)
    }

    private fun onTrackChanged(track: Track?) {
        lyrics = null
        lyricsTrackId = -1L
        lyricIdx = -2
        lyricViews.clear()
        ovLyricsBody.removeAllViews()
        ovLyricLine.setText(R.string.ov_lyrics_label)
        if (store.lyricsTree != null) loadLyrics()
        updateMarks()
    }

    // ---- lyrics ----

    private fun onLyricsChip() {
        if (store.lyricsTree == null) {
            sheet.show(getString(R.string.ov_lyrics)) { body ->
                sheetText(body, getString(R.string.lyr_hint))
                sheetButton(body, getString(R.string.set_lyrics)) { sheet.hide { pickLyrics.launch(null) } }
            }
            return
        }
        setLyricsMode(!lyricsOn)
    }

    private fun setLyricsMode(on: Boolean) {
        lyricsOn = on
        ovLyricsScroll.visibility = if (on) View.VISIBLE else View.GONE
        ovArt.visibility = if (on) View.INVISIBLE else View.VISIBLE
        if (on) loadLyrics()
    }

    private fun lyricText(text: String, strong: Boolean): TextView {
        val tv = TextView(this)
        tv.text = text
        tv.textSize = 20f
        tv.gravity = android.view.Gravity.CENTER
        tv.setPadding(dp(8), dp(9), dp(8), dp(9))
        tv.setTextColor(Color.WHITE)
        tv.alpha = if (strong) 0.92f else 0.4f
        ovLyricsBody.addView(tv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return tv
    }

    private fun loadLyrics() {
        val id = controller?.currentMediaItem?.mediaId?.toLongOrNull()
        val t = id?.let { byId[it] }
        if (t == null) {
            ovLyricsBody.removeAllViews()
            lyricText(getString(R.string.lyr_none), true)
            return
        }
        if (lyricsTrackId == t.id && ovLyricsBody.childCount > 0) return
        ovLyricsBody.removeAllViews()
        lyricViews.clear()
        lyricText(getString(R.string.lyr_loading), true)
        val tree = store.lyricsTree
        Thread {
            Lyrics.ensureIndex(applicationContext, tree)
            val d = Lyrics.find(applicationContext, t)
            runOnUiThread {
                if (controller?.currentMediaItem?.mediaId?.toLongOrNull() == t.id) {
                    lyricsTrackId = t.id
                    lyrics = d
                    renderLyrics(d)
                }
            }
        }.start()
    }

    private fun renderLyrics(d: LyricsData?) {
        ovLyricsBody.removeAllViews()
        lyricViews.clear()
        lyricIdx = -2
        if (d == null) {
            lyricText(getString(R.string.lyr_none), true)
            return
        }
        for (line in d.lines) {
            val tv = lyricText(if (line.text.isEmpty()) "♪" else line.text, !d.synced)
            if (d.synced) tv.setOnClickListener { controller?.seekTo(line.timeMs) }
            lyricViews.add(tv)
        }
        controller?.let { tickLyrics(it.currentPosition) }
    }

    private fun tickLyrics(posMs: Long) {
        val d = lyrics ?: return
        if (!d.synced || lyricViews.size != d.lines.size) return
        val idx = Lyrics.currentIndex(d, posMs)
        if (idx == lyricIdx) return
        lyricViews.getOrNull(lyricIdx)?.animate()?.alpha(0.4f)?.setDuration(Motion.FADE)?.start()
        val cur = lyricViews.getOrNull(idx) ?: run { lyricIdx = idx; return }
        cur.animate().alpha(1f).setDuration(Motion.FADE).start()
        lyricIdx = idx
        ovLyricLine.text = d.lines.getOrNull(idx)?.text?.takeIf { it.isNotBlank() } ?: getString(R.string.ov_lyrics_label)
        val target = (cur.top + cur.height / 2 - ovLyricsScroll.height / 2).coerceAtLeast(0)
        ovLyricsScroll.smoothScrollTo(0, target)
    }

    // ---- in-app equalizer ----

    private val eqTiles = listOf(
        Triple("custom", "🎛", R.string.eq_p_custom), Triple("bass", "🔊", R.string.eq_p_bass),
        Triple("vocal", "🎤", R.string.eq_p_vocal), Triple("treble", "🔔", R.string.eq_p_treble),
        Triple("normal", "🙂", R.string.eq_p_normal), Triple("pop", "🎶", R.string.eq_p_pop),
        Triple("electronic", "⚡", R.string.eq_p_electronic), Triple("metal", "🤘", R.string.eq_p_metal),
        Triple("rnb", "🎩", R.string.eq_p_rnb), Triple("folk", "🪕", R.string.eq_p_folk),
        Triple("dance", "🕺", R.string.eq_p_dance), Triple("jazz", "🎷", R.string.eq_p_jazz),
        Triple("classical", "🎻", R.string.eq_p_classical), Triple("latin", "💃", R.string.eq_p_latin)
    )

    private fun showEqSheet() = sheet.show(getString(R.string.eq_title), ::fillEq)

    private fun applyEq(values: FloatArray, preset: String) {
        Fx.setAll(values)
        store.eqGains = Fx.gains.copyOf()
        store.eqPreset = preset
        if (!store.eqOn) {
            store.eqOn = true
            Fx.setOn(true)
        }
    }

    private fun fillEq(body: LinearLayout) {
        val head = LinearLayout(this)
        head.orientation = LinearLayout.HORIZONTAL
        head.gravity = android.view.Gravity.CENTER_VERTICAL
        val label = TextView(this)
        label.text = getString(R.string.eq_on)
        label.textSize = 15f
        label.setTextColor(themeColor(R.attr.cTextSoft))
        head.addView(label, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val sw = androidx.appcompat.widget.SwitchCompat(this)
        sw.isChecked = store.eqOn
        sw.setOnCheckedChangeListener { _, on ->
            store.eqOn = on
            Fx.setOn(on)
        }
        head.addView(sw)
        body.addView(head, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val bands = EqBandsView(this)
        bands.gains = store.eqGains
        bands.onChange = { _, _ ->
            applyEq(bands.gains.copyOf(), "custom")
            if (!sw.isChecked) sw.isChecked = true
        }
        bands.onDone = { sheet.refill(::fillEq) }
        body.addView(bands, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(230)))

        val current = store.eqPreset
        for (pair in eqTiles.chunked(2)) {
            val row = LinearLayout(this)
            row.orientation = LinearLayout.HORIZONTAL
            for ((id, _, name) in pair) {
                val on = id == current
                val tv = TextView(this)
                tv.text = getString(name)
                tv.textSize = 14f
                tv.typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                tv.gravity = android.view.Gravity.BOTTOM or android.view.Gravity.START
                tv.setPadding(dp(14), dp(10), dp(10), dp(12))
                tv.minHeight = dp(76)
                tv.setBackgroundResource(if (on) R.drawable.bg_tile_sel else R.drawable.bg_tile)
                tv.setTextColor(if (on) 0xFF151517.toInt() else themeColor(R.attr.cTextSoft))
                tv.setOnClickListener {
                    val values = if (id == "custom") store.eqGains else Fx.presets.first { it.first == id }.second.copyOf()
                    applyEq(values, id)
                    sheet.refill(::fillEq)
                }
                val lp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                lp.setMargins(dp(5), dp(5), dp(5), dp(5))
                row.addView(tv, lp)
            }
            body.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
    }

    // ---- queue screen ----

    private fun buildQueueRows() {
        val c = controller ?: return
        val rows = ArrayList<Row>()
        for (i in 0 until c.mediaItemCount) {
            val item = c.getMediaItemAt(i)
            val id = item.mediaId.toLongOrNull()
            val t = id?.let { byId[it] }
            rows.add(
                Row(
                    title = item.mediaMetadata.title?.toString() ?: t?.title ?: "",
                    sub = item.mediaMetadata.artist?.toString() ?: "",
                    artTrack = t,
                    trackId = id,
                    badge = t != null && Lyrics.has(t),
                    onClick = {
                        c.seekToDefaultPosition(i)
                        c.play()
                    }
                )
            )
        }
        qAdapter.submit(rows)
        qCount.text = getString(R.string.songs_fmt, rows.size)
        qAdapter.setPlaying(c.currentMediaItem?.mediaId?.toLongOrNull(), c.isPlaying)
    }

    private fun updateQueuePills() {
        val c = controller ?: return
        fun pill(v: ImageView, on: Boolean) {
            v.setBackgroundResource(if (on) R.drawable.bg_tile_sel else R.drawable.bg_tile)
            v.imageTintList = ColorStateList.valueOf(if (on) 0xFF151517.toInt() else 0xFFEDEDED.toInt())
        }
        pill(qRepeatAll, c.repeatMode == Player.REPEAT_MODE_ALL)
        pill(qRepeatOne, c.repeatMode == Player.REPEAT_MODE_ONE)
        pill(qShuffle, c.shuffleModeEnabled)
    }

    private fun openQueue() {
        val c = controller ?: return
        if (c.mediaItemCount == 0 || queueOpen) return
        buildQueueRows()
        updateQueuePills()
        queueOpen = true
        queuePanel.visibility = View.VISIBLE
        queuePanel.translationY = resources.displayMetrics.heightPixels.toFloat()
        queuePanel.animate().translationY(0f).setDuration(Motion.IN + 60).setInterpolator(Motion.calm).start()
        (queueList.layoutManager as LinearLayoutManager)
            .scrollToPositionWithOffset(c.currentMediaItemIndex.coerceAtLeast(0), dp(8))
        updateBack()
    }

    private fun closeQueue() {
        if (!queueOpen) return
        queueOpen = false
        queuePanel.animate().translationY(resources.displayMetrics.heightPixels.toFloat())
            .setDuration(Motion.OUT + 60).setInterpolator(Motion.soft)
            .withEndAction { if (!queueOpen) queuePanel.visibility = View.GONE }.start()
        updateBack()
    }
}
