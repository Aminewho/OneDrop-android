package tn.onedropmusic.app.separate

import android.content.Context
import java.io.File

/**
 * The models the separation needs, not in the APK (they'd make it 100 MB larger): htdemucs in two
 * parts (tools/demucs/split.py: 77 + 14 MB) and the chord recognizer (tools/chords: 9.6 MB).
 * In the app's files folder. For now they're copied there with tools/demucs/push_models.sh; the
 * app will download them on first use.
 */
class Models(context: Context) {
    val dir: File = File(context.getExternalFilesDir(null), "models").apply { mkdirs() }

    class Files(val part0: File, val part1: File, val chords: File)

    val files = Files(File(dir, "htdemucs_part0.onnx"), File(dir, "htdemucs_part1.onnx"), File(dir, "chordnet.onnx"))

    /** The files that are missing, by name; empty when everything is there. */
    fun missing(): List<String> = listOf(files.part0, files.part1, files.chords).filter { !it.isFile || it.length() == 0L }.map { it.name }
}
