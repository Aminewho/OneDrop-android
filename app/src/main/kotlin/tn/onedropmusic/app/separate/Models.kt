package tn.onedropmusic.app.separate

import android.content.Context
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * The models the separation needs, not in the APK (they'd make it 70 MB larger): htdemucs_6s in two
 * parts (tools/demucs/split.py) and the chord recognizer (tools/chords). Downloaded once, on the
 * first separation, from their own release of the public OneDrop-releases repository (a
 * pre-release, never "latest": the desktop's helper reads that repo's latest release), and checked
 * against the sizes and SHA-256 below: a file that doesn't match is never used. The models won't
 * change (the user's decision), so these are fixed.
 */
class Models(context: Context) {
    val dir: File = File(context.getExternalFilesDir(null), "models").apply { mkdirs() }

    class Model(val name: String, val size: Long, val sha256: String)

    class Files(val part0: File, val part1: File, val chords: File)

    val files = Files(File(dir, PART0.name), File(dir, PART1.name), File(dir, CHORDS.name))

    /** The models not there yet (or not complete), by name. */
    fun missing(): List<Model> = ALL.filter { File(dir, it.name).length() != it.size }

    /**
     * Downloads what's missing; [onProgress] gets 0..1 over everything to download; [cancelled]
     * stops it (throws). A file is written as .part, checked, then renamed.
     */
    fun download(onProgress: (Float) -> Unit, cancelled: () -> Boolean) {
        val todo = missing()
        val total = todo.sumOf { it.size }.toFloat()
        var done = 0L
        for (model in todo) {
            val part = File(dir, model.name + ".part")
            val digest = MessageDigest.getInstance("SHA-256")
            val connection = URL(BASE_URL + model.name).openConnection() as HttpURLConnection
            connection.connectTimeout = 20_000
            connection.readTimeout = 30_000
            try {
                if (connection.responseCode != 200) throw IOException("model download: HTTP ${connection.responseCode}")
                connection.inputStream.use { input ->
                    part.outputStream().use { output ->
                        val buffer = ByteArray(1 shl 16)
                        var lastReported = 0L
                        while (true) {
                            if (cancelled()) throw IOException("cancelled")
                            val n = input.read(buffer)
                            if (n < 0) break
                            output.write(buffer, 0, n)
                            digest.update(buffer, 0, n)
                            done += n
                            if (done - lastReported > 512 * 1024) {
                                lastReported = done
                                onProgress(done / total)
                            }
                        }
                    }
                }
            } finally {
                connection.disconnect()
            }
            val hash = digest.digest().joinToString("") { "%02x".format(it) }
            if (part.length() != model.size || hash != model.sha256) {
                part.delete()
                throw IOException("the downloaded ${model.name} isn't the expected file")
            }
            val target = File(dir, model.name)
            target.delete()
            if (!part.renameTo(target)) throw IOException("can't save ${model.name}")
        }
        onProgress(1f)
    }

    companion object {
        // 6 stems (htdemucs_6s, the user's choice on 2026-11-27; the 4-stem android-models-v1 is no longer used).
        private const val BASE_URL = "https://github.com/Aminewho/OneDrop-releases/releases/download/android-models-6s/"
        val PART0 = Model("htdemucs_6s_part0.onnx", 46_369_045, "115e87a99eec990c0179a4841e9783d6358dbcdbf621e66b4ba738c09a8330a7")
        val PART1 = Model("htdemucs_6s_part1.onnx", 13_864_888, "2f0133954bc238098bc254d31acfa3c8872feb4b1779bce7e0209af7808a6821")
        val CHORDS = Model("chordnet.onnx", 9_572_976, "2e57c1e8678734140f5291cf1e648c89e8e5f1dc54d0d6be24a606e3918ed21e")
        val ALL = listOf(PART0, PART1, CHORDS)
        val TOTAL_MB: Long get() = ALL.sumOf { it.size } / 1_000_000
    }
}
