package tn.onedropmusic.app.metronome

/** The metronome's engine (src/main/cpp/audio/metronome.h). One per process, never destroyed. */
internal object NativeMetronome {
    init {
        System.loadLibrary("onedrop_core")
    }

    @JvmStatic external fun nativeCreate(): Long
    @JvmStatic external fun nativeStart(handle: Long): Boolean
    @JvmStatic external fun nativeStop(handle: Long)
    @JvmStatic external fun nativeSetBpm(handle: Long, bpm: Double)
    @JvmStatic external fun nativeSetBeats(handle: Long, beats: Int)
    @JvmStatic external fun nativeSetSubdivision(handle: Long, subdivision: Int)
    @JvmStatic external fun nativeSetLevel(handle: Long, beat: Int, level: Int)
    @JvmStatic external fun nativeSetSound(handle: Long, sound: Int)
    @JvmStatic external fun nativeSetVolume(handle: Long, volume: Float)
    @JvmStatic external fun nativeHeardBeat(handle: Long): Int
}
