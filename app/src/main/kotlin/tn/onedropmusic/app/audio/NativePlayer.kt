package tn.onedropmusic.app.audio

import java.io.File

/**
 * The stem player (src/main/cpp/audio/player.h): Signalsmith Stretch voices on a render thread,
 * Oboe output. Thread-safe; [open] blocks while stems are decoded (call it off the main thread).
 */
class NativePlayer : AutoCloseable {
    private var handle: Long = nativeCreate()

    class Stem(val opus: File, val pcmCache: File, val pitched: Boolean, val formants: Boolean)

    /** Returns null, or what went wrong. */
    fun open(stems: List<Stem>): String? = nativeOpen(
        handle,
        stems.map { it.opus.absolutePath }.toTypedArray(),
        stems.map { it.pcmCache.absolutePath }.toTypedArray(),
        stems.map { it.pitched }.toBooleanArray(),
        stems.map { it.formants }.toBooleanArray(),
    )

    val duration: Double get() = nativeDuration(handle)
    fun peaks(stem: Int): FloatArray = nativePeaks(handle, stem)

    fun play() = nativePlay(handle)
    fun pause() = nativePause(handle)
    fun seek(seconds: Double) = nativeSeek(handle, seconds)
    fun setRate(rate: Double) = nativeSetRate(handle, rate)
    fun setSemitones(semitones: Int) = nativeSetSemitones(handle, semitones.toDouble())
    fun setLoop(enabled: Boolean, from: Double, to: Double) = nativeSetLoop(handle, enabled, from, to)
    fun setStemGain(stem: Int, gain: Float) = nativeSetStemGain(handle, stem, gain)
    fun setStemMuted(stem: Int, muted: Boolean) = nativeSetStemMuted(handle, stem, muted)
    fun setStemSolo(stem: Int, solo: Boolean) = nativeSetStemSolo(handle, stem, solo)

    /** Seconds of the song being heard now. */
    val position: Double get() = nativePosition(handle)
    val playing: Boolean get() = nativePlaying(handle)
    val stats: String get() = nativeStats(handle)

    override fun close() {
        if (handle != 0L) {
            nativeDestroy(handle)
            handle = 0
        }
    }

    private external fun nativeCreate(): Long
    private external fun nativeDestroy(handle: Long)
    private external fun nativeOpen(handle: Long, opus: Array<String>, pcm: Array<String>, pitched: BooleanArray, formants: BooleanArray): String?
    private external fun nativeDuration(handle: Long): Double
    private external fun nativePeaks(handle: Long, stem: Int): FloatArray
    private external fun nativePlay(handle: Long)
    private external fun nativePause(handle: Long)
    private external fun nativeSeek(handle: Long, seconds: Double)
    private external fun nativeSetRate(handle: Long, rate: Double)
    private external fun nativeSetSemitones(handle: Long, semitones: Double)
    private external fun nativeSetLoop(handle: Long, enabled: Boolean, from: Double, to: Double)
    private external fun nativeSetStemGain(handle: Long, stem: Int, gain: Float)
    private external fun nativeSetStemMuted(handle: Long, stem: Int, muted: Boolean)
    private external fun nativeSetStemSolo(handle: Long, stem: Int, solo: Boolean)
    private external fun nativePosition(handle: Long): Double
    private external fun nativePlaying(handle: Long): Boolean
    private external fun nativeStats(handle: Long): String

    companion object {
        init {
            System.loadLibrary("onedrop_core")
        }
    }
}
