package la.mymusic.app

import android.content.Context
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy

/**
 * Turns a queue item into something ExoPlayer can play:
 *  - a [PlayableStreams] tag with separate picture + sound  -> both files played together
 *  - live videos                                             -> HLS
 *  - "yt:<id>" with no tag (fallback)                        -> sound only, looked up on demand
 *  - local files (downloads)                                 -> played directly
 */
@UnstableApi
class YtMediaSourceFactory(context: Context) : MediaSource.Factory {

    private val default = DefaultMediaSourceFactory(
        DefaultDataSource.Factory(
            context,
            DefaultHttpDataSource.Factory().setUserAgent(OkHttpDownloader.USER_AGENT)
        )
    )

    private val youtube = ProgressiveMediaSource.Factory(YoutubeDataSource.Factory())

    private val fallback = ProgressiveMediaSource.Factory(
        ResolvingDataSource.Factory(YoutubeDataSource.Factory()) { spec ->
            if (spec.uri.scheme == SCHEME) {
                val id = spec.uri.schemeSpecificPart
                val info = YtRepository.streamInfo(id)
                val url = YtRepository.bestAudio(info)?.content
                    ?: throw java.io.IOException("No audio for $id")
                spec.withUri(Uri.parse(url))
            } else {
                spec
            }
        }
    )

    override fun createMediaSource(mediaItem: MediaItem): MediaSource {
        val streams = mediaItem.localConfiguration?.tag as? PlayableStreams
        val uri = mediaItem.localConfiguration?.uri
        return when {
            streams == null && uri?.scheme == SCHEME -> fallback.createMediaSource(mediaItem)
            streams == null -> default.createMediaSource(mediaItem)
            streams.hlsUrl != null -> default.createMediaSource(
                mediaItem.buildUpon().setUri(streams.hlsUrl)
                    .setMimeType(MimeTypes.APPLICATION_M3U8).build()
            )
            else -> {
                // Each part keeps the original item (id, title...) and only swaps the URL.
                val parts = listOfNotNull(streams.videoUrl, streams.audioUrl).map { url ->
                    youtube.createMediaSource(mediaItem.buildUpon().setUri(url).build())
                }
                if (parts.size == 1) parts[0]
                else MergingMediaSource(true, true, *parts.toTypedArray())
            }
        }
    }

    override fun setDrmSessionManagerProvider(provider: DrmSessionManagerProvider): MediaSource.Factory {
        default.setDrmSessionManagerProvider(provider)
        youtube.setDrmSessionManagerProvider(provider)
        fallback.setDrmSessionManagerProvider(provider)
        return this
    }

    override fun setLoadErrorHandlingPolicy(policy: LoadErrorHandlingPolicy): MediaSource.Factory {
        default.setLoadErrorHandlingPolicy(policy)
        youtube.setLoadErrorHandlingPolicy(policy)
        fallback.setLoadErrorHandlingPolicy(policy)
        return this
    }

    override fun getSupportedTypes(): IntArray = default.supportedTypes

    companion object {
        const val SCHEME = "yt"
    }
}
