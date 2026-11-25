package tn.onedropmusic.app.music

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * What the player shows when transposed: the key ("Eb minor", "C major") and the chords
 * (lv-chordia's Harte labels: "G:maj", "B:min7", "C:maj/3", "N", "X").
 * A port of the desktop's OneDropMusic/client/src/lib/transpose.ts (keep in sync); the sound itself
 * is shifted by the native player, and the drums keep their pitch.
 */
object Transpose {
    const val MIN_SEMITONES = -12
    const val MAX_SEMITONES = 12

    // The key names the backend writes (ChordKey.java); KeyDetector.java writes sharps only.
    private val MAJOR_KEY_NAMES = listOf("C", "Db", "D", "Eb", "E", "F", "F#", "G", "Ab", "A", "Bb", "B")
    private val MINOR_KEY_NAMES = listOf("C", "C#", "D", "Eb", "E", "F", "F#", "G", "G#", "A", "Bb", "B")

    private val SHARP_NAMES = listOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")
    private val FLAT_NAMES = listOf("C", "Db", "D", "Eb", "E", "F", "Gb", "G", "Ab", "A", "Bb", "B")
    // lv-chordia's own spelling, for keys with no accidental.
    private val MIXED_NAMES = listOf("C", "C#", "D", "Eb", "E", "F", "F#", "G", "Ab", "A", "Bb", "B")

    private val NOTE_CLASS = mapOf(
        "C" to 0, "B#" to 0, "C#" to 1, "Db" to 1, "D" to 2, "D#" to 3, "Eb" to 3, "E" to 4, "Fb" to 4,
        "E#" to 5, "F" to 5, "F#" to 6, "Gb" to 6, "G" to 7, "G#" to 8, "Ab" to 8, "A" to 9, "A#" to 10,
        "Bb" to 10, "B" to 11, "Cb" to 11,
    )

    /** How note names are spelled: sharps (G, D, A… keys), flats (F, Bb, Eb… keys), or lv-chordia's mix. */
    enum class Spelling(val names: List<String>) { SHARPS(SHARP_NAMES), FLATS(FLAT_NAMES), MIXED(MIXED_NAMES) }

    private fun mod12(n: Int) = ((n % 12) + 12) % 12

    /** A note's pitch class (C = 0 … B = 11), or null if it isn't one. */
    fun noteClass(name: String): Int? = NOTE_CLASS[name]

    private data class Key(val pc: Int, val minor: Boolean)

    private val KEY = Regex("""^\s*([A-G](?:#|b)?)\s+(major|minor)\s*$""", RegexOption.IGNORE_CASE)

    private fun parseKey(key: String?): Key? {
        val m = KEY.find(key ?: return null) ?: return null
        val pc = noteClass(m.groupValues[1]) ?: return null
        return Key(pc, m.groupValues[2].lowercase() == "minor")
    }

    /** The key moved by [semitones], named as the backend names keys; unchanged at 0 (or an octave) and when it isn't a key. */
    fun transposeKey(key: String, semitones: Int): String {
        if (mod12(semitones) == 0) return key
        val parsed = parseKey(key) ?: return key
        val pc = mod12(parsed.pc + semitones)
        return if (parsed.minor) "${MINOR_KEY_NAMES[pc]} minor" else "${MAJOR_KEY_NAMES[pc]} major"
    }

    private val FLAT_MAJOR = setOf(5, 10, 3, 8, 1)      // F Bb Eb Ab Db
    private val SHARP_MAJOR = setOf(7, 2, 9, 4, 11, 6)  // G D A E B F#
    private val FLAT_MINOR = setOf(2, 7, 0, 5, 10, 3)   // D G C F Bb Eb
    private val SHARP_MINOR = setOf(4, 11, 6, 1, 8)     // E B F# C# G#

    private fun spellingOf(pc: Int, minor: Boolean): Spelling = when {
        minor && pc in FLAT_MINOR -> Spelling.FLATS
        minor && pc in SHARP_MINOR -> Spelling.SHARPS
        !minor && pc in FLAT_MAJOR -> Spelling.FLATS
        !minor && pc in SHARP_MAJOR -> Spelling.SHARPS
        else -> Spelling.MIXED
    }

    /** How chord roots are spelled in this key: "Eb minor" → flats, "E major" → sharps. */
    fun keySpelling(key: String?): Spelling = parseKey(key)?.let { spellingOf(it.pc, it.minor) } ?: Spelling.MIXED

    private val CHORD_LABEL = Regex("""^([A-G](?:#|b)*)(?::([^/]*))?(?:/(.+))?$""")

    /**
     * A Harte chord label moved by [semitones]: the root changes, spelled as [spelling] says; the
     * quality and the slash bass (an interval from the root) stay as written. "N", "X", unreadable
     * labels, and every label at 0 (or an octave), come back unchanged.
     */
    fun transposeChord(label: String, semitones: Int, spelling: Spelling = Spelling.MIXED): String {
        if (label.isEmpty() || label == "N" || label == "X" || mod12(semitones) == 0) return label
        val m = CHORD_LABEL.find(label) ?: return label
        val pc = noteClass(m.groupValues[1]) ?: return label
        val root = spelling.names[mod12(pc + semitones)]
        val quality = m.groups[2]?.let { ":${it.value}" } ?: ""
        val bass = m.groups[3]?.let { "/${it.value}" } ?: ""
        return root + quality + bass
    }

    // A Harte interval ("3", "b7", "#4") in semitones above the root, or null.
    private val DEGREE_SEMITONES = mapOf("1" to 0, "2" to 2, "3" to 4, "4" to 5, "5" to 7, "6" to 9, "7" to 11, "9" to 2, "11" to 5, "13" to 9)
    private val INTERVAL = Regex("""^([b#]*)(\d+)$""")

    private fun intervalSemitones(interval: String): Int? {
        val m = INTERVAL.find(interval) ?: return null
        var semitones = DEGREE_SEMITONES[m.groupValues[2]] ?: return null
        for (accidental in m.groupValues[1]) semitones += if (accidental == '#') 1 else -1
        return semitones
    }

    private fun qualityText(quality: String): String = when {
        quality == "" || quality == "maj" -> ""
        quality == "hdim7" -> "m7♭5"
        quality == "sus4(b7)" -> "7sus4"
        quality.startsWith("min") -> "m" + quality.substring(3)
        else -> quality
    }

    /**
     * A Harte label as a chord chart writes it: "G:maj" → "G", "B:min7" → "Bm7", "B:hdim7" → "Bm7♭5",
     * "C:maj/3" → "C/E" (the bass spelled like the chord's own key), "N" and "X" → "–".
     */
    fun formatChord(label: String): String {
        if (label.isEmpty() || label == "N" || label == "X") return "–"
        val m = CHORD_LABEL.find(label) ?: return label
        val root = m.groupValues[1]
        val quality = m.groups[2]?.value ?: ""
        val bass = m.groups[3]?.value
        var text = root + qualityText(quality)
        if (bass != null) {
            val rootPc = noteClass(root)
            val interval = intervalSemitones(bass)
            text += if (rootPc == null || interval == null) {
                "/$bass"
            } else {
                val minorish = quality.startsWith("min") || quality.startsWith("dim") || quality == "hdim7"
                "/" + spellingOf(rootPc, minorish).names[mod12(rootPc + interval)]
            }
        }
        return text
    }

    /** Whether a stem has a pitch to transpose: everything but drums. */
    fun isPitchedStem(name: String): Boolean = !Regex("^drums?$", RegexOption.IGNORE_CASE).matches(name)

    fun clampSemitones(semitones: Double): Int = semitones.roundToInt().coerceIn(MIN_SEMITONES, MAX_SEMITONES)

    /** "+2", "−3" (a real minus sign), "0". */
    fun formatSemitones(semitones: Int): String = when {
        semitones > 0 -> "+$semitones"
        semitones < 0 -> "−${abs(semitones)}"
        else -> "0"
    }
}
