package la.mymusic.app

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper

/**
 * Requests for YouTube `videoplayback` URLs, made the way YouTube's own players make them:
 * a byte range in the `range=` URL parameter and a tiny POST body. Plain unbounded GET
 * requests are throttled or refused (HTTP 403).
 */
object YtHttp {
    private val POST_BODY = byteArrayOf(0x78, 0)
    private const val YOUTUBE = "https://www.youtube.com"

    /** Gives up on a dead connection quickly, so the player can reconnect. */
    val client: OkHttpClient by lazy {
        OkHttpDownloader.instance.client.newBuilder()
            .connectTimeout(8, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
            .build()
    }

    fun rangeRequest(url: String, start: Long, endInclusive: Long, requestNumber: Int): Request {
        val builder = Request.Builder()
            .url("$url&range=$start-$endInclusive&rn=$requestNumber")
            .post(POST_BODY.toRequestBody())
            .header("Accept-Encoding", "identity")
        val fallbackAgent = ClientFallback.userAgentFor(url)
        if (fallbackAgent != null) {
            builder.header("User-Agent", fallbackAgent)
        } else if (YoutubeParsingHelper.isVisionOsStreamingUrl(url)) {
            builder.header("User-Agent", YoutubeParsingHelper.getVisionOsUserAgent(null))
        } else {
            builder.header("User-Agent", OkHttpDownloader.USER_AGENT)
        }
        if (YoutubeParsingHelper.isWebStreamingUrl(url)) {
            builder.header("Origin", YOUTUBE)
                .header("Referer", YOUTUBE)
                .header("Sec-Fetch-Dest", "empty")
                .header("Sec-Fetch-Mode", "cors")
                .header("Sec-Fetch-Site", "cross-site")
        }
        return builder.build()
    }
}
