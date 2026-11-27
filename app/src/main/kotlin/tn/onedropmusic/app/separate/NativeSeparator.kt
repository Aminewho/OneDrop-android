package tn.onedropmusic.app.separate

/**
 * A song's whole native job (src/main/cpp/jni/separate_jni.cpp): the audio → six Opus stems
 * (drums, bass, other, vocals, guitar, piano) in an output folder, the BPM, the chords (lv_chordia's, as the
 * desktop), and the key's input. One per song: it loads the separation model (1.2-1.8 s, ~0.6 GB)
 * and gives it back after the separation; [close] it after [processOpus] or [processPcm].
 *
 * Both block for minutes: call them from the foreground service's worker thread.
 */
class NativeSeparator(models: Models.Files) : AutoCloseable {
    interface Listener {
        /** Segments of 7.8 s separated, after each one (every 4-8 s on a Galaxy A56). */
        fun onProgress(done: Int, total: Int)
        /** The separation is done; the chords start (10-50 s). */
        fun onChords()
    }

    /**
     * error: "" if it worked ("cancelled" after [cancel]). chordsJson: the chords as track.json keeps
     * them, null if they failed (chordsError says why: the song is still good). keyInput: the
     * separated bass + other + guitar + piano, mono at 22050 Hz, for the key when the chords say too little.
     */
    class Result(
        @JvmField val error: String,
        @JvmField val bpm: Double,
        @JvmField val chordsJson: String?,
        @JvmField val chordsError: String?,
        @JvmField val keyInput: FloatArray?,
    )

    private var handle: Long = nativeCreate(models.part0.absolutePath, models.part1.absolutePath)
    private val chordModel = models.chords.absolutePath

    /** [input]: an Ogg Opus file (YouTube's Opus, remuxed). */
    fun processOpus(input: String, outDir: String, bitrate: Int, listener: Listener): Result =
        nativeProcessOpus(handle, input, outDir, bitrate, chordModel, listener)

    /** [input]: raw interleaved 16-bit PCM, [channels] 1 or 2, at [sampleRate]. */
    fun processPcm(input: String, sampleRate: Int, channels: Int, outDir: String, bitrate: Int, listener: Listener): Result =
        nativeProcessPcm(handle, input, sampleRate, channels, outDir, bitrate, chordModel, listener)

    /** From any thread: the job stops within a segment (or between the chords' steps). */
    fun cancel() {
        if (handle != 0L) nativeCancel(handle)
    }

    override fun close() {
        if (handle != 0L) {
            nativeDestroy(handle)
            handle = 0
        }
    }

    private external fun nativeProcessOpus(handle: Long, input: String, outDir: String, bitrate: Int, chordModel: String, listener: Listener): Result
    private external fun nativeProcessPcm(handle: Long, input: String, rate: Int, channels: Int, outDir: String, bitrate: Int, chordModel: String, listener: Listener): Result
    private external fun nativeCancel(handle: Long)
    private external fun nativeDestroy(handle: Long)

    companion object {
        /** Opus per stem: the separation agent's measurements, 172-205 kb/s actual. */
        const val STEM_BITRATE = 192_000

        init {
            System.loadLibrary("onedrop_core")
        }

        @JvmStatic private external fun nativeCreate(part0: String, part1: String): Long
    }
}
