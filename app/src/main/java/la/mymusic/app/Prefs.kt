package la.mymusic.app

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit

object Prefs {
    private lateinit var sp: SharedPreferences

    fun init(context: Context) {
        sp = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    }

    val qualities = listOf(1080, 720, 480, 360, 240, 144)

    var quality: Int
        get() = sp.getInt("quality", 720)
        set(v) = sp.edit { putInt("quality", v) }

    var autoplay: Boolean
        get() = sp.getBoolean("autoplay", true)
        set(v) {
            sp.edit { putBoolean("autoplay", v) }
            PlaybackService.instance?.applyAutoplay()
        }

    /** Recent searches, newest first. */
    var searches: List<String>
        get() = sp.getString("searches", "").orEmpty().split('\n').filter { it.isNotBlank() }
        set(v) = sp.edit { putString("searches", v.take(20).joinToString("\n")) }

    var pip: Boolean
        get() = sp.getBoolean("pip", true)
        set(v) = sp.edit { putBoolean("pip", v) }

    var lastUpdateCheck: Long
        get() = sp.getLong("last_update_check", 0)
        set(v) = sp.edit { putLong("last_update_check", v) }

    // Content filter
    var hideAi: Boolean
        get() = sp.getBoolean("hide_ai", true)
        set(v) = sp.edit { putBoolean("hide_ai", v) }

    /** Extra words that mark a video as AI, separated by commas. */
    var aiExtraWords: String
        get() = sp.getString("ai_words", "").orEmpty()
        set(v) = sp.edit { putString("ai_words", v) }

    /** Blocked channels as (url, name) pairs. */
    var blockedChannels: List<Pair<String, String>>
        get() = sp.getStringSet("blocked_channels", emptySet()).orEmpty().map {
            val parts = it.split('\t', limit = 2)
            parts[0] to parts.getOrElse(1) { "" }
        }
        set(v) = sp.edit { putStringSet("blocked_channels", v.map { "${it.first}\t${it.second}" }.toSet()) }

    /** Channels found to post AI videos: (url, name). */
    var aiChannels: List<Pair<String, String>>
        get() = sp.getStringSet("ai_channels", emptySet()).orEmpty().map {
            val parts = it.split('\t', limit = 2)
            parts[0] to parts.getOrElse(1) { "" }
        }
        set(v) = sp.edit { putStringSet("ai_channels", v.map { "${it.first}\t${it.second}" }.toSet()) }

    /** Channels checked and found fine: url -> time of the check. */
    var okChannels: Map<String, Long>
        // "2": the first version's checks missed YouTube's label, so they do not count.
        get() = sp.getStringSet("ok_channels2", emptySet()).orEmpty().mapNotNull {
            val parts = it.split('\t', limit = 2)
            parts.getOrNull(1)?.toLongOrNull()?.let { t -> parts[0] to t }
        }.toMap()
        set(v) = sp.edit {
            // keep the newest 3000 so this does not grow forever
            val kept = v.entries.sortedByDescending { it.value }.take(3000)
            putStringSet("ok_channels2", kept.map { "${it.key}\t${it.value}" }.toSet())
        }

    // Equalizer
    var eqEnabled: Boolean
        get() = sp.getBoolean("eq_enabled", false)
        set(v) = sp.edit { putBoolean("eq_enabled", v) }

    /** -1 = custom, otherwise an index into AudioEffects.presets. */
    var eqPreset: Int
        get() = sp.getInt("eq10_preset", 0)
        set(v) = sp.edit { putInt("eq10_preset", v) }

    /** Gain of each of the 10 bands in dB. */
    var eq10: List<Float>
        get() = sp.getString("eq10", "").orEmpty().split(',').mapNotNull { it.toFloatOrNull() }
        set(v) = sp.edit { putString("eq10", v.joinToString(",")) }

    var bassBoost: Int
        get() = sp.getInt("bass_boost", 0)
        set(v) = sp.edit { putInt("bass_boost", v) }

    var virtualizer: Int
        get() = sp.getInt("virtualizer", 0)
        set(v) = sp.edit { putInt("virtualizer", v) }
}
