package tn.onedropmusic.app.music.player

import android.content.Context
import kotlin.math.min
import kotlin.math.pow

/**
 * Every song at about the same loudness, as Spotify and YouTube's own apps do: YouTube gives each
 * song its loudness in dB (python/onedrop_music.loudness; about -3 dB for today's masters at -10
 * LUFS), and the player plays it that much lower, to about -14 LUFS. Never louder than the file
 * (quiet songs stay as they are). It also leaves headroom: loud masters decode past full scale
 * (+1.2 to +1.6 dB measured), which clipped before.
 *
 * Kept per song (the address is asked again, a download plays offline), on the phone.
 */
internal object Loudness {
    private const val PREFS = "loudness"

    @Volatile
    private var prefs: android.content.SharedPreferences? = null

    private fun prefs(context: Context) = prefs ?: context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).also { prefs = it }

    fun put(context: Context, id: String, db: Double?) {
        if (db == null || db.isNaN()) return
        prefs(context).edit().putFloat(id, db.toFloat()).apply()
    }

    fun db(context: Context, id: String): Float? = prefs(context).let { p -> if (p.contains(id)) p.getFloat(id, 0f) else null }

    /** The player's volume for [id]: 1 when its loudness is unknown or not above the reference. */
    fun gain(context: Context, id: String): Float {
        val db = db(context, id) ?: return 1f
        return 10.0.pow(min(0.0, db.toDouble()) / 20).toFloat()
    }
}
