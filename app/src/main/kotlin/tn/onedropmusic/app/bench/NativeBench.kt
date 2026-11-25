package tn.onedropmusic.app.bench

/** The C++ side of the spike (src/main/cpp/bench/). */
object NativeBench {
    init {
        System.loadLibrary("onedrop_core")
    }

    external fun playerOffline(seconds: Double, rate: Float, semitones: Float): String
    external fun playerLive(seconds: Double, rate: Float, semitones: Float): String
}
