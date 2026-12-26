package la.mymusic.app

import android.content.Context
import android.net.Uri
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import coil.transform.CircleCropTransformation
import com.google.android.material.color.MaterialColors
import la.mymusic.app.databinding.ItemSuggestionBinding
import la.mymusic.app.databinding.ItemVideoBinding
import la.mymusic.app.databinding.ItemVideoCompactBinding
import java.util.Locale

// ------------------------------------------------------------------ formatting

fun formatTime(totalSec: Long): String {
    if (totalSec <= 0) return ""
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    val s = totalSec % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

/** 1234 -> 1.2K, 3400000 -> 3.4M */
fun formatCount(n: Long): String = when {
    n < 0 -> ""
    n < 1_000 -> n.toString()
    n < 1_000_000 -> trim(n / 1_000.0) + "K"
    n < 1_000_000_000 -> trim(n / 1_000_000.0) + "M"
    else -> trim(n / 1_000_000_000.0) + "B"
}

private fun trim(v: Double) =
    if (v >= 100) v.toLong().toString() else String.format(Locale.US, "%.1f", v).removeSuffix(".0")

fun formatBytes(b: Long): String = when {
    b >= 1L shl 30 -> String.format(Locale.US, "%.1f GB", b / (1L shl 30).toDouble())
    b >= 1L shl 20 -> String.format(Locale.US, "%.1f MB", b / (1L shl 20).toDouble())
    else -> "${b / 1024} KB"
}

fun Context.videoSubtitle(v: VideoItem, withChannel: Boolean = true): String =
    listOfNotNull(
        v.channel.takeIf { withChannel && it.isNotBlank() },
        v.playlistUrl?.let {
            if (v.playlistCount > 0) getString(R.string.playlist_count, v.playlistCount) else getString(R.string.playlist)
        },
        if (v.isLive) getString(R.string.live)
        else v.views.takeIf { it >= 0 }?.let { getString(R.string.views, formatCount(it)) },
        v.uploaded?.takeIf { it.isNotBlank() },
    ).joinToString(" · ")

// ------------------------------------------------------------------ queue items

object Media {
    /** The queue item as a list row, with what is known about the video. */
    fun row(m: MediaItem): VideoItem = YtRepository.known(m.mediaId) ?: VideoItem(
        m.mediaId, m.mediaMetadata.title?.toString().orEmpty(), m.mediaMetadata.artist?.toString().orEmpty(),
        m.mediaMetadata.artworkUri?.toString(), null, 0, -1, null, false,
    )

    fun online(v: VideoItem): MediaItem = MediaItem.Builder()
        .setMediaId(v.id)
        .setMediaMetadata(meta(v.title, v.channel, v.thumbnail))
        .build()

    fun offline(e: DownloadEntry): MediaItem = MediaItem.Builder()
        .setMediaId(PlaybackService.DOWNLOAD_PREFIX + e.id)
        .setMediaMetadata(meta(e.title, e.channel, e.thumbnail))
        .build()

    private fun meta(title: String, artist: String, art: String?) = MediaMetadata.Builder()
        .setTitle(title).setArtist(artist).setArtworkUri(art?.let(Uri::parse)).build()
}

// ------------------------------------------------------------------ lists

class VideoAdapter(
    private val compact: Boolean,
    private val isQueue: Boolean = false,   // the player's queue: only the player changes it
    private val onClick: (VideoItem) -> Unit,
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    var items: List<VideoItem> = emptyList()
        private set

    /** Set while showing one of the user's own playlists: its songs can be removed. */
    var removeFrom: String? = null

    fun submit(list: List<VideoItem>) {
        show(list)
        AiScanner.scan(list)
    }

    /** Changes only the rows that differ, so the list does not blink or jump. */
    private fun show(list: List<VideoItem>) {
        val old = items
        if (old == list) return
        items = list
        DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize() = old.size
            override fun getNewListSize() = list.size
            override fun areItemsTheSame(o: Int, n: Int) = old[o].id == list[n].id
            override fun areContentsTheSame(o: Int, n: Int) = old[o] == list[n]
        }).dispatchUpdatesTo(this)
    }

    /** The row being played now is highlighted. */
    var playingId: String? = null
        set(value) {
            if (field == value) return
            val before = items.indexOfFirst { it.id == field }
            field = value
            val now = items.indexOfFirst { it.id == value }
            if (before >= 0) notifyItemChanged(before)
            if (now >= 0) notifyItemChanged(now)
        }

    /** Drops every video of a channel that was just hidden (AI or blocked). */
    private val onHidden: (String, String) -> Unit = { url, name ->
        val keep = items.filterNot { v ->
            (url.isNotEmpty() && v.channelUrl == url) || (url.isEmpty() && v.channel == name)
        }
        if (keep.size != items.size) show(keep)
    }

    override fun onAttachedToRecyclerView(recyclerView: RecyclerView) {
        if (!isQueue) AiScanner.addListener(onHidden)
    }

    override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) {
        AiScanner.removeListener(onHidden)
    }

    fun append(more: List<VideoItem>) {
        val known = items.mapTo(HashSet()) { it.id }
        val fresh = more.filter { it.id !in known }
        val start = items.size
        items = items + fresh
        notifyItemRangeInserted(start, fresh.size)
        AiScanner.scan(fresh)
    }

    private fun rowBackground(ctx: Context): Int {
        val out = android.util.TypedValue()
        ctx.theme.resolveAttribute(android.R.attr.selectableItemBackground, out, true)
        return out.resourceId
    }

    class Big(val b: ItemVideoBinding) : RecyclerView.ViewHolder(b.root)
    class Small(val b: ItemVideoCompactBinding) : RecyclerView.ViewHolder(b.root)

    override fun getItemCount() = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inf = LayoutInflater.from(parent.context)
        if (compact) return Small(ItemVideoCompactBinding.inflate(inf, parent, false))
        val holder = Big(ItemVideoBinding.inflate(inf, parent, false))
        // 16:9 thumbnail across one grid column. `parent` is the list itself here; at bind
        // time the card is not attached yet, so the size is worked out now.
        val rv = parent as? RecyclerView
        val spans = (rv?.layoutManager as? GridLayoutManager)?.spanCount ?: 1
        val listW = rv?.width?.takeIf { it > 0 } ?: parent.resources.displayMetrics.widthPixels
        val root = holder.b.root
        val w = (listW - (rv?.paddingLeft ?: 0) - (rv?.paddingRight ?: 0)) / spans -
            root.paddingLeft - root.paddingRight
        holder.b.thumb.layoutParams = holder.b.thumb.layoutParams.apply { height = w * 9 / 16 }
        return holder
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val v = items[position]
        val ctx = holder.itemView.context
        val duration = when {
            v.playlistUrl != null -> "▶ " + ctx.getString(R.string.playlist)
            v.isLive -> ctx.getString(R.string.live)
            else -> formatTime(v.durationSec)
        }
        when (holder) {
            is Big -> with(holder.b) {
                thumb.load(v.thumbnail) { crossfade(true) }
                avatar.visibility = if (v.avatar != null) View.VISIBLE else View.GONE
                avatar.load(v.avatar) { transformations(CircleCropTransformation()) }
                title.text = v.title
                subtitle.text = ctx.videoSubtitle(v)
                this.duration.text = duration
                this.duration.visibility = if (duration.isEmpty()) View.GONE else View.VISIBLE
            }
            is Small -> with(holder.b) {
                val playing = isQueue && v.id == playingId
                root.setBackgroundResource(if (playing) R.color.primary_container else rowBackground(ctx))
                val onRow = if (playing) ContextCompat.getColor(ctx, R.color.on_primary_container)
                else MaterialColors.getColor(root, com.google.android.material.R.attr.colorOnSurface)
                title.setTextColor(onRow)
                thumb.load(v.thumbnail) { crossfade(true) }
                title.text = v.title
                subtitle.text = if (playing) ctx.getString(R.string.now_playing) + " · " + v.channel
                else ctx.videoSubtitle(v)
                this.duration.text = duration
                this.duration.visibility = if (duration.isEmpty()) View.GONE else View.VISIBLE
            }
        }
        holder.itemView.setOnClickListener { onClick(v) }
        val more = if (holder is Big) holder.b.more else (holder as Small).b.more
        more.visibility = if (v.playlistUrl == null) View.VISIBLE else View.GONE
        more.setOnClickListener { SongMenu.show(it, v, removeFrom) }
        holder.itemView.setOnLongClickListener { if (v.playlistUrl == null) SongMenu.show(more, v, removeFrom); true }
    }
}

