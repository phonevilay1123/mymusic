package la.mymusic.app

import android.media.audiofx.BassBoost
import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.Equalizer
import android.media.audiofx.Virtualizer
import android.os.Build
import android.util.Log
import kotlin.math.abs
import kotlin.math.ln

/**
 * 10-band graphic equalizer, bass boost and 3D (virtualizer) on the player's audio session.
 *
 * On Android 9+ the 10 bands are real (DynamicsProcessing, with a limiter so boosts do not
 * clip). On Android 8 the phone's own equalizer is used (usually 5 bands) and the 10 values
 * are spread over its bands. Settings are saved in [Prefs] and re-applied on every attach.
 */
object AudioEffects {
    private const val TAG = "AudioEffects"

    /** Centre frequencies shown in the UI, in Hz. */
    val frequencies = intArrayOf(31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000)
    const val BAND_COUNT = 10
    const val MAX_DB = 12f

    class Preset(val name: Int, val gains: FloatArray)

    val presets = listOf(
        Preset(R.string.eq_p_flat, floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)),
        Preset(R.string.eq_p_bass, floatArrayOf(7f, 6f, 5f, 3f, 1f, 0f, 0f, 0f, 0f, 0f)),
        Preset(R.string.eq_p_pop, floatArrayOf(-1f, 1f, 3f, 4f, 3f, 1f, 0f, 1f, 2f, 2f)),
        Preset(R.string.eq_p_rock, floatArrayOf(5f, 4f, 2f, -1f, -2f, 0f, 2f, 4f, 5f, 5f)),
        Preset(R.string.eq_p_dance, floatArrayOf(6f, 5f, 2f, 0f, 0f, -1f, 0f, 2f, 4f, 4f)),
        Preset(R.string.eq_p_vocal, floatArrayOf(-2f, -2f, -1f, 1f, 3f, 4f, 4f, 3f, 1f, 0f)),
        Preset(R.string.eq_p_molam, floatArrayOf(4f, 3f, 1f, 0f, 2f, 3f, 3f, 2f, 2f, 1f)),
        Preset(R.string.eq_p_jazz, floatArrayOf(3f, 2f, 1f, 2f, -1f, -1f, 0f, 1f, 2f, 3f)),
        Preset(R.string.eq_p_classical, floatArrayOf(4f, 3f, 2f, 1f, 0f, 0f, 0f, 2f, 3f, 4f)),
        Preset(R.string.eq_p_treble, floatArrayOf(0f, 0f, 0f, 0f, 0f, 1f, 3f, 5f, 6f, 7f)),
    )

    private var dp: DynamicsProcessing? = null
    private var eq: Equalizer? = null
    private var bass: BassBoost? = null
    private var virt: Virtualizer? = null

    val isAvailable get() = dp != null || eq != null

    /** True when the device runs all 10 bands itself. */
    val isTrue10Band get() = dp != null

    fun attach(audioSessionId: Int) {
        release()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            dp = runCatching { createDynamics(audioSessionId) }
                .onFailure { Log.w(TAG, "DynamicsProcessing unavailable", it) }.getOrNull()
        }
        if (dp == null) {
            eq = runCatching { Equalizer(0, audioSessionId) }
                .onFailure { Log.w(TAG, "Equalizer unavailable", it) }.getOrNull()
        }
        bass = runCatching { BassBoost(0, audioSessionId) }.getOrNull()
        virt = runCatching { Virtualizer(0, audioSessionId) }.getOrNull()
        applySaved()
    }

    fun release() {
        listOf(dp, eq, bass, virt).forEach { runCatching { it?.release() } }
        dp = null; eq = null; bass = null; virt = null
    }

    // ---- 10-band engine (Android 9+) ----

    /** Upper edge of each band: half-way (on a log scale) to the next centre. */
    private fun cutoff(band: Int): Float =
        if (band == BAND_COUNT - 1) 20000f else frequencies[band] * 1.41421356f

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.P)
    private fun createDynamics(session: Int): DynamicsProcessing {
        val preEq = DynamicsProcessing.Eq(true, true, BAND_COUNT)
        for (i in 0 until BAND_COUNT) preEq.setBand(i, DynamicsProcessing.EqBand(true, cutoff(i), 0f))
        val config = DynamicsProcessing.Config.Builder(
            DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
            2,
            true, BAND_COUNT,
            false, 0,
            false, 0,
            true,
        )
            .setPreEqAllChannelsTo(preEq)
            // Catch peaks caused by boosting, so loud bass does not crackle.
            .setLimiterAllChannelsTo(
                DynamicsProcessing.Limiter(true, true, 0, 1f, 60f, 10f, -1f, 0f)
            )
            .build()
        return DynamicsProcessing(0, session, config)
    }

    // ---- values for the UI ----

    fun gains(): FloatArray {
        val saved = Prefs.eq10
        return FloatArray(BAND_COUNT) { saved.getOrNull(it)?.coerceIn(-MAX_DB, MAX_DB) ?: 0f }
    }

    val hasBassBoost get() = bass?.strengthSupported == true
    val hasVirtualizer get() = virt?.strengthSupported == true

    // ---- changes from the UI ----

    fun setEnabled(on: Boolean) {
        Prefs.eqEnabled = on
        applyEnabled()
    }

    fun usePreset(index: Int) {
        val p = presets.getOrNull(index) ?: return
        Prefs.eqPreset = index
        Prefs.eq10 = p.gains.toList()
        applyGains(p.gains)
    }

    fun setBand(band: Int, db: Float) {
        val g = gains()
        g[band] = db.coerceIn(-MAX_DB, MAX_DB)
        Prefs.eqPreset = -1
        Prefs.eq10 = g.toList()
        applyGain(band, g)
    }

    fun setBassBoost(strength: Int) {
        Prefs.bassBoost = strength
        runCatching { bass?.setStrength(strength.toShort()) }
        applyEnabled()
    }

    fun setVirtualizer(strength: Int) {
        Prefs.virtualizer = strength
        runCatching { virt?.setStrength(strength.toShort()) }
        applyEnabled()
    }

    fun reset() {
        Prefs.eqPreset = 0
        Prefs.eq10 = List(BAND_COUNT) { 0f }
        Prefs.bassBoost = 0
        Prefs.virtualizer = 0
        applySaved()
    }

    private fun applySaved() {
        applyGains(gains())
        runCatching { bass?.setStrength(Prefs.bassBoost.toShort()) }
        runCatching { virt?.setStrength(Prefs.virtualizer.toShort()) }
        applyEnabled()
    }

    private fun applyGains(g: FloatArray) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && dp != null) {
            for (i in 0 until BAND_COUNT) applyGain(i, g)
        } else {
            applyToDeviceEq(g)
        }
    }

    private fun applyGain(band: Int, g: FloatArray) {
        val d = dp
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && d != null) {
            runCatching {
                d.setPreEqBandAllChannelsTo(band, DynamicsProcessing.EqBand(true, cutoff(band), g[band]))
            }
        } else {
            applyToDeviceEq(g)
        }
    }

    /** Android 8: the phone's equalizer has its own (fewer) bands; give each the nearest value. */
    private fun applyToDeviceEq(g: FloatArray) {
        val e = eq ?: return
        runCatching {
            val range = e.bandLevelRange
            for (b in 0 until e.numberOfBands) {
                val hz = e.getCenterFreq(b.toShort()) / 1000f
                val db = interpolate(g, hz)
                val mb = (db * 100).toInt().coerceIn(range[0].toInt(), range[1].toInt())
                e.setBandLevel(b.toShort(), mb.toShort())
            }
        }
    }

    private fun interpolate(g: FloatArray, hz: Float): Float {
        val x = ln(hz.coerceAtLeast(1f))
        val xs = frequencies.map { ln(it.toFloat()) }
        if (x <= xs.first()) return g.first()
        if (x >= xs.last()) return g.last()
        val i = xs.indexOfLast { it <= x }
        val t = (x - xs[i]) / (xs[i + 1] - xs[i])
        return g[i] + (g[i + 1] - g[i]) * t
    }

    private fun applyEnabled() {
        val on = Prefs.eqEnabled
        val flat = gains().all { abs(it) < 0.05f }
        runCatching { dp?.enabled = on && !flat }
        runCatching { eq?.enabled = on }
        runCatching { bass?.enabled = on && Prefs.bassBoost > 0 }
        runCatching { virt?.enabled = on && Prefs.virtualizer > 0 }
    }

    /** Some effects switch on only once they do something, so check after each change. */
    fun refreshEnabled() = applyEnabled()
}
