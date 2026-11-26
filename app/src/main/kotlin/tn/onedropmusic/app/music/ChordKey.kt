package tn.onedropmusic.app.music

import tn.onedropmusic.app.library.Chord

/**
 * A song's key from its recognized chords: a port of the desktop's ChordKey.java (keep in sync).
 * KeyDetector reads the key from the audio's spectrum instead, and overtones pull it towards
 * major: on 11 songs of a real library it got 1 key right (Superstition came out "D# major"), this
 * got all 10 whose key was known for sure.
 *
 * Each chord's tones are added up by duration (root first, then third, fifth, seventh), and the
 * result is compared with Temperley's major and minor key profiles. The chord heard longest also
 * counts for its own key: a song that sits on Eb7 for minutes is in Eb, not in Ab, whose dominant
 * Eb7 also is.
 */
object ChordKey {
    // How keys are usually written: Eb rather than D#, but F# and C# minor.
    private val MAJOR_NAMES = listOf("C", "Db", "D", "Eb", "E", "F", "F#", "G", "Ab", "A", "Bb", "B")
    private val MINOR_NAMES = listOf("C", "C#", "D", "Eb", "E", "F", "F#", "G", "G#", "A", "Bb", "B")

    // Semitones above the root, in lv-chordia's quality names.
    private val QUALITIES: Map<String, IntArray> = mapOf(
        "maj" to intArrayOf(0, 4, 7), "min" to intArrayOf(0, 3, 7),
        "7" to intArrayOf(0, 4, 7, 10), "maj7" to intArrayOf(0, 4, 7, 11),
        "min7" to intArrayOf(0, 3, 7, 10), "9" to intArrayOf(0, 4, 7, 10, 2),
        "11" to intArrayOf(0, 4, 7, 10, 5), "13" to intArrayOf(0, 4, 7, 10, 9),
        "maj9" to intArrayOf(0, 4, 7, 11, 2), "min9" to intArrayOf(0, 3, 7, 10, 2),
        "min11" to intArrayOf(0, 3, 7, 10, 5), "maj6" to intArrayOf(0, 4, 7, 9),
        "min6" to intArrayOf(0, 3, 7, 9), "6" to intArrayOf(0, 4, 7, 9),
        "dim" to intArrayOf(0, 3, 6), "dim7" to intArrayOf(0, 3, 6, 9),
        "hdim7" to intArrayOf(0, 3, 6, 10), "aug" to intArrayOf(0, 4, 8),
        "sus2" to intArrayOf(0, 2, 7), "sus4" to intArrayOf(0, 5, 7),
        "7sus4" to intArrayOf(0, 5, 7, 10), "minmaj7" to intArrayOf(0, 3, 7, 11),
        "5" to intArrayOf(0, 7), "1" to intArrayOf(0),
    )

    // Root, third, fifth, seventh, then any extension.
    private val TONE_WEIGHTS = doubleArrayOf(1.0, 0.8, 0.8, 0.5, 0.3)

    // Temperley (2007), rooted at C. On the test library they beat Krumhansl-Kessler's, which
    // mistook a ii-V song in Eb for Ab.
    private val MAJOR_PROFILE = doubleArrayOf(5.0, 2.0, 3.5, 2.0, 4.5, 4.0, 2.0, 4.5, 2.0, 3.5, 1.5, 4.0)
    private val MINOR_PROFILE = doubleArrayOf(5.0, 2.0, 3.5, 4.5, 2.0, 4.0, 2.0, 4.5, 3.5, 2.0, 1.5, 4.0)

    // How much the share of time spent on a key's own tonic chord adds to its score.
    const val TONIC_BONUS = 0.5

    // Below this much harmony (chords other than "N"), no key is given.
    const val MIN_SECONDS = 10.0

    private val BRACKETS = Regex("""\(.*\)""")

    /** E.g. "Eb minor", or null when the chords say too little. */
    fun fromChords(chords: List<Chord>): String? {
        val chroma = DoubleArray(12)
        val onMajorRoot = DoubleArray(12) // time on a major or dominant chord, by root
        val onMinorRoot = DoubleArray(12)
        var total = 0.0
        for (chord in chords) {
            val tones = Tones.parse(chord.label)
            val seconds = chord.end - chord.start
            if (tones == null || !(seconds > 0)) continue
            total += seconds
            for (i in tones.intervals.indices) {
                chroma[(tones.root + tones.intervals[i]) % 12] += seconds * TONE_WEIGHTS[minOf(i, TONE_WEIGHTS.size - 1)]
            }
            val onRoot = if (tones.minor) onMinorRoot else onMajorRoot
            onRoot[tones.root] += seconds
        }
        if (total < MIN_SECONDS) return null

        var best = Double.NEGATIVE_INFINITY
        var key: String? = null
        for (tonic in 0 until 12) {
            val major = correlation(chroma, rotate(MAJOR_PROFILE, tonic)) + TONIC_BONUS * onMajorRoot[tonic] / total
            val minor = correlation(chroma, rotate(MINOR_PROFILE, tonic)) + TONIC_BONUS * onMinorRoot[tonic] / total
            if (major > best) {
                best = major
                key = "${MAJOR_NAMES[tonic]} major"
            }
            if (minor > best) {
                best = minor
                key = "${MINOR_NAMES[tonic]} minor"
            }
        }
        return key
    }

    /** One lv-chordia label's tones: "Eb:min7", "F:maj/3" (the bass is ignored); null for "N", "X" or unreadable. */
    class Tones(val root: Int, val intervals: IntArray, val minor: Boolean) {
        companion object {
            fun parse(label: String?): Tones? {
                if (label == null || label == "N" || label == "X") return null
                val head = label.split("/", limit = 2)[0]
                val colon = head.indexOf(':')
                val root = Transpose.noteClass(if (colon < 0) head else head.substring(0, colon)) ?: return null
                val quality = if (colon < 0) "maj" else head.substring(colon + 1).replace(BRACKETS, "")
                val minor = quality.startsWith("min") || quality.startsWith("dim") || quality == "hdim7"
                val intervals = QUALITIES[quality] ?: QUALITIES.getValue(if (minor) "min" else "maj")
                return Tones(root, intervals, minor)
            }
        }
    }

    private fun rotate(profile: DoubleArray, tonic: Int) = DoubleArray(12) { i -> profile[((i - tonic) % 12 + 12) % 12] }

    /** Pearson correlation of two 12-value vectors. */
    private fun correlation(a: DoubleArray, b: DoubleArray): Double {
        var meanA = 0.0
        var meanB = 0.0
        for (i in 0 until 12) {
            meanA += a[i] / 12
            meanB += b[i] / 12
        }
        var num = 0.0
        var sumA = 0.0
        var sumB = 0.0
        for (i in 0 until 12) {
            num += (a[i] - meanA) * (b[i] - meanB)
            sumA += (a[i] - meanA) * (a[i] - meanA)
            sumB += (b[i] - meanB) * (b[i] - meanB)
        }
        return if (sumA == 0.0 || sumB == 0.0) 0.0 else num / Math.sqrt(sumA * sumB)
    }
}
