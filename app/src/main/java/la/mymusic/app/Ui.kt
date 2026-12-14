package la.mymusic.app

import android.content.Context
import android.net.Uri
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.PopupMenu
import android.widget.Toast
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import coil.transform.CircleCropTransformation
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
        if (v.isLive) getString(R.string.live)
        else v.views.takeIf { it >= 0 }?.let { getString(R.string.views, formatCount(it)) },
        v.uploaded?.takeIf { it.isNotBlank() },
    ).joinToString(" · ")

// ------------------------------------------------------------------ queue items

object Media {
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
    private val onClick: (VideoItem) -> Unit,
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    var items: List<VideoItem> = emptyList()
        private set

    fun submit(list: List<VideoItem>) {
        items = list
        @Suppress("NotifyDataSetChanged")
        notifyDataSetChanged()
        AiScanner.scan(list)
    }

    /** Drops every video of a channel that was just hidden (AI or blocked). */
    private val onHidden: (String, String) -> Unit = { url, name ->
        val keep = items.filterNot { v ->
            (url.isNotEmpty() && v.channelUrl == url) || (url.isEmpty() && v.channel == name)
        }
        if (keep.size != items.size) {
            items = keep
            @Suppress("NotifyDataSetChanged")
            notifyDataSetChanged()
        }
    }

    override fun onAttachedToRecyclerView(recyclerView: RecyclerView) {
        AiScanner.addListener(onHidden)
    }

    override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) {
        AiScanner.removeListener(onHidden)
    }

    /** Long press: hide this channel as AI, or block it, like YouTube's "Don't recommend channel". */
    private fun showMenu(anchor: View, v: VideoItem) {
        val ctx = anchor.context
        PopupMenu(ctx, anchor).apply {
            menu.add(0, 1, 0, ctx.getString(R.string.hide_ai_channel))
            menu.add(0, 2, 1, ctx.getString(R.string.block_channel))
            setOnMenuItemClickListener { m ->
                when (m.itemId) {
                    1 -> {
                        AiScanner.markAi(v.channelUrl, v.channel)
                        Toast.makeText(ctx, ctx.getString(R.string.hidden_ai, v.channel), Toast.LENGTH_SHORT).show()
                    }
                    2 -> {
                        Prefs.blockedChannels = Prefs.blockedChannels + (v.channelUrl.orEmpty() to v.channel)
                        AiScanner.notifyHidden(v.channelUrl.orEmpty(), v.channel)
                        Toast.makeText(ctx, ctx.getString(R.string.blocked, v.channel), Toast.LENGTH_SHORT).show()
                    }
                }
                true
            }
        }.show()
    }

    fun append(more: List<VideoItem>) {
        val known = items.mapTo(HashSet()) { it.id }
        val fresh = more.filter { it.id !in known }
        val start = items.size
        items = items + fresh
        notifyItemRangeInserted(start, fresh.size)
        AiScanner.scan(fresh)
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
        val duration = if (v.isLive) ctx.getString(R.string.live) else formatTime(v.durationSec)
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
                thumb.load(v.thumbnail) { crossfade(true) }
                title.text = v.title
                subtitle.text = ctx.videoSubtitle(v)
                this.duration.text = duration
                this.duration.visibility = if (duration.isEmpty()) View.GONE else View.VISIBLE
            }
        }
        holder.itemView.setOnClickListener { onClick(v) }
        holder.itemView.setOnLongClickListener { showMenu(it, v); true }
    }
}

class SuggestionAdapter(private val onClick: (String) -> Unit) :
    RecyclerView.Adapter<SuggestionAdapter.H>() {
    var items: List<String> = emptyList()
        set(value) {
            field = value
            @Suppress("NotifyDataSetChanged")
            notifyDataSetChanged()
        }

    class H(val b: ItemSuggestionBinding) : RecyclerView.ViewHolder(b.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        H(ItemSuggestionBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun getItemCount() = items.size

    override fun onBindViewHolder(holder: H, position: Int) {
        holder.b.text.text = items[position]
        holder.b.root.setOnClickListener { onClick(items[position]) }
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