class SuggestionAdapter(
    private val onLongClick: (String) -> Unit,
    private val onClick: (String) -> Unit,
) :
    RecyclerView.Adapter<SuggestionAdapter.H>() {
    var items: List<String> = emptyList()
        set(value) {
            field = value
            @Suppress("NotifyDataSetChanged")
            notifyDataSetChanged()
        }

    /** True while showing earlier searches instead of suggestions. */
    var history = false

    class H(val b: ItemSuggestionBinding) : RecyclerView.ViewHolder(b.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        H(ItemSuggestionBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun getItemCount() = items.size

    override fun onBindViewHolder(holder: H, position: Int) {
        holder.b.text.text = items[position]
        val icon = if (history) R.drawable.ic_history else R.drawable.ic_search
        holder.b.text.setCompoundDrawablesRelativeWithIntrinsicBounds(icon, 0, 0, 0)
        val q = items[position]
        holder.b.root.setOnClickListener { onClick(q) }
        holder.b.root.setOnLongClickListener { if (history) onLongClick(q); history }
    }
}

/**
 * Video feed layout: one column on a phone, a grid of cards on a tablet or in landscape,
 * like YouTube. Small rows get fewer, wider columns.
 */
fun Context.feedLayoutManager(compact: Boolean = false): GridLayoutManager {
    val widthDp = resources.configuration.screenWidthDp
    val cell = if (compact) 480 else 340
    val spans = (widthDp / cell).coerceIn(1, 4)
    return GridLayoutManager(this, spans)
}

/** Calls [load] when the list is scrolled close to the bottom. */
fun RecyclerView.onNearEnd(load: () -> Unit) {
    addOnScrollListener(object : RecyclerView.OnScrollListener() {
        override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
            if (dy <= 0) return
            val lm = rv.layoutManager as? LinearLayoutManager ?: return
            if (lm.findLastVisibleItemPosition() >= lm.itemCount - 4) load()
        }
    })
}
