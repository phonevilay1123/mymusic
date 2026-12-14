package la.mymusic.app

import android.content.ContentProvider
import android.content.ContentValues
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.FileNotFoundException
import java.security.MessageDigest

/**
 * Hands song covers to Android Auto.
 *
 * The car screen does not load pictures from web links, only from an app's
 * content:// address. This provider downloads a YouTube thumbnail once, keeps it in
 * the cache folder, and serves it. It only fetches from YouTube's image servers, so it
 * cannot be used to download anything else.
 */
class ArtProvider : ContentProvider() {

    override fun onCreate() = true

    override fun getType(uri: Uri) = "image/jpeg"

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val url = uri.getQueryParameter("u") ?: throw FileNotFoundException("no url")
        val host = Uri.parse(url).host.orEmpty()
        if (Uri.parse(url).scheme != "https" || ALLOWED_HOSTS.none { host == it || host.endsWith(".$it") }) {
            throw FileNotFoundException("not a YouTube image")
        }
        val ctx = context ?: throw FileNotFoundException("no context")
        val dir = File(ctx.cacheDir, "art").apply { mkdirs() }
        val file = File(dir, sha1(url) + ".jpg")
        if (!file.exists() || file.length() == 0L) {
            val request = okhttp3.Request.Builder().url(url).build()
            OkHttpDownloader.instance.client.newCall(request).execute().use { r ->
                val body = r.body
                if (!r.isSuccessful || body == null) throw FileNotFoundException("HTTP ${r.code}")
                val tmp = File(dir, file.name + ".tmp")
                tmp.outputStream().use { body.byteStream().copyTo(it) }
                tmp.renameTo(file)
            }
            trim(dir)
        }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    /** Keeps the cover cache under about 40 MB, removing the oldest first. */
    private fun trim(dir: File) {
        val files = dir.listFiles()?.sortedBy { it.lastModified() } ?: return
        var total = files.sumOf { it.length() }
        for (f in files) {
            if (total <= MAX_CACHE) break
            total -= f.length()
            f.delete()
        }
    }

    private fun sha1(s: String) =
        MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    override fun query(uri: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?) = null
    override fun insert(uri: Uri, values: ContentValues?) = null
    override fun delete(uri: Uri, s: String?, a: Array<String>?) = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<String>?) = 0

    companion object {
        private const val MAX_CACHE = 40L * 1024 * 1024
        private val ALLOWED_HOSTS = listOf("ytimg.com", "ggpht.com", "googleusercontent.com")

        /** content:// address of a cover, or null when there is none. */
        fun uri(art: String?): Uri? {
            if (art.isNullOrEmpty() || !art.startsWith("https://")) return null
            return Uri.Builder()
                .scheme("content")
                .authority(BuildConfig.APPLICATION_ID + ".art")
                .path("cover")
                .appendQueryParameter("u", art)
                .build()
        }
    }
}
