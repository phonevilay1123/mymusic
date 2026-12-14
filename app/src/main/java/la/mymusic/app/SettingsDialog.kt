package la.mymusic.app

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import la.mymusic.app.databinding.DialogSettingsBinding

object SettingsDialog {
    fun show(context: Context) {
        val b = DialogSettingsBinding.inflate(LayoutInflater.from(context))
        val labels = Prefs.qualities.map { context.getString(R.string.quality_value, it) }
        b.quality.setAdapter(ArrayAdapter(context, android.R.layout.simple_list_item_1, labels))
        b.quality.setText(context.getString(R.string.quality_value, Prefs.quality), false)
        b.quality.setOnItemClickListener { _, _, pos, _ -> Prefs.quality = Prefs.qualities[pos] }
        b.autoplay.isChecked = Prefs.autoplay
        b.autoplay.setOnCheckedChangeListener { _, on -> Prefs.autoplay = on }
        b.pip.isChecked = Prefs.pip
        b.pip.setOnCheckedChangeListener { _, on -> Prefs.pip = on }

        // AI filter and blocked channels
        var changed = false
        b.hideAi.isChecked = Prefs.hideAi
        b.hideAi.setOnCheckedChangeListener { _, on -> Prefs.hideAi = on; changed = true }
        b.aiWords.setText(Prefs.aiExtraWords)
        b.aiWords.doAfterTextChanged { Prefs.aiExtraWords = it?.toString().orEmpty(); changed = true }

        fun refreshBlocked() {
            val n = Prefs.blockedChannels.size
            b.blockedCount.text = context.getString(R.string.setting_blocked, n)
            b.unblockAll.visibility = if (n > 0) View.VISIBLE else View.GONE
            val ai = AiScanner.aiChannelCount
            b.aiChannelsCount.text = context.getString(R.string.setting_ai_channels, ai)
            b.clearAiChannels.visibility = if (ai > 0) View.VISIBLE else View.GONE
        }
        refreshBlocked()
        b.clearAiChannels.setOnClickListener {
            AiScanner.clear()
            changed = true
            refreshBlocked()
        }
        b.unblockAll.setOnClickListener {
            Prefs.blockedChannels = emptyList()
            changed = true
            refreshBlocked()
        }

        b.version.text = context.getString(R.string.update_version, BuildConfig.VERSION_NAME, BuildConfig.EXTRACTOR_VERSION)
        b.checkUpdate.setOnClickListener {
            val a = context as? androidx.appcompat.app.AppCompatActivity ?: return@setOnClickListener
            Updater.check(a, a.lifecycleScope, force = true, tellIfNone = true)
        }

        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.settings)
            .setView(b.root)
            .setPositiveButton(android.R.string.ok, null)
            .setOnDismissListener {
                if (changed) Toast.makeText(context, R.string.filter_applies_next, Toast.LENGTH_SHORT).show()
            }
            .show()
    }
}
