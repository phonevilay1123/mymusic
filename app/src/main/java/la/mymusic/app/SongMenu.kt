package la.mymusic.app

import android.content.Context
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.PopupMenu
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/** The ⋮ menu of a song or video, the same in every list. */
object SongMenu {

    /** [removeFrom]: the user's own playlist being shown, if any. */
    fun show(anchor: View, v: VideoItem, removeFrom: String? = null) {
        val ctx = anchor.context
        PopupMenu(ctx, anchor).apply {
            fun add(label: Int, action: () -> Unit) {
                menu.add(label).setOnMenuItemClickListener { action(); true }
            }
            if (!v.isLive) add(R.string.play_next) { playNext(ctx, v) }
            add(R.string.add_to_playlist) { addToPlaylist(ctx, v) }
            if (!v.isLive) add(R.string.download) { download(ctx, v) }
            if (removeFrom != null) {
                add(R.string.remove_from_playlist) { PlaylistStore.remove(removeFrom, v.id) }
            } else {
                add(R.string.hide_ai_channel) {
                    AiScanner.markAi(v.channelUrl, v.channel)
                    toast(ctx, ctx.getString(R.string.hidden_ai, v.channel))
                }
                add(R.string.block_channel) {
                    Prefs.blockedChannels = Prefs.blockedChannels + (v.channelUrl.orEmpty() to v.channel)
                    AiScanner.notifyHidden(v.channelUrl.orEmpty(), v.channel)
                    toast(ctx, ctx.getString(R.string.blocked, v.channel))
                }
            }
        }.show()
    }

    private fun playNext(ctx: Context, v: VideoItem) {
        when (PlaybackService.instance?.playNext(v)) {
            true -> toast(ctx, ctx.getString(R.string.play_next_done))
            false -> toast(ctx, ctx.getString(R.string.play_next_current))
            null -> WatchActivity.open(ctx, v)      // nothing is playing: just play it
        }
    }

    private fun addToPlaylist(ctx: Context, v: VideoItem) {
        val lists = PlaylistStore.lists.value
        if (lists.isEmpty()) return newPlaylist(ctx, v)
        val labels = listOf(ctx.getString(R.string.new_playlist)) +
            lists.map { "${it.name} (${it.items.size})" }
        MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.add_to_playlist)
            .setItems(labels.toTypedArray()) { _, i ->
                if (i == 0) newPlaylist(ctx, v)
                else {
                    val l = lists[i - 1]
                    val added = PlaylistStore.add(l.id, v)
                    toast(ctx, ctx.getString(if (added) R.string.added_to else R.string.already_in, l.name))
                }
            }
            .show()
    }

    private fun newPlaylist(ctx: Context, v: VideoItem) = askName(ctx, R.string.new_playlist, "") { name ->
        PlaylistStore.create(name, v)
        toast(ctx, ctx.getString(R.string.added_to, name))
    }

    fun askName(ctx: Context, title: Int, current: String, done: (String) -> Unit) {
        val input = EditText(ctx).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setHint(R.string.playlist_name)
            setText(current)
            setSelection(text.length)
        }
        val pad = (20 * ctx.resources.displayMetrics.density).toInt()
        val box = FrameLayout(ctx).apply { setPadding(pad, pad / 2, pad, 0); addView(input) }
        MaterialAlertDialogBuilder(ctx)
            .setTitle(title)
            .setView(box)
            .setPositiveButton(R.string.save) { _, _ ->
                done(input.text.toString().trim().ifEmpty { ctx.getString(R.string.my_playlist) })
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** The nearest quality the video has is used, so there is no need to look it up first. */
    private fun download(ctx: Context, v: VideoItem) {
        val heights = listOf(1080, 720, 480, 360)
        val labels = listOf(ctx.getString(R.string.audio_only)) +
            heights.map { ctx.getString(R.string.quality_value, it) }
        MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.download)
            .setItems(labels.toTypedArray()) { _, i ->
                DownloadService.start(ctx, v, audioOnly = i == 0, height = if (i == 0) 0 else heights[i - 1])
                toast(ctx, ctx.getString(R.string.download_started))
            }
            .show()
    }

    private fun toast(ctx: Context, text: String) = Toast.makeText(ctx, text, Toast.LENGTH_SHORT).show()
}
