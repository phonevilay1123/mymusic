package la.mymusic.app

import android.app.PictureInPictureParams
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.util.Rational
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.OrientationEventListener
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.text.HtmlCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.recyclerview.widget.LinearLayoutManager
import coil.load
import coil.transform.CircleCropTransformation
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import la.mymusic.app.databinding.ActivityWatchBinding
import androidx.media3.common.PlaybackParameters
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.pow

/** The video page: player on top, details and "up next" below. */
@UnstableApi
class WatchActivity : AppCompatActivity() {

    private lateinit var b: ActivityWatchBinding
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private val controller: MediaController?
        get() = controllerFuture?.takeIf { it.isDone && !it.isCancelled }?.let { runCatching { it.get() }.getOrNull() }

    /** The player's own queue: what is listed is what plays next, in this order. */
    private val related = VideoAdapter(compact = true, isQueue = true) { v -> playFromQueue(v) }
    private var playlistJob: Job? = null
    private var pending: MediaItem? = null      // to start once the player is connected
    private var shownId: String? = null         // video whose details are on the page
    private var details: VideoDetails? = null
    private var detailsJob: Job? = null
    private var hintJob: Job? = null
    private var descExpanded = false

    private var fullscreen = false
    private var tabletFullscreen = false        // tablets: fullscreen only by the button
    private var minimizing = false
    private var locked = false                   // screen lock: touches on the video do nothing
    private var unlockHideJob: Job? = null

    /** Tablet: wide enough for YouTube's two-column watch page. */
    private val isTablet get() = resources.configuration.smallestScreenWidthDp >= 600

    private fun wantFullscreen(c: Configuration = resources.configuration) =
        if (isTablet) tabletFullscreen else c.orientation == Configuration.ORIENTATION_LANDSCAPE
    private var unlockWhen: Int = UNLOCK_NONE   // free rotation again once the phone matches
    private lateinit var orientationListener: OrientationEventListener

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        b = ActivityWatchBinding.inflate(layoutInflater)
        setContentView(b.root)

        ViewCompat.setOnApplyWindowInsetsListener(b.root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            if (fullscreen || isInPip()) v.updatePadding(top = 0, bottom = 0)
            else v.updatePadding(top = bars.top, bottom = bars.bottom)
            insets
        }

        b.related.layoutManager = LinearLayoutManager(this)
        b.related.adapter = related

