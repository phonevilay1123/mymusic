package la.mymusic.app

import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaLibraryService.LibraryParams
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.Page
import java.io.File

/**
 * Owns the player. Keeps playing with the screen off or the app closed, shows the
 * media notification, and keeps the queue filled with YouTube's Mix or suggestions.
 *
 * It is also a media library, so Android Auto (and other car or watch screens) can
 * browse Lao songs, hits and downloads, search by voice, and play. In the car only the
 * sound is fetched: Android Auto does not show video from apps like this one.
 */
@UnstableApi
class PlaybackService : MediaLibraryService() {

    private lateinit var player: ExoPlayer
    private var session: MediaLibrarySession? = null

    /** True while the queue was started from a car: fetch sound only. */
    private var audioOnlyQueue = false
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onCreate() {
        super.onCreate()
        player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(YtMediaSourceFactory(this))
            .setLoadControl(
                // Start as soon as one second is ready (the default waits for 2.5).
                DefaultLoadControl.Builder().setBufferDurationsMs(50_000, 50_000, 1_000, 2_000).build()
            )
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build(),
                true,
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(10_000)
            .build()

        // A fixed audio session lets the equalizer stay attached across songs.
        val audioSession = Util.generateAudioSessionIdV21(this)
        player.setAudioSessionId(audioSession)
        AudioEffects.attach(audioSession)

        player.addListener(listener)
        applyAutoplay()
        AiScanner.addListener(onHidden)

        val openApp = PendingIntent.getActivity(
            this, 0,
            Intent(this, WatchActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        session = MediaLibrarySession.Builder(this, player, callback)
            .setSessionActivity(openApp)
            .build()
        instance = this
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (!player.playWhenReady || player.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        instance = null
        loading = false
        AiScanner.removeListener(onHidden)
        scope.cancel()
        AudioEffects.release()
        session?.release()
        player.release()
        session = null
        super.onDestroy()
    }

    // ---------------------------------------------------------------- queue items

    /** Items arrive with only an id (or a voice search). */
    private val callback = object : MediaLibrarySession.Callback {
        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> {
            audioOnlyQueue = isCar(controller)
            if (mediaItems.none { it.mediaId.isEmpty() }) {
                return Futures.immediateFuture(mediaItems.map(::withUri).toMutableList())
            }
            // "Play <song> on My Music"
            val future = SettableFuture.create<MutableList<MediaItem>>()
            scope.launch {
                val query = mediaItems.firstNotNullOfOrNull { it.requestMetadata.searchQuery }.orEmpty()
                val songs = withContext(Dispatchers.IO) {
                    runCatching { YtRepository.search(query, music = true).first.items }.getOrDefault(emptyList())
                }
                future.set(songs.filter { !it.isLive }.take(1).map { withUri(Media.online(it)) }.toMutableList())
            }
            return future
        }

        override fun onSetMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
            startIndex: Int,
            startPositionMs: Long,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            onNewQueue()
            return super.onSetMediaItems(mediaSession, controller, mediaItems, startIndex, startPositionMs)
        }

        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<MediaItem>> =
            Futures.immediateFuture(LibraryResult.ofItem(CarLibrary.root(), params))

        override fun onGetItem(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            mediaId: String,
        ): ListenableFuture<LibraryResult<MediaItem>> {
            val folder = CarLibrary.folder(this@PlaybackService, mediaId)
            return Futures.immediateFuture(
                if (folder != null) LibraryResult.ofItem(folder, null)
                else LibraryResult.ofError(LibraryResult.RESULT_ERROR_BAD_VALUE)
            )
        }

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            val future = SettableFuture.create<LibraryResult<ImmutableList<MediaItem>>>()
            scope.launch {
                val children = CarLibrary.children(this@PlaybackService, parentId)
                future.set(
                    if (children != null) LibraryResult.ofItemList(ImmutableList.copyOf(children), params)
                    else LibraryResult.ofError(LibraryResult.RESULT_ERROR_BAD_VALUE)
                )
            }
            return future
        }

        override fun onSearch(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<Void>> {
            scope.launch {
                val n = CarLibrary.search(query).size
                session.notifySearchResultChanged(browser, query, n, params)
            }
            return Futures.immediateFuture(LibraryResult.ofVoid())
        }

        override fun onGetSearchResult(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            val future = SettableFuture.create<LibraryResult<ImmutableList<MediaItem>>>()
            scope.launch {
                future.set(LibraryResult.ofItemList(ImmutableList.copyOf(CarLibrary.search(query)), params))
            }
            return future
        }
    }

    /** Android Auto, Android Automotive and their emulator ("desktop head unit"). */
    private fun isCar(controller: MediaSession.ControllerInfo): Boolean =
        controller.packageName in CAR_PACKAGES

    /** Gives an item (which arrives with only an id and title) its address for the player. */
    private fun withUri(item: MediaItem): MediaItem {
        val id = item.mediaId
        if (id.startsWith(DOWNLOAD_PREFIX)) {
            val entry = DownloadStore.get(id.removePrefix(DOWNLOAD_PREFIX)) ?: return item
            return item.buildUpon().setUri(Uri.fromFile(File(entry.path))).build()
        }
        val scheme = if (audioOnlyQueue) YtMediaSourceFactory.SCHEME_AUDIO else YtMediaSourceFactory.SCHEME
        return MediaItem.Builder().setMediaId(id).setMediaMetadata(item.mediaMetadata)
            .setUri("$scheme:$id").build()
    }

    // ---------------------------------------------------------------- the queue

    enum class QueueKind { MIX, PLAYLIST, RELATED }

    var queueKind = QueueKind.RELATED
        private set
    var queueTitle = ""
        private set
    private var queueUrl: String? = null        // to load more of a playlist or mix
    private var queuePage: Page? = null
    private var fillJob: Job? = null
    private var prefetchJob: Job? = null

    /** A new queue replaces the old one: forget everything about it. */
    private fun onNewQueue() {
        fillJob?.cancel()
        val list = startingList
        startingList = null
        queueKind = when { list == null -> QueueKind.RELATED; list.isMix -> QueueKind.MIX; else -> QueueKind.PLAYLIST }
        queueTitle = list?.title.orEmpty()
        queueUrl = list?.url
        queuePage = list?.next
        attempts = 0
        networkTries = 0
    }

    /** Adds the songs that come next, in YouTube's order, when the end of the queue is near. */
    private fun fillQueue() {
        val count = player.mediaItemCount
        if (count == 0 || fillJob?.isActive == true) return
        if (player.currentMediaItemIndex < count - 3) return
        val last = player.getMediaItemAt(count - 1).mediaId
        if (last.isEmpty() || last.startsWith(DOWNLOAD_PREFIX)) return
        fillJob = scope.launch {
            val have = (0 until player.mediaItemCount).mapTo(HashSet()) { player.getMediaItemAt(it).mediaId }
            var fresh = emptyList<VideoItem>()
            val url = queueUrl
            var page = queuePage
            while (url != null && page != null && fresh.isEmpty()) {
                val from = page
                val more = withContext(Dispatchers.IO) { runCatching { YtRepository.playlistMore(url, from) }.getOrNull() }
                fresh = more?.first.orEmpty().filter { it.id !in have }
                page = more?.second
                // A mix never ends: when it only repeats itself, start a new one below.
                if (queueKind == QueueKind.MIX && fresh.isEmpty()) page = null
            }
            queuePage = page
            if (fresh.isEmpty()) {
                val list = withContext(Dispatchers.IO) { runCatching { YtRepository.upNext(last) }.getOrNull() }
                fresh = list?.items.orEmpty().filter { it.id !in have }
                if (fresh.isEmpty()) return@launch
                if (have.size == 1) queueKind = if (list!!.isMix) QueueKind.MIX else QueueKind.RELATED
                if (have.size == 1 || queueKind != QueueKind.PLAYLIST) queueTitle = list!!.title
                queueUrl = list!!.url
                queuePage = list.next
            }
            player.addMediaItems(fresh.map { withUri(Media.online(it)) })
        }
    }

    /** Puts [v] right after the current song. Null: nothing is playing. False: it is playing now. */
    fun playNext(v: VideoItem): Boolean? {
        val current = player.currentMediaItem ?: return null
        if (current.mediaId == v.id) return false
        for (i in player.mediaItemCount - 1 downTo player.currentMediaItemIndex + 1) {
            if (player.getMediaItemAt(i).mediaId == v.id) player.removeMediaItem(i)
        }
        player.addMediaItem(player.currentMediaItemIndex + 1, withUri(Media.online(v)))
        prefetchNext()
        return true
    }

    /** Looks up the next song a little early, so "next" starts at once. */
    private fun prefetchNext() {
        prefetchJob?.cancel()
        prefetchJob = scope.launch {
            delay(4000)
            val next = player.nextMediaItemIndex
            if (next == C.INDEX_UNSET || !player.isPlaying) return@launch
            val id = player.getMediaItemAt(next).mediaId
            if (id.startsWith(DOWNLOAD_PREFIX)) return@launch
            withContext(Dispatchers.IO) { runCatching { YtRepository.playInfo(id) } }
        }
    }

    /** Takes songs of a channel that was just hidden (AI or blocked) out of what is coming. */
    private val onHidden: (String, String) -> Unit = { url, name ->
        for (i in player.mediaItemCount - 1 downTo player.currentMediaItemIndex + 1) {
            val v = YtRepository.known(player.getMediaItemAt(i).mediaId) ?: continue
            if ((url.isNotEmpty() && v.channelUrl == url) || (url.isEmpty() && v.channel == name)) {
                player.removeMediaItem(i)
            }
        }
    }

    fun applyAutoplay() {
        player.pauseAtEndOfMediaItems = !Prefs.autoplay
    }

    // ---------------------------------------------------------------- player events

    private var attempts = 0                    // fresh links tried for the current video
    private var networkTries = 0
    private var lastErrorPosition = 0L
    private var recoverJob: Job? = null

    /** True while an error is being fixed without bothering the user. */
    var recovering = false
        private set

    private val listener = object : Player.Listener {
        private var currentId: String? = null

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            if (mediaItem?.mediaId != currentId) {
                currentId = mediaItem?.mediaId
                attempts = 0
                networkTries = 0
                recovering = false
                recoverJob?.cancel()
            }
            fillQueue()
        }

        override fun onPlaybackStateChanged(state: Int) {
            loading = state == Player.STATE_BUFFERING
            if (state == Player.STATE_READY) {
                recovering = false
                networkTries = 0
                prefetchNext()
                fillQueue()
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            loading = false
            recovering = recover(error)
        }
    }

    /** Tries to carry on by itself. False when the video really cannot be played. */
    private fun recover(error: PlaybackException): Boolean {
        val item = player.currentMediaItem ?: return false
        val id = item.mediaId
        if (id.startsWith(DOWNLOAD_PREFIX)) return false
        if (player.currentPosition > lastErrorPosition + 60_000) attempts = 0
        lastErrorPosition = player.currentPosition
        recoverJob?.cancel()

        if (ErrorText.isNetwork(error)) {
            if (++networkTries > 10) return false
            val wait = minOf(1000L * networkTries * networkTries, 15_000L)
            recoverJob = scope.launch { delay(wait); player.prepare() }
            return true
        }
        // Mostly links that YouTube stopped accepting: get new ones, then ask another way.
        if (!ErrorText.isFinal(error) && attempts < 2) {
            YtRepository.invalidate(id)
            if (++attempts == 2) YtRepository.switchClient(id)
            reloadCurrent()
            return true
        }
        // Nothing helped: say why, then move on like YouTube does in a mix.
        if (Prefs.autoplay && player.hasNextMediaItem()) {
            recoverJob = scope.launch {
                delay(4000)
                player.seekToNextMediaItem()
                player.prepare()
            }
        }
        return false
    }

    /** Plays the current video with fresh streams (new quality, or refused links). */
    fun reloadCurrent() {
        val index = player.currentMediaItemIndex
        val item = player.currentMediaItem ?: return
        val position = player.currentPosition
        player.addMediaItem(index + 1, withUri(item))
        player.seekTo(index + 1, position)
        player.removeMediaItem(index)
        player.prepare()
    }

    /** Height of the video being shown, 0 for sound only. */
    val currentHeight: Int
        get() = (player.currentMediaItem?.localConfiguration?.tag as? PlayableStreams)?.height ?: 0

    companion object {
        const val DOWNLOAD_PREFIX = "dl:"

        private val CAR_PACKAGES = setOf(
            "com.google.android.projection.gearhead",          // Android Auto
            "com.google.android.carassistant",
            "com.android.car.media",                           // Android Automotive
            "com.google.android.apps.automotive.templates.host",
        )

        /** True while a video is loading: background work should wait. */
        @Volatile
        var loading = false
            private set

        /** Set just before a playlist is given to the player: its title and next page. */
        var startingList: SongList? = null

        /** The running service (same process as the UI), for quality changes. */
        @Volatile
        var instance: PlaybackService? = null
            private set
    }
}
