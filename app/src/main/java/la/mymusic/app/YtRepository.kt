package la.mymusic.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.InfoItem
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.kiosk.KioskInfo
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.linkhandler.SearchQueryHandler
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.AudioTrackType
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType
import org.schabi.newpipe.extractor.stream.VideoStream
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

data class VideoItem(
    val id: String,
    val title: String,
    val channel: String,
    val thumbnail: String?,
    val avatar: String?,
    val durationSec: Long,
    val views: Long,
    val uploaded: String?,
    val isLive: Boolean,
    val channelUrl: String? = null,
)

data class VideoDetails(
    val item: VideoItem,
    val looksAi: Boolean,
    val descriptionHtml: String,
    val likes: Long,
    val subscribers: Long,
    val related: List<VideoItem>,
    val heights: List<Int>,
)

/** What the player needs to play one video. Exactly one of the cases is used. */
data class PlayableStreams(
    val videoUrl: String?,   // video-only, or muxed if audioUrl == null
    val audioUrl: String?,
    val hlsUrl: String?,     // live streams
    val height: Int,
)

class Paged(val items: List<VideoItem>, val next: Page?)

/** A home-screen chip: either a YouTube trending list or a fixed search. */
data class HomeTab(val label: Int, val kiosk: String? = null, val query: String? = null)

object YtRepository {
    private val yt get() = ServiceList.YouTube

    // YouTube's own "trending music / movies / podcasts" lists come back empty or broken
    // at the moment, so those topics use searches instead.
    val homeTabs = listOf(
        HomeTab(R.string.tab_lao_music, query = "ເພງລາວ ໃໝ່"),
        HomeTab(R.string.kiosk_music, query = "ເພງໃໝ່ມາແຮງ"),
        HomeTab(R.string.kiosk_gaming, kiosk = "trending_gaming"),
        HomeTab(R.string.kiosk_live, kiosk = "live"),
        HomeTab(R.string.tab_comedy, query = "ຕະຫຼົກ ລາວ"),
        HomeTab(R.string.tab_news, query = "ຂ່າວ ລາວ ມື້ນີ້"),
        HomeTab(R.string.kiosk_movies, query = "ໜັງ ເຕັມເລື່ອງ"),
    )

    // ---------- lists ----------

    suspend fun kiosk(id: String): Pair<Paged, String> = withContext(Dispatchers.IO) {
        val extractor = yt.kioskList.getExtractorById(id, null)
        extractor.fetchPage()
        val info = KioskInfo.getInfo(extractor)
        Paged(info.relatedItems.mapNotNull(::toItem), info.nextPage) to info.url
    }

    suspend fun kioskMore(url: String, page: Page): Paged = withContext(Dispatchers.IO) {
        val p = KioskInfo.getMoreItems(yt, url, page)
        Paged(p.items.mapNotNull(::toItem), p.nextPage)
    }

    suspend fun search(query: String, music: Boolean): Pair<Paged, SearchQueryHandler> =
        withContext(Dispatchers.IO) {
            val filter = if (music) YoutubeSearchQueryHandlerFactory.MUSIC_SONGS
            else YoutubeSearchQueryHandlerFactory.VIDEOS
            val handler = yt.searchQHFactory.fromQuery(query, listOf(filter), "")
            val info = SearchInfo.getInfo(yt, handler)
            Paged(info.relatedItems.mapNotNull(::toItem), info.nextPage) to handler
        }

    /** Search results, plus the other query used when the original found little. */
    class SearchResult(val page: Paged, val handler: SearchQueryHandler, val nearQuery: String?)

    private class Raw(val items: List<VideoItem>, val next: Page?, val handler: SearchQueryHandler, val suggestion: String?)

    private fun searchRaw(query: String, music: Boolean): Raw {
        val filter = if (music) YoutubeSearchQueryHandlerFactory.MUSIC_SONGS
        else YoutubeSearchQueryHandlerFactory.VIDEOS
        val handler = yt.searchQHFactory.fromQuery(query, listOf(filter), "")
        val info = SearchInfo.getInfo(yt, handler)
        var items = info.relatedItems.mapNotNull(::toItem)
        var next = info.nextPage
        // The AI / blocked-channel filter can empty a whole page: look one page further.
        if (items.isEmpty() && next != null) {
            runCatching { SearchInfo.getMoreItems(yt, handler, next) }.getOrNull()?.let {
                items = it.items.mapNotNull(::toItem); next = it.nextPage
            }
        }
        val suggestion = runCatching { info.searchSuggestion }.getOrNull()?.takeIf { it.isNotBlank() }
        return Raw(items, next, handler, suggestion)
    }

