package la.mymusic.app

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** A playlist the user made. Songs play in the order they were added. */
data class MyPlaylist(val id: String, val name: String, val items: List<VideoItem>)

/** The user's playlists, saved as JSON in the app's private storage. */
object PlaylistStore {
    private lateinit var file: File
    private val _lists = MutableStateFlow<List<MyPlaylist>>(emptyList())
    val lists: StateFlow<List<MyPlaylist>> = _lists

    fun init(context: Context) {
        file = File(context.filesDir, "playlists.json")
        _lists.value = load()
    }

    fun get(id: String): MyPlaylist? = _lists.value.firstOrNull { it.id == id }

    fun create(name: String, first: VideoItem): MyPlaylist {
        val list = MyPlaylist(UUID.randomUUID().toString().take(8), name, listOf(first))
        update { listOf(list) + it }
        return list
    }

    /** False when the song was already in it. */
    fun add(id: String, v: VideoItem): Boolean {
        if (get(id)?.items?.any { it.id == v.id } != false) return false
        change(id) { it.copy(items = it.items + v) }
        return true
    }

    fun remove(id: String, videoId: String) =
        change(id) { l -> l.copy(items = l.items.filterNot { it.id == videoId }) }

    fun rename(id: String, name: String) = change(id) { it.copy(name = name) }

    fun delete(id: String) = update { l -> l.filterNot { it.id == id } }

    private fun change(id: String, f: (MyPlaylist) -> MyPlaylist) =
        update { l -> l.map { if (it.id == id) f(it) else it } }

    @Synchronized
    private fun update(change: (List<MyPlaylist>) -> List<MyPlaylist>) {
        _lists.value = change(_lists.value)
        val arr = JSONArray()
        _lists.value.forEach { l ->
            val songs = JSONArray()
            l.items.forEach { v ->
                songs.put(JSONObject().put("id", v.id).put("title", v.title).put("channel", v.channel)
                    .put("thumbnail", v.thumbnail ?: "").put("duration", v.durationSec)
                    .put("channelUrl", v.channelUrl ?: ""))
            }
            arr.put(JSONObject().put("id", l.id).put("name", l.name).put("items", songs))
        }
        // Write a new file first, so a crash half way cannot lose the playlists.
        runCatching {
            val tmp = File(file.path + ".tmp")
            tmp.writeText(arr.toString())
            tmp.renameTo(file)
        }
    }

    private fun load(): List<MyPlaylist> = runCatching {
        val arr = JSONArray(file.readText())
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            val songs = o.getJSONArray("items")
            MyPlaylist(o.getString("id"), o.getString("name"), (0 until songs.length()).map { n ->
                val s = songs.getJSONObject(n)
                VideoItem(
                    s.getString("id"), s.getString("title"), s.optString("channel"),
                    s.optString("thumbnail").ifEmpty { null }, null, s.optLong("duration"), -1, null, false,
                    s.optString("channelUrl").ifEmpty { null },
                )
            })
        }
    }.getOrDefault(emptyList())
}
