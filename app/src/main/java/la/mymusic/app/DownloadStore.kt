package la.mymusic.app

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class DownloadEntry(
    val id: String,
    val videoId: String,
    val title: String,
    val channel: String,
    val thumbnail: String?,
    val audioOnly: Boolean,
    val height: Int,
    val path: String,
    val status: Status,
    val progress: Int = 0,   // 0..100
    val sizeBytes: Long = 0,
    val error: String? = null,
) {
    enum class Status { QUEUED, RUNNING, DONE, FAILED }
}

/** The list of downloads, saved as JSON in the app's private storage. */
object DownloadStore {
    private lateinit var indexFile: File
    lateinit var dir: File
        private set

    private val _entries = MutableStateFlow<List<DownloadEntry>>(emptyList())
    val entries: StateFlow<List<DownloadEntry>> = _entries

    fun init(context: Context) {
        dir = File(context.getExternalFilesDir(null) ?: context.filesDir, "downloads").apply { mkdirs() }
        indexFile = File(context.filesDir, "downloads.json")
        _entries.value = load().map {
            // Anything unfinished when the app was killed cannot be resumed.
            if (it.status == DownloadEntry.Status.RUNNING || it.status == DownloadEntry.Status.QUEUED)
                it.copy(status = DownloadEntry.Status.FAILED, error = "Interrupted")
            else it
        }
        save()
    }

    fun get(id: String): DownloadEntry? = _entries.value.firstOrNull { it.id == id }

    fun create(
        videoId: String, title: String, channel: String, thumbnail: String?,
        audioOnly: Boolean, height: Int,
    ): DownloadEntry {
        val id = UUID.randomUUID().toString().take(8)
        val ext = if (audioOnly) "m4a" else "mp4"
        val entry = DownloadEntry(
            id, videoId, title, channel, thumbnail, audioOnly, height,
            File(dir, "$id.$ext").path, DownloadEntry.Status.QUEUED,
        )
        update { listOf(entry) + it }
        return entry
    }

    @Synchronized
    fun update(id: String, change: (DownloadEntry) -> DownloadEntry) =
        update { list -> list.map { if (it.id == id) change(it) else it } }

    @Synchronized
    fun remove(id: String) {
        get(id)?.let { File(it.path).delete() }
        update { list -> list.filterNot { it.id == id } }
    }

    @Synchronized
    private fun update(change: (List<DownloadEntry>) -> List<DownloadEntry>) {
        _entries.value = change(_entries.value)
        save()
    }

    private fun save() {
        val arr = JSONArray()
        _entries.value.forEach { e ->
            arr.put(JSONObject().apply {
                put("id", e.id); put("videoId", e.videoId); put("title", e.title)
                put("channel", e.channel); put("thumbnail", e.thumbnail ?: "")
                put("audioOnly", e.audioOnly); put("height", e.height); put("path", e.path)
                put("status", e.status.name); put("progress", e.progress)
                put("size", e.sizeBytes); put("error", e.error ?: "")
            })
        }
        runCatching { indexFile.writeText(arr.toString()) }
    }

    private fun load(): List<DownloadEntry> = runCatching {
        val arr = JSONArray(indexFile.readText())
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            DownloadEntry(
                id = o.getString("id"),
                videoId = o.getString("videoId"),
                title = o.getString("title"),
                channel = o.optString("channel"),
                thumbnail = o.optString("thumbnail").ifEmpty { null },
                audioOnly = o.optBoolean("audioOnly"),
                height = o.optInt("height"),
                path = o.getString("path"),
                status = runCatching { DownloadEntry.Status.valueOf(o.getString("status")) }
                    .getOrDefault(DownloadEntry.Status.FAILED),
                progress = o.optInt("progress"),
                sizeBytes = o.optLong("size"),
                error = o.optString("error").ifEmpty { null },
            )
        }
    }.getOrDefault(emptyList())
}
