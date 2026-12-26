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
import androidx.activity.OnBackPressedCallback
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.withContext
import la.mymusic.app.databinding.FragmentListBinding
import la.mymusic.app.databinding.ItemVideoCompactBinding
import java.io.File

/** Downloads (they play without internet) and the user's playlists. */
class LibraryFragment : Fragment() {

    private var _b: FragmentListBinding? = null
    private val b get() = _b!!
    private val adapter = Adapter()

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, s: Bundle?): View {
        _b = FragmentListBinding.inflate(inflater, container, false)
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        listOf(R.string.tab_downloads, R.string.my_playlists).forEachIndexed { i, label ->
            b.chips.addView(Chip(requireContext()).apply {
                id = View.generateViewId()
                isCheckedIconVisible = false
                text = getString(label)
                isCheckable = true
                setOnClickListener { isChecked = true; openList = null; showPlaylists = i == 1; render() }
            })
        }
        b.chips.isSingleSelection = true
        (b.chips.getChildAt(if (showPlaylists) 1 else 0) as Chip).isChecked = true
        b.nearHint.setOnClickListener { openList = null; render() }
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, back)
        b.swipe.isEnabled = false
        b.list.layoutManager = requireContext().feedLayoutManager(compact = true)

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                combine(DownloadStore.entries, PlaylistStore.lists) { d, _ -> d }.collect {
                    adapter.items = it
                    render()
                }
            }
        }
    }

    private var showPlaylists = false
    private var openList: String? = null        // the playlist whose songs are shown
    private val listAdapter = ListAdapter()
    private val songAdapter = VideoAdapter(compact = true) { v ->
        val id = openList ?: return@VideoAdapter
        val index = PlaylistStore.get(id)?.items?.indexOfFirst { it.id == v.id } ?: return@VideoAdapter
        WatchActivity.openMyPlaylist(requireContext(), id, index.coerceAtLeast(0))
    }

    private val back = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() { openList = null; render() }
    }

    override fun onHiddenChanged(hidden: Boolean) {
        back.isEnabled = !hidden && openList != null
    }

    private fun render() {
        if (_b == null) return
        val open = openList?.let(PlaylistStore::get)
        if (open == null) openList = null
        back.isEnabled = open != null && !isHidden
        val next: RecyclerView.Adapter<*> = when {
            !showPlaylists -> adapter
            open == null -> listAdapter
            else -> songAdapter
        }
        if (open != null) {
            b.nearHint.text = getString(R.string.back_to_playlists, open.name, open.items.size)
            songAdapter.removeFrom = open.id
            songAdapter.submit(open.items)
        } else {
            listAdapter.items = PlaylistStore.lists.value
        }
        b.nearHint.visibility = if (open != null) View.VISIBLE else View.GONE
        if (b.list.adapter !== next) b.list.adapter = next
        b.status.setText(if (showPlaylists) R.string.no_playlists else R.string.no_downloads)
        b.status.visibility = if (next.itemCount == 0) View.VISIBLE else View.GONE
    }

    private fun showListMenu(anchor: View, l: MyPlaylist) {
        PopupMenu(requireContext(), anchor).apply {
            menu.add(0, 1, 0, R.string.play_all)
            menu.add(0, 2, 1, R.string.rename)
            menu.add(0, 3, 2, R.string.delete)
            setOnMenuItemClickListener {
                when (it.itemId) {
                    1 -> if (l.items.isNotEmpty()) WatchActivity.openMyPlaylist(requireContext(), l.id, 0)
                    2 -> SongMenu.askName(requireContext(), R.string.rename, l.name) { n -> PlaylistStore.rename(l.id, n) }
                    3 -> MaterialAlertDialogBuilder(requireContext())
                        .setMessage(getString(R.string.delete_playlist, l.name))
                        .setPositiveButton(R.string.delete) { _, _ -> PlaylistStore.delete(l.id) }
                        .setNegativeButton(R.string.cancel, null)
                        .show()
                }
                true
            }
        }.show()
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

    /** The user's playlists, one row each. */
    inner class ListAdapter : RecyclerView.Adapter<Adapter.H>() {
        var items: List<MyPlaylist> = emptyList()
            set(value) {
                field = value
                @Suppress("NotifyDataSetChanged")
                notifyDataSetChanged()
            }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = adapter.onCreateViewHolder(parent, viewType)

        override fun getItemCount() = items.size

        override fun onBindViewHolder(holder: Adapter.H, position: Int) {
            val l = items[position]
            with(holder.b) {
                thumb.load(l.items.firstOrNull()?.thumbnail)
                title.text = l.name
                subtitle.text = getString(R.string.song_count, l.items.size)
                duration.visibility = View.GONE
                progress.visibility = View.GONE
                more.visibility = View.VISIBLE
                more.setOnClickListener { showListMenu(it, l) }
                root.setOnClickListener { openList = l.id; render() }
            }
        }
    }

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