    /**
     * Like [search], but when the query finds nothing (or almost nothing) it also shows
     * results for something close: YouTube's "did you mean", the other filter, typing
     * suggestions, then the query with its last words dropped.
     */
    suspend fun searchNear(query: String, music: Boolean): SearchResult = withContext(Dispatchers.IO) {
        val first = searchRaw(query, music)
        if (first.items.size >= 3) return@withContext SearchResult(Paged(first.items, first.next), first.handler, null)

        val tried = mutableSetOf(query.lowercase() to music)
        val alternatives = sequence {
            first.suggestion?.let { yield(it to music) }
            if (music) yield(query to false)
            runCatching { yt.suggestionExtractor.suggestionList(query) }.getOrDefault(emptyList())
                .take(3).forEach { yield(it to music) }
            val words = query.split(Regex("\\s+")).filter { it.isNotBlank() }
            for (n in words.size - 1 downTo 1) yield(words.take(n).joinToString(" ") to music)
            if (words.size > 1) yield(words.maxBy { it.length } to music)
        }
        var attempts = 0
        for ((q, m) in alternatives) {
            if (!tried.add(q.lowercase() to m)) continue
            if (++attempts > 6) break
            val r = runCatching { searchRaw(q, m) }.getOrNull() ?: continue
            val seen = first.items.mapTo(HashSet()) { it.id }
            val extra = r.items.filter { it.id !in seen }
            if (extra.isEmpty()) continue
            return@withContext if (first.items.isEmpty())
                SearchResult(Paged(extra, r.next), r.handler, q)
            else
                SearchResult(Paged(first.items + extra, r.next), r.handler, q)
        }
        SearchResult(Paged(first.items, first.next), first.handler, null)
    }

    suspend fun searchMore(handler: SearchQueryHandler, page: Page): Paged =
        withContext(Dispatchers.IO) {
            val p = SearchInfo.getMoreItems(yt, handler, page)
            Paged(p.items.mapNotNull(::toItem), p.nextPage)
        }

    suspend fun suggestions(query: String): List<String> = withContext(Dispatchers.IO) {
        runCatching { yt.suggestionExtractor.suggestionList(query) }.getOrDefault(emptyList())
    }

    private fun toItem(item: InfoItem): VideoItem? {
        if (item !is StreamInfoItem) return null
        val id = runCatching { yt.streamLHFactory.getId(item.url) }.getOrNull() ?: return null
        if (item.isShortFormContent) return null
        val description = runCatching { item.shortDescription }.getOrNull()
        if (ContentFilter.hides(item.name, item.uploaderName, item.uploaderUrl, description)) return null
        return VideoItem(
            id = id,
            title = item.name,
            channel = item.uploaderName.orEmpty(),
            thumbnail = item.thumbnails.maxByOrNull { it.height }?.url,
            avatar = item.uploaderAvatars.maxByOrNull { it.height }?.url,
            durationSec = item.duration,
            views = item.viewCount,
            uploaded = item.textualUploadDate,
            isLive = item.streamType == StreamType.LIVE_STREAM ||
                item.streamType == StreamType.AUDIO_LIVE_STREAM,
            channelUrl = item.uploaderUrl,
        )
    }

    // ---------- one video ----------

    private const val INFO_TTL_MS = 3L * 60 * 60 * 1000
    private val infoCache = ConcurrentHashMap<String, Pair<StreamInfo, Long>>()
    private val locks = ConcurrentHashMap<String, Any>()

    /** Blocking. Shared by the UI and the player so a video is only fetched once. */
    fun streamInfo(id: String): StreamInfo {
        synchronized(locks.getOrPut(id) { Any() }) {
            infoCache[id]?.let { (info, time) ->
                if (System.currentTimeMillis() - time < INFO_TTL_MS) return info
            }
            val info = try {
                StreamInfo.getInfo(yt, "https://www.youtube.com/watch?v=$id")
            } catch (e: Exception) {
                // e.g. "UNPLAYABLE" for every "made for kids" video: ask YouTube another way.
                ClientFallback.streamInfo(id)
                    ?: throw IOException(e.message ?: e.javaClass.simpleName, e)
            }
            infoCache[id] = info to System.currentTimeMillis()
            return info
        }
    }

