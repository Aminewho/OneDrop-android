package tn.onedropmusic.app.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tn.onedropmusic.app.music.Transpose.Spelling

/** The desktop's lib/transpose.test.ts, case for case. */
class TransposeTest {
    private val major = listOf("C", "Db", "D", "Eb", "E", "F", "F#", "G", "Ab", "A", "Bb", "B")
    private val minor = listOf("C", "C#", "D", "Eb", "E", "F", "F#", "G", "G#", "A", "Bb", "B")

    @Test fun transposeKeyNamesKeysAsTheBackend() {
        assertEquals("F minor", Transpose.transposeKey("Eb minor", 2))
        assertEquals("Db major", Transpose.transposeKey("C major", 1))
        assertEquals("F# major", Transpose.transposeKey("C major", 6))
        assertEquals("G# minor", Transpose.transposeKey("A minor", -1))
        assertEquals("G major", Transpose.transposeKey("G major", -12))
    }

    @Test fun transposeKeyReadsSharpsAndKeepsOctaves() {
        assertEquals("D# major", Transpose.transposeKey("D# major", 0))
        assertEquals("D# major", Transpose.transposeKey("D# major", 12))
        assertEquals("E major", Transpose.transposeKey("D# major", 1))
        assertEquals("B minor", Transpose.transposeKey("A# minor", 1))
    }

    @Test fun transposeKeyGoesRoundAll24KeysAndBack() {
        for ((names, mode) in listOf(major to "major", minor to "minor")) {
            names.forEachIndexed { pc, name ->
                for (s in -12..12) {
                    val moved = Transpose.transposeKey("$name $mode", s)
                    assertEquals("${names[((pc + s) % 12 + 12) % 12]} $mode", moved)
                    assertEquals("$name $mode", Transpose.transposeKey(moved, -s))
                }
            }
        }
    }

    @Test fun transposeKeyLeavesNonKeysAlone() {
        for (text in listOf("", "unknown", "H major", "C dorian", "Cmaj")) assertEquals(text, Transpose.transposeKey(text, 3))
    }

    @Test fun keySpellingFollowsTheSignature() {
        assertEquals(Spelling.FLATS, Transpose.keySpelling("Eb minor"))
        assertEquals(Spelling.FLATS, Transpose.keySpelling("F major"))
        assertEquals(Spelling.FLATS, Transpose.keySpelling("D minor"))
        assertEquals(Spelling.SHARPS, Transpose.keySpelling("E major"))
        assertEquals(Spelling.SHARPS, Transpose.keySpelling("C# minor"))
        assertEquals(Spelling.MIXED, Transpose.keySpelling("C major"))
        assertEquals(Spelling.MIXED, Transpose.keySpelling("A minor"))
        assertEquals(Spelling.MIXED, Transpose.keySpelling("nonsense"))
    }

    @Test fun transposeChordMovesTheRootOnly() {
        assertEquals("A:maj", Transpose.transposeChord("G:maj", 2, Spelling.SHARPS))
        assertEquals("C:min7", Transpose.transposeChord("B:min7", 1, Spelling.MIXED))
        assertEquals("D:maj/3", Transpose.transposeChord("C:maj/3", 2, Spelling.SHARPS))
        assertEquals("C:sus4(b7)", Transpose.transposeChord("Bb:sus4(b7)", 2, Spelling.MIXED))
        assertEquals("G:min/b3", Transpose.transposeChord("A:min/b3", -2, Spelling.SHARPS))
    }

    @Test fun transposeChordSpellsAsTheKeySays() {
        assertEquals("C#:maj", Transpose.transposeChord("C:maj", 1, Spelling.SHARPS))
        assertEquals("Db:maj", Transpose.transposeChord("C:maj", 1, Spelling.FLATS))
        assertEquals("Eb:maj", Transpose.transposeChord("C:maj", 3, Spelling.MIXED))
    }

    @Test fun transposeChordLeavesSpecialLabelsAlone() {
        assertEquals("N", Transpose.transposeChord("N", 3))
        assertEquals("X", Transpose.transposeChord("X", 3))
        assertEquals("", Transpose.transposeChord("", 3))
        assertEquals("garbage", Transpose.transposeChord("garbage", 3))
        assertEquals("G#:min", Transpose.transposeChord("G#:min", 0, Spelling.FLATS))
        assertEquals("G#:min", Transpose.transposeChord("G#:min", 12, Spelling.FLATS))
    }

    @Test fun transposeChordWrapsTheOctave() {
        assertEquals("C:maj", Transpose.transposeChord("B:maj", 13, Spelling.MIXED))
        assertEquals("B:maj", Transpose.transposeChord("C:maj", -13, Spelling.MIXED))
    }

    @Test fun formatChordWritesAChart() {
        assertEquals("G", Transpose.formatChord("G:maj"))
        assertEquals("Bm7", Transpose.formatChord("B:min7"))
        assertEquals("Bm", Transpose.formatChord("B:min"))
        assertEquals("Cmaj7", Transpose.formatChord("C:maj7"))
        assertEquals("D7", Transpose.formatChord("D:7"))
        assertEquals("Bm7♭5", Transpose.formatChord("B:hdim7"))
        assertEquals("G7sus4", Transpose.formatChord("G:sus4(b7)"))
        assertEquals("Edim", Transpose.formatChord("E:dim"))
    }

    @Test fun formatChordSpellsTheBass() {
        assertEquals("C/E", Transpose.formatChord("C:maj/3"))
        assertEquals("Am/C", Transpose.formatChord("A:min/b3"))
        assertEquals("D/C", Transpose.formatChord("D:maj/b7"))
        assertEquals("A/C#", Transpose.formatChord("A:maj/3"))
        assertEquals("Fm/Ab", Transpose.formatChord("F:min/b3"))
        assertEquals("Eb/Bb", Transpose.formatChord("Eb:maj/5"))
        assertEquals("C/x", Transpose.formatChord("C:maj/x"))
    }

    @Test fun formatChordShowsNoChordAsADash() {
        assertEquals("–", Transpose.formatChord("N"))
        assertEquals("–", Transpose.formatChord("X"))
        assertEquals("–", Transpose.formatChord(""))
    }

    @Test fun helpers() {
        assertTrue(Transpose.isPitchedStem("vocals"))
        assertTrue(Transpose.isPitchedStem("bass"))
        assertTrue(Transpose.isPitchedStem("other"))
        assertFalse(Transpose.isPitchedStem("drums"))
        assertFalse(Transpose.isPitchedStem("Drum"))
        assertEquals(12, Transpose.clampSemitones(13.0))
        assertEquals(-12, Transpose.clampSemitones(-20.0))
        assertEquals(2, Transpose.clampSemitones(2.4))
        assertEquals("+2", Transpose.formatSemitones(2))
        assertEquals("−3", Transpose.formatSemitones(-3))
        assertEquals("0", Transpose.formatSemitones(0))
        assertEquals(Transpose.noteClass("C#"), Transpose.noteClass("Db"))
        assertEquals(0, Transpose.noteClass("B#"))
        assertEquals(11, Transpose.noteClass("Cb"))
        assertNull(Transpose.noteClass("H"))
    }
}
