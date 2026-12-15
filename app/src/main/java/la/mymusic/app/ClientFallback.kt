package la.mymusic.app

import android.util.Log
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.schabi.newpipe.extractor.Image
import org.schabi.newpipe.extractor.InfoItem
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.services.youtube.ItagItem
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.Description
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType
import org.schabi.newpipe.extractor.stream.VideoStream

/**
 * Second way to load a video when NewPipeExtractor gets "UNPLAYABLE" (YouTube refuses its
 * client for e.g. every "made for kids" video). Asks YouTube again as its YouTube Studio
 * iOS app, which still answers for those videos with direct stream links.
 *
 * The stream links only work with the same User-Agent: see [userAgentFor].
 */
object ClientFallback {
    private const val TAG = "ClientFallback"

    private class Client(
        val name: String, val number: String, val version: String,
        val userAgent: String, val extra: Map<String, Any>,
    )

    // YouTube Studio for iOS (as in yt-dlp and TeamNewPipe/NewPipeExtractor#1600): its links
    // stream whole videos. The plain iOS/Android apps' links stop after ~1 MB (HTTP 403).
    private val clients = listOf(
        Client(
            "IOS_PRODUCER", "92", "0.147.945",
            "com.google.ios.youtubeproducer/0.147.945 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
            mapOf(
                "deviceMake" to "Apple", "deviceModel" to "iPhone16,2",
                "osName" to "iPhone", "osVersion" to "18.3.2.22D82", "platform" to "MOBILE",
            ),
        ),
    )

    /** User-Agent that a stream link from this fallback needs, or null for other links. */
    fun userAgentFor(url: String): String? {
        val c = Regex("[?&]c=([A-Z_]+)").find(url)?.groupValues?.get(1) ?: return null
        return clients.firstOrNull { it.name == c }?.userAgent
    }

    /** Blocking. Null if no client could load it either. */
    fun streamInfo(id: String): StreamInfo? {
        for (c in clients) {
            val info = runCatching { load(c, id) }
                .onFailure { Log.w(TAG, "${c.name} failed for $id: $it") }
                .getOrNull()
            if (info != null) return info
        }
        return null
    }

