package la.mymusic.app

import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONObject
import org.schabi.newpipe.extractor.NewPipe
import java.util.concurrent.ConcurrentHashMap

/**
 * Finds AI-made videos by YouTube's own "Made with AI" label.
 *
 * Many AI songs never say "AI" in the title, but their uploader ticked YouTube's
 * "altered or synthetic content" box, and the watch page then shows "How this was made:
 * Made with AI". That label is only on the video's own page, not in lists, so this
 * looks up one video per channel in the background, remembers channels that post AI
 * videos, and removes them from every list on screen. A channel that looked fine is
 * checked again after two weeks.
 *
 * Playing always comes first: checks go one at a time, wait while a video is loading, and
 * stop for a while when YouTube refuses them (too many requests also break playback).
 */
object AiScanner {

    private const val OK_TTL_MS = 14L * 24 * 60 * 60 * 1000
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val gate = Semaphore(1)
    @Volatile private var pausedUntil = 0L
    private var failures = 0
    private val main = Handler(Looper.getMainLooper())

    private val inFlight = ConcurrentHashMap.newKeySet<String>()
    private val listeners = mutableSetOf<(String, String) -> Unit>()

    // channel url -> name, for channels found to post AI videos
    private val aiChannels: MutableMap<String, String> by lazy {
        ConcurrentHashMap(Prefs.aiChannels.toMap())
    }

    // channel url -> time it was checked and looked fine
    private val okChannels: MutableMap<String, Long> by lazy {
        ConcurrentHashMap(Prefs.okChannels)
    }

    val aiChannelCount get() = aiChannels.size

    fun isAiChannel(url: String?, name: String?): Boolean =
        (!url.isNullOrEmpty() && aiChannels.containsKey(url)) ||
            (url.isNullOrEmpty() && !name.isNullOrEmpty() && aiChannels.containsValue(name))

    /** Called on the main thread with (channelUrl, channelName) when a channel is hidden. */
    fun addListener(l: (String, String) -> Unit) = synchronized(listeners) { listeners += l }
    fun removeListener(l: (String, String) -> Unit) = synchronized(listeners) { listeners -= l }

    /** Marks a channel as AI by hand (long-press "hide") or after a label was found. */
    fun markAi(url: String?, name: String) {
        val key = url?.takeIf { it.isNotEmpty() } ?: "name:$name"
        if (aiChannels.put(key, name) == null) {
            okChannels.remove(key)
            save()
        }
        notifyHidden(url.orEmpty(), name)
    }

    fun notifyHidden(url: String, name: String) {
        main.post {
            val copy = synchronized(listeners) { listeners.toList() }
            copy.forEach { it(url, name) }
        }
    }

    fun clear() {
        aiChannels.clear()
        okChannels.clear()
        save()
    }

    fun isChecked(url: String?) = !url.isNullOrEmpty() &&
        (aiChannels.containsKey(url) || okChannels.containsKey(url))

    /** Checks, in the background, the channels of [items] that were not checked lately. */
    fun scan(items: List<VideoItem>) {
        if (!Prefs.hideAi) return
        val now = System.currentTimeMillis()
        if (now < pausedUntil) return
        items.distinctBy { it.channelUrl ?: it.channel }.forEach { v ->
            val url = v.channelUrl?.takeIf { it.isNotEmpty() } ?: return@forEach
            if (aiChannels.containsKey(url)) return@forEach
            val ok = okChannels[url]
            if (ok != null && now - ok < OK_TTL_MS) return@forEach
            if (!inFlight.add(url)) return@forEach
            scope.launch {
                try {
                    gate.withPermit {
                        delay(500)
                        while (PlaybackService.loading) delay(500)
                        if (System.currentTimeMillis() < pausedUntil) return@withPermit
                        val ai = madeWithAi(v.id)
                        when (ai) {
                            true -> markAi(url, v.channel)
                            false -> { okChannels[url] = System.currentTimeMillis(); save() }
                            null -> Unit // network error: try again next time
                        }
                        failures = if (ai == null) failures + 1 else 0
                        if (failures >= 3) {
                            failures = 0
                            pausedUntil = System.currentTimeMillis() + 15 * 60_000
                        }
                    }
                } finally {
                    inFlight.remove(url)
                }
            }
        }
    }

    /** Blocking. True when YouTube labels the video "Made with AI"; null when it could not tell. */
    fun madeWithAi(videoId: String): Boolean? = runCatching {
        // The page's data without the page itself: about a quarter of the size.
        val body = JSONObject()
            .put("context", JSONObject().put("client", JSONObject()
                .put("clientName", "WEB").put("clientVersion", "2.20251210.01.00")
                .put("hl", "en").put("gl", "US")))
            .put("videoId", videoId)
        val r = NewPipe.getDownloader().post(
            "https://www.youtube.com/youtubei/v1/next?prettyPrint=false",
            mapOf("Content-Type" to listOf("application/json")),
            body.toString().toByteArray(),
        )
        val page = r.responseBody()
        if (r.responseCode() != 200 || !page.contains("\"contents\"")) return@runCatching null
        labelled(page)
    }.getOrNull()

    // The page comes in the phone's language, so look for the help link that only the
    // "altered or synthetic content" label has, and also for the English wording.
    private val labelText = Regex(
        "answer/15447836|made with ai|altered or (fully )?(generated|synthetic)|synthetic content",
        RegexOption.IGNORE_CASE,
    )

    /** Looks inside the "How this was made" section (it can also say "Captured with a camera"). */
    fun labelled(page: String): Boolean {
        var i = page.indexOf("\"howThisWasMadeSectionViewModel\":{")
        while (i >= 0) {
            val section = page.substring(i, minOf(page.length, i + 2000))
            if (labelText.containsMatchIn(section)) return true
            i = page.indexOf("\"howThisWasMadeSectionViewModel\":{", i + 1)
        }
        return false
    }

    private fun save() {
        Prefs.aiChannels = aiChannels.toList()
        Prefs.okChannels = okChannels.toMap()
    }
}
