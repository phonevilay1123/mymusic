package la.mymusic.app

import android.content.Context
import android.os.Handler
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.source.CompositeMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaPeriod
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.Allocator
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import java.io.IOException
import java.util.concurrent.Executors

/**
 * Turns a queue item into something ExoPlayer can play:
 *  - "yt:<id>"  a YouTube video, "yta:<id>" its sound only. The stream links are looked up
 *    when the player gets to the item (see [LazySource]), so a whole mix can be queued at
 *    once and links never get old while waiting in the queue.
 *  - local files (downloads) are played directly.
 */
@UnstableApi
class YtMediaSourceFactory(context: Context) : MediaSource.Factory {

    // A phone's connection drops now and then: keep trying before giving up.
    // A refused link (403) never recovers though: fail at once, so a new link is fetched.
    private val patient = object : DefaultLoadErrorHandlingPolicy(6) {
        override fun getRetryDelayMsFor(info: LoadErrorHandlingPolicy.LoadErrorInfo): Long =
            if (info.exception is HttpDataSource.InvalidResponseCodeException) C.TIME_UNSET
            else super.getRetryDelayMsFor(info)
    }

    private val default = DefaultMediaSourceFactory(
        DefaultDataSource.Factory(
            context,
            DefaultHttpDataSource.Factory().setUserAgent(OkHttpDownloader.USER_AGENT)
        )
    )

    private val youtube = ProgressiveMediaSource.Factory(YoutubeDataSource.Factory())
        .setLoadErrorHandlingPolicy(patient)

    override fun createMediaSource(mediaItem: MediaItem): MediaSource {
        val uri = mediaItem.localConfiguration?.uri
        if (uri?.scheme != SCHEME && uri?.scheme != SCHEME_AUDIO) return default.createMediaSource(mediaItem)
        return LazySource(mediaItem) {
            val info = YtRepository.playInfo(uri.schemeSpecificPart)
            build(mediaItem, YtRepository.pickStreams(info, Prefs.quality, uri.scheme == SCHEME_AUDIO))
        }
    }

    private fun build(item: MediaItem, streams: PlayableStreams): MediaSource {
        // Each part keeps the original item (id, title...) and only swaps the URL.
        fun with(url: String) = item.buildUpon().setUri(url).setTag(streams)
        if (streams.hlsUrl != null) {
            return default.createMediaSource(
                with(streams.hlsUrl).setMimeType(MimeTypes.APPLICATION_M3U8).build()
            )
        }
        val parts = listOfNotNull(streams.videoUrl, streams.audioUrl)
            .map { youtube.createMediaSource(with(it).build()) }
        return if (parts.size == 1) parts[0] else MergingMediaSource(true, true, *parts.toTypedArray())
    }

    override fun setDrmSessionManagerProvider(provider: DrmSessionManagerProvider): MediaSource.Factory {
        default.setDrmSessionManagerProvider(provider)
        youtube.setDrmSessionManagerProvider(provider)
        return this
    }

    override fun setLoadErrorHandlingPolicy(policy: LoadErrorHandlingPolicy): MediaSource.Factory {
        default.setLoadErrorHandlingPolicy(policy)
        youtube.setLoadErrorHandlingPolicy(policy)
        return this
    }

    override fun getSupportedTypes(): IntArray = default.supportedTypes

    companion object {
        const val SCHEME = "yt"
        const val SCHEME_AUDIO = "yta"
    }
}

/** Runs [resolve] on a background thread once the player needs this item, then plays the result. */
@UnstableApi
private class LazySource(
    private val item: MediaItem,
    private val resolve: () -> MediaSource,
) : CompositeMediaSource<Int>() {

    private var inner: MediaSource? = null
    @Volatile private var error: IOException? = null
    private var generation = 0      // player thread only; ignores answers that arrive too late

    override fun getMediaItem(): MediaItem = item

    override fun prepareSourceInternal(mediaTransferListener: TransferListener?) {
        super.prepareSourceInternal(mediaTransferListener)
        error = null
        val gen = ++generation
        val handler: Handler = Util.createHandlerForCurrentLooper()
        io.execute {
            val result = runCatching(resolve)
            handler.post {
                if (gen != generation) return@post
                result.onSuccess { inner = it; prepareChildSource(0, it) }
                    .onFailure { error = it as? IOException ?: IOException(it.message, it) }
            }
        }
    }

    override fun maybeThrowSourceInfoRefreshError() {
        error?.let { throw it }
        super.maybeThrowSourceInfoRefreshError()
    }

    override fun onChildSourceInfoRefreshed(id: Int, source: MediaSource, timeline: Timeline) =
        refreshSourceInfo(timeline)

    override fun createPeriod(id: MediaSource.MediaPeriodId, allocator: Allocator, startPositionUs: Long): MediaPeriod =
        checkNotNull(inner).createPeriod(id, allocator, startPositionUs)

    override fun releasePeriod(mediaPeriod: MediaPeriod) {
        inner?.releasePeriod(mediaPeriod)
    }

    override fun releaseSourceInternal() {
        generation++
        super.releaseSourceInternal()
        inner = null
        error = null
    }

    private companion object {
        val io = Executors.newCachedThreadPool()
    }
}
