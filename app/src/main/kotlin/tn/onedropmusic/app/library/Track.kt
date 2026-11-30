package tn.onedropmusic.app.library

import org.json.JSONObject
import java.io.File

/** A chord over [start, end) seconds, in Harte notation ("G:maj", "B:min7", "N" = none), as lv-chordia writes it. */
data class Chord(val start: Double, val end: Double, val label: String)

/**
 * A separated song in the library: a folder `tracks/<id>/` with one Ogg Opus file per stem and
 * `track.json` (the format tools/library/import_desktop_track.py writes; the app's own separation
 * will write the same).
 */
data class Track(
    val id: String,
    val title: String,
    val duration: Double,
    val bpm: Double?,
    val key: String?,
    val chords: List<Chord>,
    val stems: List<String>,
    val dir: File,
) {
    fun stemFile(stem: String) = File(dir, "$stem.opus")

    /** YouTube's thumbnail, saved with the song (none for an imported file). */
    val thumbnailFile: File get() = File(dir, THUMBNAIL)

    companion object {
        const val FILE = "track.json"
        const val THUMBNAIL = "thumbnail.jpg"
        /** The stems' order on the player's screen: the desktop's, with the 6-stem model's guitar and piano before "other". */
        val STEMS = listOf("vocals", "drums", "bass", "guitar", "piano", "other")

        /** Writes a separated song's track.json into [dir], next to its stems. */
        fun write(dir: File, id: String, title: String, duration: Double, bpm: Double?, key: String?, chordsJson: String) {
            val json = JSONObject()
                .put("id", id)
                .put("title", title)
                .put("duration", Math.round(duration * 1000) / 1000.0)
                .put("bpm", bpm ?: JSONObject.NULL)
                .put("key", key ?: JSONObject.NULL)
                .put("chords", org.json.JSONArray(chordsJson))
                .put("stems", org.json.JSONArray(STEMS))
                .put("sampleRate", 48000)
            File(dir, FILE).writeText(json.toString(1))
        }

        fun read(dir: File): Track? = runCatching {
            val json = JSONObject(File(dir, FILE).readText())
            val chords = json.optJSONArray("chords")?.let { array ->
                (0 until array.length()).map { i ->
                    val c = array.getJSONObject(i)
                    Chord(c.getDouble("start_time"), c.getDouble("end_time"), c.getString("chord"))
                }
            } ?: emptyList()
            val stems = json.getJSONArray("stems").let { a -> (0 until a.length()).map { a.getString(it) } }
            Track(
                id = json.getString("id"),
                title = json.optString("title", json.getString("id")),
                duration = json.optDouble("duration", 0.0),
                bpm = json.optDouble("bpm").takeIf { !it.isNaN() && it > 0 },
                key = json.optString("key").takeIf { it.isNotBlank() && it != "null" },
                chords = chords,
                stems = stems,
                dir = dir,
            ).takeIf { t -> t.stems.all { t.stemFile(it).isFile } }
        }.getOrNull()
    }
}
