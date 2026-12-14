package la.mymusic.app

import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Owns the player. Keeps playing with the screen off or the app closed, shows the
 * media notification, and handles autoplay of the next related video.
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

    private val played = LinkedHashSet<String>()
    private var autoplayJob: Job? = null
    private var retriedId: String? = null

    override fun onCreate() {
        super.onCreate()
        player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(YtMediaSourceFactory(this))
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
        scope.cancel()
        AudioEffects.release()
        session?.release()
        player.release()
        session = null
        super.onDestroy()
    }

    // ---------------------------------------------------------------- queue items

    /** Items arrive with only an id (or a voice search); look up their streams here. */
    private val callback = object : MediaLibrarySession.Callback {
        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> {
            audioOnlyQueue = isCar(controller)
            val future = SettableFuture.create<MutableList<MediaItem>>()
            scope.launch {
                val items = mediaItems.mapNotNull { item ->
                    val query = item.requestMetadata.searchQuery
                    if (item.mediaId.isEmpty() && !query.isNullOrBlank()) {
                        // "Play <song> on My Music"
                        val first = withContext(Dispatchers.IO) {
                            runCatching { YtRepository.search(query, music = true).first.items }
                                .getOrDefault(emptyList()).firstOrNull { !it.isLive }
                        } ?: return@mapNotNull null
                        resolveItem(Media.online(first))
                    } else {
                        resolveItem(item)
                    }
                }
                future.set(items.toMutableList())
            }
            return future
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

    private suspend fun resolveItem(item: MediaItem): MediaItem = withContext(Dispatchers.IO) {
        val id = item.mediaId
        if (id.startsWith(DOWNLOAD_PREFIX)) {
            val entry = DownloadStore.get(id.removePrefix(DOWNLOAD_PREFIX))
                ?: return@withContext item
            return@withContext item.buildUpon()
                .setUri(Uri.fromFile(File(entry.path)))
                .setMediaMetadata(metadata(entry.title, entry.channel, entry.thumbnail))
                .build()
        }
        try {
            val info = YtRepository.streamInfo(id)
            val streams = YtRepository.pickStreams(info, Prefs.quality, audioOnly = audioOnlyQueue)
            item.buildUpon()
                .setUri("${YtMediaSourceFactory.SCHEME}:$id")
                .setTag(streams)
                .setMediaMetadata(
                    metadata(info.name, info.uploaderName, YtRepository.thumbnailOf(info))
                )
                .build()
        } catch (e: Exception) {
            // Let the player try again by itself (and report the error if it still fails).
            item.buildUpon().setUri("${YtMediaSourceFactory.SCHEME}:$id").build()
        }
    }

    private fun metadata(title: String?, artist: String?, art: String?) =
        MediaMetadata.Builder()
            .setTitle(title)
            .setArtist(artist)
            .setArtworkUri(art?.let(Uri::parse))
            .setExtras(Bundle())
            .build()

    // ---------------------------------------------------------------- player events

    private val listener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            mediaItem?.mediaId?.let { played += it }
            if (mediaItem?.mediaId != retriedId) retriedId = null
            queueNextIfNeeded()
        }

        override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
            queueNextIfNeeded()
        }

        override fun onPlayerError(error: PlaybackException) {
            // Most errors here are expired links (HTTP 403): fetch fresh ones and retry once.
            val item = player.currentMediaItem ?: return
            if (item.mediaId.startsWith(DOWNLOAD_PREFIX) || retriedId == item.mediaId) return
            retriedId = item.mediaId
            YtRepository.invalidate(item.mediaId)
            reloadCurrent()
        }
    }

    /** YouTube-style autoplay: when the last item starts, add the next related video. */
    private fun queueNextIfNeeded() {
        if (!Prefs.autoplay || player.mediaItemCount == 0) return
        if (player.currentMediaItemIndex != player.mediaItemCount - 1) return
        val current = player.currentMediaItem?.mediaId ?: return
        if (current.startsWith(DOWNLOAD_PREFIX) || autoplayJob?.isActive == true) return

        autoplayJob = scope.launch {
            val nextId = withContext(Dispatchers.IO) {
                runCatching { YtRepository.nextRelatedId(current, played) }.getOrNull()
            } ?: return@launch
            val item = resolveItem(MediaItem.Builder().setMediaId(nextId).build())
            // Still the last item and still the same video?
            if (player.currentMediaItem?.mediaId == current &&
                player.currentMediaItemIndex == player.mediaItemCount - 1
            ) {
                player.addMediaItem(item)
            }
        }
    }

    /** Fetch fresh streams for the current video (new quality, or expired links). */
    fun reloadCurrent() {
        val index = player.currentMediaItemIndex
        val item = player.currentMediaItem ?: return
        val position = player.currentPosition
        val wasPlaying = player.playWhenReady
        scope.launch {
            val fresh = resolveItem(MediaItem.Builder().setMediaId(item.mediaId).build())
            if (player.currentMediaItem?.mediaId != item.mediaId) return@launch
            player.addMediaItem(index + 1, fresh)
            player.seekTo(index + 1, position)
            player.removeMediaItem(index)
            player.playWhenReady = wasPlaying
            player.prepare()
        }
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

        /** The running service (same process as the UI), for quality changes. */
        @Volatile
        var instance: PlaybackService? = null
            private set
    }
}
