package la.mymusic.app

import android.content.ContentValues
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.PopupMenu
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import la.mymusic.app.databinding.FragmentListBinding
import la.mymusic.app.databinding.ItemVideoCompactBinding
import java.io.File

/** Downloaded videos and songs; they play without internet. */
class LibraryFragment : Fragment() {

    private var _b: FragmentListBinding? = null
    private val b get() = _b!!
    private val adapter = Adapter()

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, s: Bundle?): View {
        _b = FragmentListBinding.inflate(inflater, container, false)
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        b.chipScroll.visibility = View.GONE
        b.swipe.isEnabled = false
        b.list.layoutManager = requireContext().feedLayoutManager(compact = true)
        b.list.adapter = adapter

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                DownloadStore.entries.collect { list ->
                    adapter.items = list
                    b.status.text = getString(R.string.no_downloads)
                    b.status.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
                }
            }
        }
    }

    private fun play(e: DownloadEntry) {
        if (e.status != DownloadEntry.Status.DONE) return
        WatchActivity.openDownload(requireContext(), e)
    }

    private fun showMenu(anchor: View, e: DownloadEntry) {
        PopupMenu(requireContext(), anchor).apply {
            if (e.status == DownloadEntry.Status.DONE) menu.add(0, 1, 0, R.string.save_to_phone)
            menu.add(0, 2, 1, R.string.delete)
            setOnMenuItemClickListener {
                when (it.itemId) {
                    1 -> saveToPhone(e)
                    2 -> DownloadService.cancelAndDelete(e.id)
                }
                true
            }
        }.show()
    }

    /** Copy into the phone's public Movies / Music folder so other apps can see it. */
    private fun saveToPhone(e: DownloadEntry) {
        if (Build.VERSION.SDK_INT < 29) {
            Toast.makeText(requireContext(), R.string.save_needs_android10, Toast.LENGTH_LONG).show()
            return
        }
        val ctx = requireContext().applicationContext
        viewLifecycleOwner.lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val safeName = e.title.replace(Regex("[\\\\/:*?\"<>|]"), "_").take(100)
                    val (collection, folder, mime, ext) = if (e.audioOnly) {
                        Quad(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, Environment.DIRECTORY_MUSIC, "audio/mp4", "m4a")
                    } else {
                        Quad(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, Environment.DIRECTORY_MOVIES, "video/mp4", "mp4")
                    }
                    val values = ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, "$safeName.$ext")
                        put(MediaStore.MediaColumns.MIME_TYPE, mime)
                        put(MediaStore.MediaColumns.RELATIVE_PATH, "$folder/MyMusic")
                    }
                    val uri = ctx.contentResolver.insert(collection, values)
                        ?: error("Cannot create file")
                    ctx.contentResolver.openOutputStream(uri)!!.use { out ->
                        File(e.path).inputStream().use { it.copyTo(out) }
                    }
                    "$folder/MyMusic"
                }
            }
            val msg = result.fold(
                { getString(R.string.saved_to, it) },
                { getString(R.string.download_failed, it.message) },
            )
            Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()
        }
    }

    private data class Quad<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)

    inner class Adapter : RecyclerView.Adapter<Adapter.H>() {
        var items: List<DownloadEntry> = emptyList()
            set(value) {
                field = value
                @Suppress("NotifyDataSetChanged")
                notifyDataSetChanged()
            }

        inner class H(val b: ItemVideoCompactBinding) : RecyclerView.ViewHolder(b.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            H(ItemVideoCompactBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun getItemCount() = items.size

        override fun onBindViewHolder(holder: H, position: Int) {
            val e = items[position]
            with(holder.b) {
                thumb.load(e.thumbnail)
                title.text = e.title
                duration.visibility = View.VISIBLE
                duration.text = if (e.audioOnly) "M4A" else getString(R.string.quality_value, e.height)
                subtitle.text = when (e.status) {
                    DownloadEntry.Status.DONE -> "${e.channel} · ${formatBytes(e.sizeBytes)}"
                    DownloadEntry.Status.FAILED -> getString(R.string.download_failed, e.error ?: "")
                    else -> "${getString(R.string.downloading)} ${e.progress}%"
                }
                val running = e.status == DownloadEntry.Status.RUNNING || e.status == DownloadEntry.Status.QUEUED
                progress.visibility = if (running) View.VISIBLE else View.GONE
                progress.isIndeterminate = e.status == DownloadEntry.Status.QUEUED
                progress.setProgressCompat(e.progress, true)
                more.visibility = View.VISIBLE
                more.setOnClickListener { showMenu(it, e) }
                root.setOnClickListener { play(e) }
            }
        }
    }
}
