package la.mymusic.app

import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.schabi.newpipe.extractor.NewPipe
import java.util.concurrent.ConcurrentHashMap

/**
 * Finds AI-made videos by YouTube's own "Made with AI" label.
 *
 * Many AI songs never say "AI" in the title, but their uploader ticked YouTube's
 * "altered or synthetic content" box, and the watch page then shows "How this was made:
 * Made with AI". That label is only on the video's own page, not in lists, so this
 * opens one video page per channel in the background, remembers channels that post AI
 * videos, and removes them from every list on screen. A channel that looked fine is
 * checked again after a few days.
 */
object AiScanner {

    private const val OK_TTL_MS = 3L * 24 * 60 * 60 * 1000
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val gate = Semaphore(3)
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

    /** Checks, in the background, the channels of [items] that were not checked lately. */
    fun scan(items: List<VideoItem>) {
        if (!Prefs.hideAi) return
        val now = System.currentTimeMillis()
        items.distinctBy { it.channelUrl ?: it.channel }.forEach { v ->
            val url = v.channelUrl?.takeIf { it.isNotEmpty() } ?: return@forEach
            if (aiChannels.containsKey(url)) return@forEach
            val ok = okChannels[url]
            if (ok != null && now - ok < OK_TTL_MS) return@forEach
            if (!inFlight.add(url)) return@forEach
            scope.launch {
                try {
                    gate.withPermit {
                        when (madeWithAi(v.id)) {
                            true -> markAi(url, v.channel)
                            false -> { okChannels[url] = System.currentTimeMillis(); save() }
                            null -> Unit // network error: try again next time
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
        val page = NewPipe.getDownloader().get(
            "https://www.youtube.com/watch?v=$videoId&hl=en&gl=US&bpctr=9999999999&has_verified=1",
            mapOf("Accept-Language" to listOf("en-US,en;q=0.9")),
        ).responseBody()
        if (!page.contains("ytInitialData")) return@runCatching null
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
