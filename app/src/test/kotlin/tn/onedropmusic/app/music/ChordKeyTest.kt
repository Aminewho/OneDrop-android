package tn.onedropmusic.app.music

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tn.onedropmusic.app.library.Chord
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.sin

/**
 * The desktop's ChordKeyTest.java, case for case: chord sequences shaped like real songs' (the main
 * chords of a real library, by time spent on each), in lv-chordia's labels. Then KeyDetector on
 * synthetic cadences.
 */
class ChordKeyTest {

    // label, seconds, label, seconds... played one after the other (times rounded to 2 decimals,
    // as lv-chordia's JSON has them).
    private fun chords(vararg labelsAndSeconds: Any): List<Chord> {
        val out = mutableListOf<Chord>()
        var at = 0.0
        var i = 0
        while (i < labelsAndSeconds.size) {
            val seconds = (labelsAndSeconds[i + 1] as Number).toDouble()
            out += Chord(Math.round(at * 100) / 100.0, Math.round((at + seconds) * 100) / 100.0, labelsAndSeconds[i] as String)
            at += seconds
            i += 2
        }
        return out
    }

    @Test fun aMinorVampWithItsDominantsIsMinor() {
        // Superstition: what the audio-based detector called "D# major".
        assertEquals("Eb minor", ChordKey.fromChords(chords("Eb:min", 123, "Eb:min7", 95, "N", 15, "Ab:7", 14, "Bb:7", 10, "Eb:7", 4)))
    }

    @Test fun aMajorSongWithAFlatSeventhChordStaysMajor() {
        // Hey Jude, outro included.
        assertEquals("F major", ChordKey.fromChords(chords("F:maj", 189, "Bb:maj", 77, "Eb:maj", 60, "N", 57, "C:7", 32, "C:maj", 25)))
    }

    @Test fun aBluesIsInTheKeyOfItsFirstChord() {
        assertEquals("Bb major", ChordKey.fromChords(chords("Bb:7", 302, "Eb:7", 101, "F:7", 41, "Ab:7", 36, "G:min7", 28, "C:min7", 27)))
    }

    @Test fun aDominantVampIsInItsOwnKeyNotAFourthAbove() {
        assertEquals("Eb major", ChordKey.fromChords(chords("Eb:13", 244, "Ab:13", 31, "Eb:7", 15, "N", 14, "Ab:9", 7, "Ab:7", 5)))
    }

    @Test fun aDorianTuneIsMinor() {
        assertEquals("E minor", ChordKey.fromChords(chords("E:min", 139, "N", 102, "E:min7", 84, "A:maj", 20, "E:maj", 15, "G:maj", 10)))
    }

    @Test fun minorKeysAreSpelledTheUsualWay() {
        assertEquals("C# minor", ChordKey.fromChords(chords("C#:min", 60, "G#:7", 20, "F#:min", 20)))
        assertEquals("Db major", ChordKey.fromChords(chords("Db:maj", 60, "Ab:7", 20, "Gb:maj", 20)))
    }

    @Test fun basses_bracketedExtensionsAndUnknownQualitiesAreRead() {
        assertEquals(5, ChordKey.Tones.parse("F:maj/3")!!.root)
        assertTrue(ChordKey.Tones.parse("Bb:min7(11)")!!.minor)
        assertTrue(ChordKey.Tones.parse("A:minweird")!!.minor)
        assertArrayEquals(intArrayOf(0, 4, 7), ChordKey.Tones.parse("G")!!.intervals)
        assertNull(ChordKey.Tones.parse("N"))
        assertNull(ChordKey.Tones.parse("X"))
        assertNull(ChordKey.Tones.parse("H:maj"))
        assertNull(ChordKey.Tones.parse(null))
    }

    @Test fun tooLittleHarmonyGivesNoKey() {
        assertNull(ChordKey.fromChords(chords("N", 200, "C:maj", 5)))
        assertNull(ChordKey.fromChords(emptyList()))
        // Empty or backwards segments count for nothing.
        assertNull(ChordKey.fromChords(listOf(Chord(10.0, 10.0, "C:maj"), Chord(30.0, 5.0, "G:maj"))))
    }

    // ---- KeyDetector, on sine-tone triads (2 s each) at 22050 Hz

    private fun cadence(vararg triads: IntArray, sampleRate: Int = 22050): FloatArray {
        val perChord = 2 * sampleRate
        val out = FloatArray(triads.size * perChord)
        triads.forEachIndexed { c, midis ->
            for (i in 0 until perChord) {
                val t = i.toDouble() / sampleRate
                var v = 0.0
                for (m in midis) v += sin(2 * PI * 440.0 * 2.0.pow((m - 69) / 12.0) * t)
                out[c * perChord + i] = v.toFloat()
            }
        }
        return out
    }

    @Test fun keyDetectorFindsSimpleCadences() {
        // I-IV-V-I in C, i-iv-V-i in A minor, I-IV-V-I in D (checked against a NumPy copy of the algorithm).
        assertEquals("C major", KeyDetector.detect(cadence(intArrayOf(60, 64, 67), intArrayOf(65, 69, 72), intArrayOf(67, 71, 74), intArrayOf(60, 64, 67)), 22050))
        assertEquals("A minor", KeyDetector.detect(cadence(intArrayOf(57, 60, 64), intArrayOf(62, 65, 69), intArrayOf(64, 68, 71), intArrayOf(57, 60, 64)), 22050))
        assertEquals("D major", KeyDetector.detect(cadence(intArrayOf(62, 66, 69), intArrayOf(67, 71, 74), intArrayOf(69, 73, 76), intArrayOf(62, 66, 69)), 22050))
    }

    @Test fun keyDetectorNeedsOneFftOfAudio() {
        assertNull(KeyDetector.detect(FloatArray(8191), 22050))
        assertNull(KeyDetector.detect(FloatArray(100_000), 0))
    }
}
