package la.mymusic.app

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.chip.Chip
import la.mymusic.app.databinding.SheetEqBinding

/** Equalizer panel: on/off, presets, 10 vertical bands, bass boost and 3D. */
class EqSheet : BottomSheetDialogFragment() {

    private var _b: SheetEqBinding? = null
    private val b get() = _b!!
    private val presetChips = mutableListOf<Chip>()
    private var customChip: Chip? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, s: Bundle?): View {
        _b = SheetEqBinding.inflate(inflater, container, false)
        return b.root
    }

    override fun onStart() {
        super.onStart()
        // Open fully, so the bands are not cut off on small screens.
        (dialog as? BottomSheetDialog)?.behavior?.apply {
            state = BottomSheetBehavior.STATE_EXPANDED
            skipCollapsed = true
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        b.enabled.isChecked = Prefs.eqEnabled
        b.enabled.setOnCheckedChangeListener { _, on ->
            AudioEffects.setEnabled(on)
            setControlsEnabled(on)
        }

        if (!AudioEffects.isAvailable) {
            b.unavailable.visibility = View.VISIBLE
            b.controls.visibility = View.GONE
            return
        }

        buildPresets()

        b.bands.setGains(AudioEffects.gains())
        b.bands.onChange = { band, db ->
            AudioEffects.setBand(band, db)
            AudioEffects.refreshEnabled()
            markPreset(-1)
        }
        if (!AudioEffects.isTrue10Band) b.bandNote.setText(R.string.eq_device_bands)

        b.bassRow.visibility = if (AudioEffects.hasBassBoost) View.VISIBLE else View.GONE
        b.bass.value = Prefs.bassBoost.toFloat().coerceIn(0f, 1000f)
        showPercent(b.bassValue, b.bass.value)
        b.bass.addOnChangeListener { _, v, fromUser ->
            showPercent(b.bassValue, v)
            if (fromUser) AudioEffects.setBassBoost(v.toInt())
        }

        b.virtRow.visibility = if (AudioEffects.hasVirtualizer) View.VISIBLE else View.GONE
        b.virt.value = Prefs.virtualizer.toFloat().coerceIn(0f, 1000f)
        showPercent(b.virtValue, b.virt.value)
        b.virt.addOnChangeListener { _, v, fromUser ->
            showPercent(b.virtValue, v)
            if (fromUser) AudioEffects.setVirtualizer(v.toInt())
        }

        b.reset.setOnClickListener {
            AudioEffects.reset()
            b.bass.value = 0f
            b.virt.value = 0f
            b.bands.setGains(AudioEffects.gains())
            markPreset(0)
        }

        setControlsEnabled(Prefs.eqEnabled)
    }

    private fun showPercent(v: android.widget.TextView, value: Float) {
        v.text = "${(value / 10).toInt()}%"
    }

    private fun buildPresets() {
        AudioEffects.presets.forEachIndexed { i, p ->
            val c = chip(getString(p.name)) {
                AudioEffects.usePreset(i)
                AudioEffects.refreshEnabled()
                b.bands.setGains(AudioEffects.gains())
                markPreset(i)
            }
            presetChips += c
            b.presets.addView(c)
        }
        customChip = chip(getString(R.string.eq_custom)) { markPreset(-1) }
        b.presets.addView(customChip)
        markPreset(Prefs.eqPreset)
    }

    private fun markPreset(index: Int) {
        presetChips.forEachIndexed { i, c -> c.isChecked = i == index }
        customChip?.isChecked = index < 0
    }

    private fun chip(text: String, onPick: () -> Unit) =
        Chip(requireContext(), null, com.google.android.material.R.attr.chipStyle).apply {
            this.text = text
            isCheckable = true
            isCheckedIconVisible = false
            setOnClickListener { onPick() }
        }

    private fun setControlsEnabled(on: Boolean) {
        b.controls.alpha = if (on) 1f else 0.6f
        b.bands.isEnabled = on
        b.bass.isEnabled = on
        b.virt.isEnabled = on
        for (i in 0 until b.presets.childCount) b.presets.getChildAt(i).isEnabled = on
    }

    override fun onDestroyView() {
        presetChips.clear()
        customChip = null
        _b = null
        super.onDestroyView()
    }
}