        setupPlayerView()
        setupHeader()
        if (savedInstanceState == null) open(intent)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    locked -> showUnlockButton()
                    fullscreen -> setFullscreenRequested(false)
                    else -> minimize()
                }
            }
        })

        orientationListener = object : OrientationEventListener(this) {
            override fun onOrientationChanged(deg: Int) {
                if (deg < 0 || unlockWhen == UNLOCK_NONE) return
                // Rotation is locked on the phone: letting go here would turn the video
                // upright again, so stay as the fullscreen button set it.
                if (!autoRotateOn()) return
                val portrait = deg < 20 || deg > 340
                val landscape = deg in 70..110 || deg in 250..290
                if ((unlockWhen == UNLOCK_PORTRAIT && portrait) ||
                    (unlockWhen == UNLOCK_LANDSCAPE && landscape)
                ) {
                    unlockWhen = UNLOCK_NONE
                    requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                }
            }
        }
        applyLayout(wantFullscreen())

        // Slide up into view, like opening a video on YouTube.
        if (savedInstanceState == null) {
            b.root.translationY = resources.displayMetrics.heightPixels * 0.25f
            b.root.alpha = 0f
            b.root.animate().translationY(0f).alpha(1f).setDuration(220)
                .setInterpolator(android.view.animation.DecelerateInterpolator()).start()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        open(intent)
    }

    private fun open(intent: Intent) {
        intent.getStringExtra(EXTRA_PLAYLIST)?.let { openPlaylist(it); return }
        intent.getStringExtra(EXTRA_MY_PLAYLIST)?.let { id ->
            val l = PlaylistStore.get(id) ?: return
            pendingStart = intent.getIntExtra(EXTRA_START, 0).coerceIn(0, (l.items.size - 1).coerceAtLeast(0))
            if (l.items.isNotEmpty()) pendingList = SongList(l.name, false, l.items, null, null)
            startPending()
            return
        }
        itemFromIntent(intent)?.let(::play)
    }

    /** Loads a playlist or mix and plays it from the top, in its own order. */
    private fun openPlaylist(url: String) {
        playlistJob?.cancel()
        b.header.error.visibility = View.GONE
        b.loading.visibility = View.VISIBLE
        playlistJob = lifecycleScope.launch {
            try {
                val list = YtRepository.playlist(url)
                if (list.items.isEmpty()) throw java.io.IOException(getString(R.string.no_results))
                pendingList = list
                pendingStart = 0
                startPending()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                b.loading.visibility = View.GONE
                b.header.error.text = getString(R.string.error_load, ErrorText.of(this@WatchActivity, e))
                b.header.error.visibility = View.VISIBLE
            }
        }
    }

    private var pendingList: SongList? = null
    private var pendingStart = 0

    /** Starts what was asked for, once the player is connected. */
    private fun startPending() {
        val c = controller ?: return
        pendingList?.let { list ->
            pendingList = null
            pending = null
            PlaybackService.startingList = list
            c.setMediaItems(list.items.map(Media::online), pendingStart, 0)
            c.prepare()
            c.play()
            show(Media.online(list.items[pendingStart]))
            return
        }
        pending?.let { pending = null; play(it) }
    }

    private fun itemFromIntent(intent: Intent): MediaItem? {
        intent.getStringExtra(EXTRA_DOWNLOAD)?.let { id ->
            return DownloadStore.get(id)?.let(Media::offline)
        }
        val id = intent.getStringExtra(EXTRA_ID) ?: return null
        return Media.online(
            VideoItem(
                id, intent.getStringExtra(EXTRA_TITLE).orEmpty(),
                intent.getStringExtra(EXTRA_CHANNEL).orEmpty(),
                intent.getStringExtra(EXTRA_THUMB), null, 0, -1, null, false,
            )
        )
    }

    // ---------------------------------------------------------------- connection

    override fun onStart() {
        super.onStart()
        Updater.resumePendingInstall(this)
        orientationListener.enable()
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        val future = MediaController.Builder(this, token).buildAsync()
        controllerFuture = future
        future.addListener({
            val c = controller ?: return@addListener
            b.playerView.player = c
            setVideoEnabled(c, true)
            c.addListener(listener)
            if (pending != null || pendingList != null) startPending()
            else if (playlistJob?.isActive != true) c.currentMediaItem?.let { show(it) }
            showQueue()
        }, MoreExecutors.directExecutor())
    }

    override fun onStop() {
        orientationListener.disable()
        controller?.let { c ->
            // Screen off or app in the background: keep the sound, stop fetching the picture.
            if (!isInPip()) setVideoEnabled(c, false)
            c.removeListener(listener)
        }
        b.playerView.player = null
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
        super.onStop()
    }

    private fun setVideoEnabled(c: MediaController, on: Boolean) {
        c.trackSelectionParameters = c.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, !on)
            .build()
    }

    private fun play(item: MediaItem) {
        val c = controller ?: run { pending = item; return }
        if (c.currentMediaItem?.mediaId != item.mediaId) {
            playlistJob?.cancel()
            PlaybackService.startingList = null
            c.setMediaItem(item)
            c.prepare()
        } else if (c.playbackState == Player.STATE_IDLE) {
            c.prepare()     // it had failed: tapping it again tries again
        }
        c.play()
        show(item)
        b.scroll.scrollTo(0, 0)
    }

    /** A song in the mix: jump to it and keep the mix. Another video: start fresh from it. */
    private fun playFromQueue(v: VideoItem) {
        val c = controller ?: return
        // The list shows the current song and what follows.
        val index = (c.currentMediaItemIndex until c.mediaItemCount)
            .firstOrNull { c.getMediaItemAt(it).mediaId == v.id }
        if (index == null || PlaybackService.instance?.queueKind == PlaybackService.QueueKind.RELATED) {
            play(Media.online(v))
            return
        }
        if (index != c.currentMediaItemIndex) c.seekTo(index, 0)
        if (c.playbackState == Player.STATE_IDLE) c.prepare()
        c.play()
        b.scroll.scrollTo(0, 0)
    }

    /** Lists the current song and everything after it. */
    private fun showQueue() {
        val c = controller ?: return
        val h = b.header
        val index = c.currentMediaItemIndex
        val service = PlaybackService.instance
        val list = service?.queueKind ?: PlaybackService.QueueKind.RELATED
        val offline = c.currentMediaItem?.mediaId.orEmpty().startsWith(PlaybackService.DOWNLOAD_PREFIX)
        val isList = list != PlaybackService.QueueKind.RELATED
        val from = if (isList) index else index + 1
        val rows = if (offline || c.mediaItemCount == 0) emptyList()
        else (from until c.mediaItemCount).map { Media.row(c.getMediaItemAt(it)) }
        related.playingId = c.currentMediaItem?.mediaId
        related.submit(rows)
        if (isList && c.mediaItemCount > 1) {
            h.queueTitle.text = service?.queueTitle?.ifBlank { null } ?: getString(R.string.playlist)
            h.queueCount.text = getString(
                if (list == PlaybackService.QueueKind.MIX) R.string.mix_position else R.string.list_position,
                index + 1, c.mediaItemCount,
            )
            h.queueCount.visibility = View.VISIBLE
        } else {
            h.queueTitle.setText(R.string.up_next)
            h.queueCount.visibility = View.GONE
        }
    }

    private val listener = object : Player.Listener {
        override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
            showQueue()
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            mediaItem?.let { show(it) }
            showQueue()
        }

        override fun onPlayerError(error: PlaybackException) {
            // The player is already trying again (new links, or waiting for the network).
            if (PlaybackService.instance?.recovering == true) return
            val reason = ErrorText.of(this@WatchActivity, error)
            Toast.makeText(this@WatchActivity, getString(R.string.error_play, reason), Toast.LENGTH_LONG).show()
            // Usually means YouTube changed something: look for a fixed build right away.
            if (!ErrorText.isNetwork(error)) Updater.onPlaybackBroken(this@WatchActivity, lifecycleScope)
        }

        override fun onEvents(player: Player, events: Player.Events) {
            if (events.contains(Player.EVENT_TRACKS_CHANGED)) updateQualityLabel()
            if (events.contains(Player.EVENT_PLAYBACK_PARAMETERS_CHANGED)) updateKeyLabel()
        }
    }

    // ---------------------------------------------------------------- page content

    private fun show(item: MediaItem) {
        val id = item.mediaId
        if (id == shownId) return
        shownId = id
        details = null
        descExpanded = false
        detailsJob?.cancel()
        val h = b.header

        h.title.text = item.mediaMetadata.title
        h.title.isSelected = true       // one line; a long title scrolls by itself
        h.channel.text = item.mediaMetadata.artist
        h.meta.text = ""
        h.subs.text = ""
        h.description.text = ""
        h.avatar.setImageDrawable(null)
        h.btnLike.text = getString(R.string.like)
        h.error.visibility = View.GONE
        h.aiWarning.visibility = View.GONE
        val offline = id.startsWith(PlaybackService.DOWNLOAD_PREFIX)
        h.btnDownload.visibility = if (offline) View.GONE else View.VISIBLE
        h.btnBlock.visibility = if (offline) View.GONE else View.VISIBLE
        // key row and description are hidden: the key control is on the video itself
        h.upNextRow.visibility = if (offline) View.GONE else View.VISIBLE
        updateKeyLabel()
        if (offline) {
            h.meta.text = getString(R.string.offline)
            return
        }
        updateQualityLabel()

        b.loading.visibility = View.VISIBLE
        detailsJob = lifecycleScope.launch {
            try {
                val d = YtRepository.details(id)
                details = d
                bindDetails(d)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                h.error.text = getString(R.string.error_load, ErrorText.of(this@WatchActivity, e))
                h.error.visibility = View.VISIBLE
            } finally {
                if (shownId == id) b.loading.visibility = View.GONE
            }
        }
    }

    private fun bindDetails(d: VideoDetails) {
        val h = b.header
        if (h.title.text.toString() != d.item.title) h.title.text = d.item.title
        h.meta.text = videoSubtitle(d.item, withChannel = false)
        h.channel.text = d.item.channel
        h.subs.text = if (d.subscribers >= 0) getString(R.string.subscribers, formatCount(d.subscribers)) else ""
        h.avatar.load(d.item.avatar) { transformations(CircleCropTransformation()) }
        h.btnLike.text = if (d.likes >= 0) formatCount(d.likes) else getString(R.string.like)
        h.aiWarning.visibility = if (d.looksAi) View.VISIBLE else View.GONE
        h.aiWarning.setText(R.string.ai_warning)
        checkAiLabel(d)
        h.description.text = HtmlCompat.fromHtml(d.descriptionHtml, HtmlCompat.FROM_HTML_MODE_COMPACT)
    }

    private fun setupHeader() {
        val h = b.header
        h.descCard.setOnClickListener {
            descExpanded = !descExpanded
            h.description.maxLines = if (descExpanded) Int.MAX_VALUE else 3
        }
        h.autoplay.isChecked = Prefs.autoplay
        h.autoplay.setOnCheckedChangeListener { _, on -> Prefs.autoplay = on }
        h.keyDown.setOnClickListener { changeKey(-1) }
        h.keyUp.setOnClickListener { changeKey(+1) }
        h.keyReset.setOnClickListener { setKey(0) }
        h.btnBlock.setOnClickListener { blockChannel() }
        h.btnDownload.setOnClickListener { pickDownload() }
        h.btnShare.setOnClickListener {
            val id = shownId ?: return@setOnClickListener
            val title = details?.item?.title ?: b.header.title.text
            startActivity(
                Intent.createChooser(
                    Intent(Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(Intent.EXTRA_TEXT, "$title\nhttps://youtu.be/$id"),
                    getString(R.string.share),
                )
            )
        }
    }

    // ---------------------------------------------------------------- key (pitch)

    /** Current key shift in semitones, from the player's pitch factor. */
    private fun currentKey(): Int {
        val pitch = controller?.playbackParameters?.pitch ?: 1f
        return Math.round(12 * ln(pitch.toDouble()) / ln(2.0)).toInt()
    }

    private fun setKey(semitones: Int) {
        val c = controller ?: return
        val pitch = 2.0.pow(semitones / 12.0).toFloat()
        c.playbackParameters = PlaybackParameters(c.playbackParameters.speed, pitch)
    }

    private fun keyText(k: Int) = when {
        k > 0 -> "+$k"
        else -> k.toString()
    }

    private fun changeKey(delta: Int) = setKey((currentKey() + delta).coerceIn(-12, 12))

    private fun updateKeyLabel() {
        val k = currentKey()
        val h = b.header
        h.keyValue.text = keyText(k)
        h.keyValue.setTextColor(
            com.google.android.material.color.MaterialColors.getColor(
                h.keyValue,
                if (k == 0) com.google.android.material.R.attr.colorOnSurface
                else androidx.appcompat.R.attr.colorPrimary,
            )
        )
        b.playerKey.text = getString(R.string.key_value, keyText(k))
    }

    // ---------------------------------------------------------------- blocking

    /** Reads YouTube's "Made with AI" label for this video; hides its channel from lists when set. */
    private fun checkAiLabel(d: VideoDetails) {
        if (d.item.id.isEmpty()) return
        if (AiScanner.isChecked(d.item.channelUrl) && !AiScanner.isAiChannel(d.item.channelUrl, d.item.channel)) return
        lifecycleScope.launch {
            delay(5000)     // let the video start first
            if (shownId != d.item.id) return@launch
            val labelled = withContext(Dispatchers.IO) { AiScanner.madeWithAi(d.item.id) } == true
            if (!labelled || shownId != d.item.id) return@launch
            b.header.aiWarning.setText(R.string.ai_labelled)
            b.header.aiWarning.visibility = View.VISIBLE
            if (Prefs.hideAi) AiScanner.markAi(d.item.channelUrl, d.item.channel)
        }
    }

    private fun blockChannel() {
        val d = details ?: return
        val name = d.item.channel
        MaterialAlertDialogBuilder(this)
            .setMessage(getString(R.string.block_confirm, name))
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.block_channel) { _, _ ->
                Prefs.blockedChannels = Prefs.blockedChannels + (d.item.channelUrl.orEmpty() to name)
                AiScanner.notifyHidden(d.item.channelUrl.orEmpty(), name)
                Toast.makeText(this, getString(R.string.blocked, name), Toast.LENGTH_SHORT).show()
                // Move on to something else, like "Not interested" does.
                controller?.let { it.seekToNextMediaItem(); it.play() }
            }
            .show()
    }

    private fun updateQualityLabel() {
        val height = PlaybackService.instance?.currentHeight ?: 0
        val text = if (height > 0) getString(R.string.quality_value, height) else getString(R.string.quality)
        b.playerQuality.text = text
    }

    /** Quality list as a menu right on the video. */
    private fun pickQualityOnVideo(anchor: View) {
        val heights = details?.heights?.filter { it <= 2160 }?.ifEmpty { null } ?: Prefs.qualities
        val current = PlaybackService.instance?.currentHeight ?: Prefs.quality
        val menu = android.widget.PopupMenu(this, anchor)
        heights.forEachIndexed { i, hgt ->
            menu.menu.add(0, i, i, getString(R.string.quality_value, hgt)).apply {
                isCheckable = true
                isChecked = hgt == current
            }
        }
        menu.menu.setGroupCheckable(0, true, true)
        menu.setOnMenuItemClickListener { item ->
            Prefs.quality = heights[item.itemId]
            PlaybackService.instance?.reloadCurrent()
            true
        }
        menu.show()
    }

    private fun pickDownload() {
        val d = details ?: return
        val heights = d.heights.filter { it <= 1080 }
        val labels = listOf(getString(R.string.audio_only)) +
            heights.map { getString(R.string.quality_value, it) }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.download)
            .setItems(labels.toTypedArray()) { _, which ->
                if (which == 0) DownloadService.start(this, d.item, audioOnly = true, height = 0)
                else DownloadService.start(this, d.item, audioOnly = false, height = heights[which - 1])
                Toast.makeText(this, R.string.download_started, Toast.LENGTH_SHORT).show()
            }
            .show()
    }

    // ---------------------------------------------------------------- player view

    private fun setupPlayerView() {
        val pv = b.playerView
        pv.setShowNextButton(true)
        pv.setShowPreviousButton(true)
        pv.setShowFastForwardButton(false)
        pv.setShowRewindButton(false)
        pv.controllerShowTimeoutMs = 3000
        pv.setFullscreenButtonClickListener { setFullscreenRequested(it) }
        // Blue progress bar to match the app colour.
        pv.findViewById<androidx.media3.ui.DefaultTimeBar>(androidx.media3.ui.R.id.exo_progress)?.apply {
            val blue = androidx.core.content.ContextCompat.getColor(this@WatchActivity, R.color.brand)
            setPlayedColor(blue)
            setScrubberColor(blue)
        }

        // Key and quality buttons on the video appear and hide with the controls.
        pv.setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { vis ->
            b.playerTools.visibility = if (isInPictureInPictureMode || locked) View.GONE else vis
        })
        b.playerLock.setOnClickListener { setLocked(true) }
        b.unlockButton.setOnClickListener { setLocked(false) }
        b.playerKeyDown.setOnClickListener { changeKey(-1); pv.showController() }
        b.playerKeyUp.setOnClickListener { changeKey(+1); pv.showController() }
        b.playerQuality.setOnClickListener { pv.showController(); pickQualityOnVideo(it) }

        // Tap: show/hide controls. Double-tap left/right: jump 10 seconds.
        val detector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (pv.isControllerFullyVisible) pv.hideController() else pv.showController()
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                val c = controller ?: return false
                val back = e.x < pv.width / 2f
                val target = c.currentPosition + if (back) -10_000 else 10_000
                c.seekTo(target.coerceIn(0, if (c.duration > 0) c.duration else Long.MAX_VALUE))
                showSeekHint(back)
                return true
            }
        })
        // No performClick() here: PlayerView's click also toggles the controls, which
        // would undo the single-tap toggle above and make the controls flash and vanish.
        // Drag the video down: shrink to the mini player (or leave fullscreen).
        val slop = android.view.ViewConfiguration.get(this).scaledTouchSlop * 2
        var startX = 0f
        var startY = 0f
        var dragging = false
        var tracker: android.view.VelocityTracker? = null
        @Suppress("ClickableViewAccessibility")
        pv.setOnTouchListener { _, e ->
            if (locked) {
                if (e.actionMasked == MotionEvent.ACTION_UP) showUnlockButton()
                return@setOnTouchListener true
            }
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = e.rawX; startY = e.rawY; dragging = false
                    tracker?.recycle(); tracker = android.view.VelocityTracker.obtain()
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - startX
                    val dy = e.rawY - startY
                    if (!dragging && dy > slop && dy > abs(dx) * 1.5f && !isInPip()) {
                        dragging = true
                        pv.hideController()
                        // Stop the tap detector from treating this as a tap.
                        val cancel = MotionEvent.obtain(e).apply { action = MotionEvent.ACTION_CANCEL }
                        detector.onTouchEvent(cancel)
                        cancel.recycle()
                    }
                    if (dragging && !fullscreen) dragTo(dy)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (dragging) {
                    tracker?.addMovement(e)
                    tracker?.computeCurrentVelocity(1000)
                    val vy = tracker?.yVelocity ?: 0f
                    val dy = e.rawY - startY
                    val far = dy > b.root.height * 0.18f || vy > 1500
                    when {
                        e.actionMasked == MotionEvent.ACTION_CANCEL -> if (!fullscreen) snapBack()
                        fullscreen -> if (far) setFullscreenRequested(false)
                        far -> minimize()
                        else -> snapBack()
                    }
                    dragging = false
                    tracker?.recycle(); tracker = null
                    return@setOnTouchListener true
                }
            }
            tracker?.addMovement(e)
            if (!dragging) detector.onTouchEvent(e)
            true
        }
    }

    /** While locked, every touch on the screen is ignored except the unlock button. */
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (!locked) return super.dispatchTouchEvent(ev)
        val u = b.unlockButton
        if (u.visibility == View.VISIBLE) {
            val r = android.graphics.Rect()
            u.getGlobalVisibleRect(r)
            if (r.contains(ev.rawX.toInt(), ev.rawY.toInt())) return super.dispatchTouchEvent(ev)
        }
        if (ev.actionMasked == MotionEvent.ACTION_UP) showUnlockButton()
        return true
    }

    /** Screen lock: hides the controls and ignores touches on the screen until unlocked. */
    private fun setLocked(on: Boolean) {
        locked = on
        val pv = b.playerView
        unlockHideJob?.cancel()
        b.unlockButton.visibility = View.GONE
        if (on) {
            pv.hideController()
            pv.useController = false
            b.playerTools.visibility = View.GONE
            Toast.makeText(this, R.string.screen_locked, Toast.LENGTH_SHORT).show()
        } else {
            pv.useController = !isInPip()
            pv.showController()
        }
    }

    private fun showUnlockButton() {
        b.unlockButton.visibility = View.VISIBLE
        unlockHideJob?.cancel()
        unlockHideJob = lifecycleScope.launch {
            kotlinx.coroutines.delay(2500)
            b.unlockButton.visibility = View.GONE
        }
    }

    private fun showSeekHint(back: Boolean) {
        val show = if (back) b.seekHintLeft else b.seekHintRight
        val other = if (back) b.seekHintRight else b.seekHintLeft
        other.visibility = View.GONE
        show.visibility = View.VISIBLE
        hintJob?.cancel()
        hintJob = lifecycleScope.launch {
            delay(600)
            show.visibility = View.GONE
        }
    }

    // ---------------------------------------------------------------- fullscreen + PiP

    private fun autoRotateOn() = android.provider.Settings.System.getInt(
        contentResolver, android.provider.Settings.System.ACCELEROMETER_ROTATION, 0
    ) == 1

    private fun setFullscreenRequested(on: Boolean) {
        if (isTablet) {
            tabletFullscreen = on
            applyLayout(on)
            return
        }
        // Android 8.0 refuses orientation requests from see-through windows.
        if (Build.VERSION.SDK_INT == Build.VERSION_CODES.O) { applyLayout(on); return }
        // Some phones ignore the request from a see-through window, so be solid while fullscreen.
        if (on && Build.VERSION.SDK_INT >= 30) setTranslucent(false)
        if (on) {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            unlockWhen = UNLOCK_LANDSCAPE
        } else if (!autoRotateOn()) {
            // The phone's own rotation lock turns it upright.
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            unlockWhen = UNLOCK_NONE
        } else {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            unlockWhen = UNLOCK_PORTRAIT
        }
        applyLayout(on)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!isInPip()) applyLayout(wantFullscreen(newConfig))
    }

    private fun applyLayout(full: Boolean) {
        fullscreen = full
        if (!full && Build.VERSION.SDK_INT >= 30) setTranslucent(true)     // for swiping down
        val insets = WindowCompat.getInsetsController(window, window.decorView)
        if (full) {
            insets.hide(WindowInsetsCompat.Type.systemBars())
            insets.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        } else {
            insets.show(WindowInsetsCompat.Type.systemBars())
        }
        b.scroll.visibility = if (full) View.GONE else View.VISIBLE

        // Tablet: up-next list in its own column on the right, like YouTube.
        val side = isTablet && !full
        placeRelated(side)
        b.sidePanel.visibility = if (side) View.VISIBLE else View.GONE
        val screenW = resources.displayMetrics.widthPixels
        val mainW = if (side) (screenW / 1.56f).toInt() else screenW
        b.playerBox.layoutParams = b.playerBox.layoutParams.apply {
            height = if (full) ViewGroup.LayoutParams.MATCH_PARENT else mainW * 9 / 16
        }
        ViewCompat.requestApplyInsets(b.root)
    }

    /** Moves the up-next list between the page (phone) and the side column (tablet). */
    private fun placeRelated(side: Boolean) {
        val r = b.related
        val target: ViewGroup = if (side) b.sidePanel else b.relatedHolder
        if (r.parent === target) return
        (r.parent as? ViewGroup)?.removeView(r)
        val dp = resources.displayMetrics.density
        if (side) {
            r.isNestedScrollingEnabled = true
            r.setPadding((4 * dp).toInt(), (8 * dp).toInt(), (8 * dp).toInt(), (16 * dp).toInt())
            r.clipToPadding = false
            target.addView(r, android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        } else {
            r.isNestedScrollingEnabled = false
            r.setPadding(0, 0, 0, (16 * dp).toInt())
            target.addView(r, android.widget.LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
    }

    // ---------------------------------------------------------------- swipe down to minimize

    /** Follows the finger while the video is dragged down. */
    private fun dragTo(dy: Float) {
        val h = b.root.height.coerceAtLeast(1)
        val p = (dy / h).coerceIn(0f, 1f)
        val scale = 1f - 0.45f * p
        b.root.pivotX = b.root.width.toFloat()
        b.root.pivotY = b.root.height.toFloat()
        b.root.translationY = dy.coerceAtLeast(0f) * 0.6f
        b.root.scaleX = scale
        b.root.scaleY = scale
        b.root.alpha = 1f - 0.6f * p
    }

    private fun snapBack() {
        b.root.animate().translationY(0f).scaleX(1f).scaleY(1f).alpha(1f)
            .setDuration(180).start()
    }

    /** Shrink away to the mini player at the bottom of the main screen; playback continues. */
    private fun minimize() {
        if (minimizing) return
        minimizing = true
        if (isTaskRoot) {
            // Opened from the notification: bring up the main screen with its mini player.
            startActivity(Intent(this, MainActivity::class.java))
        }
        b.root.pivotX = b.root.width.toFloat()
        b.root.pivotY = b.root.height.toFloat()
        b.root.animate()
            .translationY(b.root.height * 0.35f).scaleX(0.4f).scaleY(0.4f).alpha(0f)
            .setDuration(200)
            .withEndAction {
                finish()
                @Suppress("DEPRECATION") overridePendingTransition(0, 0)
            }
            .start()
    }

    private fun isInPip() = Build.VERSION.SDK_INT >= 24 && isInPictureInPictureMode

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        val c = controller ?: return
        val hasVideo = (PlaybackService.instance?.currentHeight ?: 0) > 0
        if (Prefs.pip && c.isPlaying && hasVideo && Build.VERSION.SDK_INT >= 26) {
            runCatching {
                enterPictureInPictureMode(
                    PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9)).build()
                )
            }
        }
    }

    override fun onPictureInPictureModeChanged(inPip: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(inPip, newConfig)
        b.playerView.useController = !inPip && !locked
        if (inPip) {
            b.scroll.visibility = View.GONE
            b.playerBox.layoutParams = b.playerBox.layoutParams.apply {
                height = ViewGroup.LayoutParams.MATCH_PARENT
            }
            ViewCompat.requestApplyInsets(b.root)
        } else {
            applyLayout(wantFullscreen(newConfig))
        }
    }

    companion object {
        private const val EXTRA_ID = "id"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_CHANNEL = "channel"
        private const val EXTRA_THUMB = "thumb"
        private const val EXTRA_DOWNLOAD = "download"
        private const val EXTRA_PLAYLIST = "playlist"
        private const val EXTRA_MY_PLAYLIST = "my_playlist"
        private const val EXTRA_START = "start"

        /** Plays one of the user's own playlists, from song number [start]. */
        fun openMyPlaylist(context: Context, id: String, start: Int) {
            context.startActivity(
                Intent(context, WatchActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    .putExtra(EXTRA_MY_PLAYLIST, id).putExtra(EXTRA_START, start)
            )
        }
        private const val UNLOCK_NONE = 0
        private const val UNLOCK_PORTRAIT = 1
        private const val UNLOCK_LANDSCAPE = 2

        fun open(context: Context, v: VideoItem) {
            if (v.playlistUrl != null) {
                context.startActivity(
                    Intent(context, WatchActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                        .putExtra(EXTRA_PLAYLIST, v.playlistUrl)
                )
                return
            }
            context.startActivity(
                Intent(context, WatchActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    .putExtra(EXTRA_ID, v.id)
                    .putExtra(EXTRA_TITLE, v.title)
                    .putExtra(EXTRA_CHANNEL, v.channel)
                    .putExtra(EXTRA_THUMB, v.thumbnail)
            )
        }

        fun openDownload(context: Context, e: DownloadEntry) {
            context.startActivity(
                Intent(context, WatchActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    .putExtra(EXTRA_DOWNLOAD, e.id)
            )
        }
    }
}
