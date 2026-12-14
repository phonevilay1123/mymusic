package la.mymusic.app

import android.content.Context
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * What a car screen (Android Auto) can browse: a few folders of songs and the downloads.
 * Online lists are cached for a while so scrolling the car screen stays quick.
 */
object CarLibrary {

    private const val ROOT = "root"
    private const val LAO = "folder:lao"
    private const val HITS = "folder:hits"
    private const val MOLAM = "folder:molam"
    private const val DOWNLOADS = "folder:downloads"
    private const val CACHE_MS = 30L * 60 * 1000

    private class Folder(val id: String, val title: Int, val query: String?)

    private val folders = listOf(
        Folder(LAO, R.string.car_lao, "ເພງລາວ ໃໝ່"),
        Folder(HITS, R.string.car_hits, "ເພງໃໝ່ມາແຮງ"),
        Folder(MOLAM, R.string.car_molam, "ໝໍລຳ ລາວ"),
        Folder(DOWNLOADS, R.string.car_downloads, null),
    )

    private val cache = ConcurrentHashMap<String, Pair<List<MediaItem>, Long>>()

    fun root(): MediaItem = folderItem(ROOT, "My Music")

    fun folder(context: Context, id: String): MediaItem? = when (id) {
        ROOT -> root()
        else -> folders.firstOrNull { it.id == id }?.let { folderItem(it.id, context.getString(it.title)) }
    }

    /** null when [parentId] is unknown. */
    suspend fun children(context: Context, parentId: String): List<MediaItem>? {
        if (parentId == ROOT) return folders.map { folderItem(it.id, context.getString(it.title)) }
        val f = folders.firstOrNull { it.id == parentId } ?: return null
        if (f.id == DOWNLOADS) {
            return DownloadStore.entries.value
                .filter { it.status == DownloadEntry.Status.DONE }
                .map { songItem(PlaybackService.DOWNLOAD_PREFIX + it.id, it.title, it.channel, it.thumbnail) }
        }
        cache[f.id]?.let { (items, time) ->
            if (System.currentTimeMillis() - time < CACHE_MS) return items
        }
        val items = searchSongs(f.query.orEmpty())
        if (items.isNotEmpty()) cache[f.id] = items to System.currentTimeMillis()
        return items
    }

    suspend fun search(query: String): List<MediaItem> = searchSongs(query)

    private suspend fun searchSongs(query: String): List<MediaItem> = withContext(Dispatchers.IO) {
        runCatching { YtRepository.search(query, music = true).first.items }
            .getOrDefault(emptyList())
            .filter { !it.isLive }
            // larger cover than the list thumbnail, which can be as small as 120 px
            .map { songItem(it.id, it.title, it.channel, "https://i.ytimg.com/vi/${it.id}/hqdefault.jpg") }
    }

    private fun folderItem(id: String, title: String) = MediaItem.Builder()
        .setMediaId(id)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title)
                .setIsBrowsable(true)
                .setIsPlayable(false)
                .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
                .build()
        )
        .build()

    private fun songItem(id: String, title: String, artist: String, art: String?) = MediaItem.Builder()
        .setMediaId(id)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title)
                .setArtist(artist)
                .setArtworkUri(ArtProvider.uri(art) ?: art?.let(Uri::parse))
                .setIsBrowsable(false)
                .setIsPlayable(true)
                .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                .build()
        )
        .build()
}