    private fun load(c: Client, id: String): StreamInfo? {
        val client = JSONObject()
            .put("clientName", c.name).put("clientVersion", c.version)
            .put("hl", "lo").put("gl", "LA")
        c.extra.forEach { (k, v) -> client.put(k, v) }
        val body = JSONObject()
            .put("context", JSONObject().put("client", client))
            .put("videoId", id)
            .put("contentCheckOk", true).put("racyCheckOk", true)

        val request = Request.Builder()
            .url("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .header("User-Agent", c.userAgent)
            .header("X-YouTube-Client-Name", c.number)
            .header("X-YouTube-Client-Version", c.version)
            .header("X-Goog-Api-Format-Version", "2")
            .build()
        val json = OkHttpDownloader.instance.client.newCall(request).execute().use { r ->
            if (!r.isSuccessful) return null
            JSONObject(r.body?.string() ?: return null)
        }
        if (json.optJSONObject("playabilityStatus")?.optString("status") != "OK") return null
        val streaming = json.optJSONObject("streamingData") ?: return null
        val details = json.optJSONObject("videoDetails") ?: JSONObject()

        val url = "https://www.youtube.com/watch?v=$id"
        val isLive = details.optBoolean("isLive")
        val info = StreamInfo(
            ServiceList.YouTube.serviceId, url, url,
            if (isLive) StreamType.LIVE_STREAM else StreamType.VIDEO_STREAM,
            id, details.optString("title", id), 0,
        )
        info.uploaderName = details.optString("author")
        details.optString("channelId").takeIf { it.isNotEmpty() }?.let {
            info.uploaderUrl = "https://www.youtube.com/channel/$it"
        }
        info.duration = details.optString("lengthSeconds").toLongOrNull() ?: 0
        info.viewCount = details.optString("viewCount").toLongOrNull() ?: -1
        info.description = Description(details.optString("shortDescription"), Description.Type.PLAIN_TEXT)
        info.thumbnails = listOf(
            Image("https://i.ytimg.com/vi/$id/hqdefault.jpg", 360, 480, Image.ResolutionLevel.MEDIUM),
        )
        streaming.optString("hlsManifestUrl").takeIf { it.isNotEmpty() }?.let { info.hlsUrl = it }

        val audio = mutableListOf<AudioStream>()
        val videoOnly = mutableListOf<VideoStream>()
        val muxed = mutableListOf<VideoStream>()
        val formats = (streaming.optJSONArray("adaptiveFormats")?.let { a -> (0 until a.length()).map { a.getJSONObject(it) } } ?: emptyList()) +
            (streaming.optJSONArray("formats")?.let { a -> (0 until a.length()).map { a.getJSONObject(it) } }?.map { it.put("_muxed", true) } ?: emptyList())
        for (f in formats) {
            val link = f.optString("url").takeIf { it.isNotEmpty() } ?: continue
            val mime = f.optString("mimeType")
            val itag = f.optInt("itag")
            val codec = Regex("codecs=\"([^\"]+)\"").find(mime)?.groupValues?.get(1)
            val item = runCatching { ItagItem.getItag(itag) }.getOrNull() ?: continue
            item.setCodec(codec)
            item.setBitrate(f.optInt("bitrate"))
            f.optString("contentLength").toLongOrNull()?.let { item.setContentLength(it) }
            when {
                mime.startsWith("audio/mp4") -> {
                    audio += AudioStream.Builder()
                        .setId(itag.toString())
                        .setContent(link, true)
                        .setMediaFormat(MediaFormat.M4A)
                        .setDeliveryMethod(DeliveryMethod.PROGRESSIVE_HTTP)
                        .setAverageBitrate(f.optInt("averageBitrate", f.optInt("bitrate")) / 1000)
                        .setItagItem(item)
                        .build()
                }
                mime.startsWith("video/mp4") -> {
                    item.setHeight(f.optInt("height"))
                    item.setWidth(f.optInt("width"))
                    item.setFps(f.optInt("fps", 30))
                    val isMuxed = f.optBoolean("_muxed")
                    val s = VideoStream.Builder()
                        .setId(itag.toString())
                        .setContent(link, true)
                        .setMediaFormat(MediaFormat.MPEG_4)
                        .setDeliveryMethod(DeliveryMethod.PROGRESSIVE_HTTP)
                        .setIsVideoOnly(!isMuxed)
                        .setResolution(f.optString("qualityLabel", "${f.optInt("height")}p"))
                        .setItagItem(item)
                        .build()
                    if (isMuxed) muxed += s else videoOnly += s
                }
            }
        }
        if (audio.isEmpty() && muxed.isEmpty() && info.hlsUrl.isNullOrEmpty()) return null
        info.audioStreams = audio
        info.videoOnlyStreams = videoOnly
        info.videoStreams = muxed
        info.relatedItems = related(id, info.uploaderName)
        Log.i(TAG, "Loaded $id with ${c.name}: ${audio.size} audio, ${videoOnly.size} video")
        return info
    }

    /** These answers carry no "up next" list: use other videos from the same channel. */
    private fun related(id: String, channel: String?): List<InfoItem> {
        if (channel.isNullOrBlank()) return emptyList()
        return runCatching {
            val yt = ServiceList.YouTube
            val handler = yt.searchQHFactory.fromQuery(
                channel, listOf(YoutubeSearchQueryHandlerFactory.VIDEOS), "",
            )
            SearchInfo.getInfo(yt, handler).relatedItems
                .filter { it is StreamInfoItem && !it.url.contains(id) }
        }.getOrDefault(emptyList())
    }
}