    fun invalidate(id: String) {
        infoCache.remove(id)
    }

    suspend fun details(id: String): VideoDetails = withContext(Dispatchers.IO) {
        val info = streamInfo(id)
        VideoDetails(
            item = VideoItem(
                id = id,
                title = info.name,
                channel = info.uploaderName.orEmpty(),
                thumbnail = info.thumbnails.maxByOrNull { it.height }?.url,
                avatar = info.uploaderAvatars.maxByOrNull { it.height }?.url,
                durationSec = info.duration,
                views = info.viewCount,
                uploaded = runCatching {
                    info.uploadDate?.localDateTime?.format(java.time.format.DateTimeFormatter.ofPattern("d/M/yyyy"))
                }.getOrNull() ?: info.textualUploadDate,
                isLive = info.streamType == StreamType.LIVE_STREAM,
                channelUrl = info.uploaderUrl,
            ),
            looksAi = ContentFilter.looksAi(
                info.name, info.uploaderName, info.description.content(), info.tags.joinToString(" ")
            ),
            descriptionHtml = info.description.content(),
            likes = info.likeCount,
            subscribers = info.uploaderSubscriberCount,
            related = info.relatedItems.mapNotNull(::toItem),
            heights = videoCandidates(info).map { it.height }.distinct().sortedDescending(),
        )
    }

    fun thumbnailOf(info: StreamInfo): String? = info.thumbnails.maxByOrNull { it.height }?.url

    fun nextRelatedId(id: String, exclude: Set<String>): String? =
        streamInfo(id).relatedItems.mapNotNull(::toItem)
            .firstOrNull { !it.isLive && it.id !in exclude }?.id

    // ---------- stream selection ----------

    private fun usable(s: org.schabi.newpipe.extractor.stream.Stream) =
        s.isUrl && s.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP

    /** Original-language audio only, when YouTube also offers dubbed tracks. */
    private fun audioCandidates(info: StreamInfo): List<AudioStream> {
        val all = info.audioStreams.filter(::usable)
        val original = all.filter {
            it.audioTrackType == null || it.audioTrackType == AudioTrackType.ORIGINAL
        }
        return original.ifEmpty { all }
    }

    /** Video-only streams: H.264 MP4 first (plays and downloads everywhere), else VP9. */
    private fun videoCandidates(info: StreamInfo): List<VideoStream> {
        val all = info.videoOnlyStreams.filter(::usable)
        val avc = all.filter { it.format == MediaFormat.MPEG_4 && it.codec.orEmpty().startsWith("avc") }
        return avc.ifEmpty { all }
    }

    fun bestAudio(info: StreamInfo, m4aOnly: Boolean = false): AudioStream? {
        val c = audioCandidates(info)
        val pool = if (m4aOnly) c.filter { it.format == MediaFormat.M4A } else c
        return pool.maxByOrNull { it.averageBitrate }
    }

    fun videoFor(info: StreamInfo, maxHeight: Int): VideoStream? {
        val c = videoCandidates(info)
        return c.filter { it.height <= maxHeight }.maxWithOrNull(compareBy({ it.height }, { it.fps }))
            ?: c.minByOrNull { it.height }
    }

    fun pickStreams(info: StreamInfo, maxHeight: Int, audioOnly: Boolean): PlayableStreams {
        if (info.streamType == StreamType.LIVE_STREAM || info.streamType == StreamType.AUDIO_LIVE_STREAM) {
            val hls = info.hlsUrl
            if (!hls.isNullOrEmpty()) return PlayableStreams(null, null, hls, 0)
        }
        val audio = bestAudio(info)
        if (audioOnly && audio != null) return PlayableStreams(null, audio.content, null, 0)

        val video = videoFor(info, maxHeight)
        if (video != null && audio != null) {
            return PlayableStreams(video.content, audio.content, null, video.height)
        }
        // Old-style stream with picture and sound in one file (usually 360p).
        val muxed = info.videoStreams.filter(::usable).maxByOrNull { it.height }
        if (muxed != null) return PlayableStreams(muxed.content, null, null, muxed.height)
        if (audio != null) return PlayableStreams(null, audio.content, null, 0)
        throw IOException("No playable stream")
    }
}
