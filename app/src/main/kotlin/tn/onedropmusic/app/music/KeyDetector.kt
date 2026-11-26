package tn.onedropmusic.app.music

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The key from the audio itself, for when the chords say too little (ChordKey gives null): a port
 * of the desktop's KeyDetector.java (keep in sync). Overtones pull it towards major, so it is only
 * the fallback.
 *
 * Standard chroma + Krumhansl-Schmuckler key-finding:
 *  1. The first 90 s, mono.
 *  2. Hann-windowed FFTs (8192 points, half overlapping), each bin between 65 and 4000 Hz added,
 *     by magnitude, to its nearest pitch class: one 12-value chroma vector.
 *  3. Correlated with the 24 Krumhansl-Kessler major/minor key profiles; the best wins.
 *
 * Keys are named with sharps ("D# major"), as the desktop's KeyDetector names them (Transpose
 * reads both spellings). The desktop analyzes its 44.1 kHz mix; at another sample rate the
 * FFT's bins fall elsewhere, so the result can differ a little.
 */
object KeyDetector {
    private const val ANALYSIS_SECONDS = 90
    private const val FFT_SIZE = 8192 // power of 2
    private const val HOP_SIZE = FFT_SIZE / 2
    private const val MIN_FREQ_HZ = 65.0 // ~C2
    private const val MAX_FREQ_HZ = 4000.0 // ~B7

    private val PITCH_CLASSES = listOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")

    // Krumhansl-Kessler key profiles (rooted at C)
    private val MAJOR_PROFILE = doubleArrayOf(6.35, 2.23, 3.48, 2.33, 4.38, 4.09, 2.52, 5.19, 2.39, 3.66, 2.29, 2.88)
    private val MINOR_PROFILE = doubleArrayOf(6.33, 2.68, 3.52, 5.38, 2.60, 3.53, 2.54, 4.75, 3.98, 2.69, 3.34, 3.17)

    /** E.g. "A minor" / "C major" from mono samples (any scale), or null when there are too few of them. */
    fun detect(samples: FloatArray, sampleRate: Int): String? {
        if (sampleRate <= 0) return null
        val count = minOf(samples.size.toLong(), sampleRate.toLong() * ANALYSIS_SECONDS).toInt()
        if (count < FFT_SIZE) return null
        return bestKeyMatch(computeChroma(samples, count, sampleRate.toDouble()))
    }

    private fun computeChroma(samples: FloatArray, count: Int, sampleRate: Double): DoubleArray {
        val chroma = DoubleArray(12)
        val window = hannWindow(FFT_SIZE)
        val re = DoubleArray(FFT_SIZE)
        val im = DoubleArray(FFT_SIZE)
        var start = 0
        while (start + FFT_SIZE <= count) {
            for (i in 0 until FFT_SIZE) {
                re[i] = samples[start + i] * window[i]
                im[i] = 0.0
            }
            fft(re, im)
            // Only the first half (real signal: symmetric spectrum).
            for (bin in 1 until FFT_SIZE / 2) {
                val freq = bin * sampleRate / FFT_SIZE
                if (freq < MIN_FREQ_HZ || freq > MAX_FREQ_HZ) continue
                chroma[freqToPitchClass(freq)] += hypot(re[bin], im[bin])
            }
            start += HOP_SIZE
        }
        normalize(chroma)
        return chroma
    }

    private fun freqToPitchClass(freq: Double): Int {
        // MIDI note number relative to A4 = 440 Hz (note 69), then mod 12 shifted so 0 = C.
        val midiNote = 69 + 12 * (ln(freq / 440.0) / ln(2.0))
        val rounded = Math.round(midiNote) // as Java's Math.round: half up
        return (((rounded - 60) % 12 + 12) % 12).toInt()
    }

    private fun normalize(v: DoubleArray) {
        val sum = v.sum()
        if (sum <= 0) return
        for (i in v.indices) v[i] /= sum
    }

    private fun bestKeyMatch(chroma: DoubleArray): String {
        var bestScore = -Double.MAX_VALUE
        var bestRoot = 0
        var bestIsMajor = true
        for (root in 0 until 12) {
            val majorScore = correlate(chroma, rotate(MAJOR_PROFILE, root))
            val minorScore = correlate(chroma, rotate(MINOR_PROFILE, root))
            if (majorScore > bestScore) {
                bestScore = majorScore; bestRoot = root; bestIsMajor = true
            }
            if (minorScore > bestScore) {
                bestScore = minorScore; bestRoot = root; bestIsMajor = false
            }
        }
        return PITCH_CLASSES[bestRoot] + if (bestIsMajor) " major" else " minor"
    }

    private fun rotate(profile: DoubleArray, shift: Int) = DoubleArray(12) { i -> profile[((i - shift) % 12 + 12) % 12] }

    /** Pearson correlation coefficient between two equal-length vectors. */
    private fun correlate(a: DoubleArray, b: DoubleArray): Double {
        val meanA = a.average()
        val meanB = b.average()
        var num = 0.0
        var denomA = 0.0
        var denomB = 0.0
        for (i in a.indices) {
            val da = a[i] - meanA
            val db = b[i] - meanB
            num += da * db
            denomA += da * da
            denomB += db * db
        }
        val denom = sqrt(denomA * denomB)
        return if (denom == 0.0) 0.0 else num / denom
    }

    // The desktop's window: symmetric (n - 1 in the denominator).
    private fun hannWindow(size: Int) = DoubleArray(size) { i -> 0.5 - 0.5 * cos(2 * PI * i / (size - 1)) }

    /** In-place iterative radix-2 Cooley-Tukey FFT; `re`/`im` length must be a power of 2. */
    private fun fft(re: DoubleArray, im: DoubleArray) {
        val n = re.size
        // Bit-reversal permutation
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                var t = re[i]; re[i] = re[j]; re[j] = t
                t = im[i]; im[i] = im[j]; im[j] = t
            }
        }
        var len = 2
        while (len <= n) {
            val angle = -2 * PI / len
            val wReal = cos(angle)
            val wImag = sin(angle)
            val half = len / 2
            var i = 0
            while (i < n) {
                var curReal = 1.0
                var curImag = 0.0
                for (k in 0 until half) {
                    val uRe = re[i + k]
                    val uIm = im[i + k]
                    val vRe = re[i + k + half] * curReal - im[i + k + half] * curImag
                    val vIm = re[i + k + half] * curImag + im[i + k + half] * curReal
                    re[i + k] = uRe + vRe
                    im[i + k] = uIm + vIm
                    re[i + k + half] = uRe - vRe
                    im[i + k + half] = uIm - vIm
                    val nextReal = curReal * wReal - curImag * wImag
                    val nextImag = curReal * wImag + curImag * wReal
                    curReal = nextReal
                    curImag = nextImag
                }
                i += len
            }
            len = len shl 1
        }
    }
}
