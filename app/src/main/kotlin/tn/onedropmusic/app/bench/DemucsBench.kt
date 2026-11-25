package tn.onedropmusic.app.bench

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.channels.FileChannel
import kotlin.math.log10

/**
 * Phase 0 spike: htdemucs' core (tools/demucs/export_htdemucs.py) in ONNX Runtime on the phone.
 *
 * Needs, in the app's files folder (/sdcard/Android/data/tn.onedropmusic.app/files/), pushed with
 * tools/demucs/push_to_phone.sh: htdemucs_fp16w.onnx and the check_*.f32 files that
 * tools/demucs/make_check.py writes (one real segment, with the output the PC computed).
 *
 * 1. Checks the phone computes the same thing as the PC (SNR, in dB).
 * 2. Times as many segments as a 4-minute song has (240 s / 7.02 s = 34), watching heat and memory.
 */
class DemucsBench(private val context: Context, private val log: (String) -> Unit) {
    private val dir = context.getExternalFilesDir(null)!!

    enum class Mode { CPU_BIG_CORES, CPU_ALL_CORES, XNNPACK_BIG_CORES }

    fun run(mode: Mode, segments: Int = SONG_SEGMENTS) {
        val model = File(dir, "htdemucs_fp16w.onnx")
        val names = listOf("mix", "mag", "spec", "wave")
        val missing = (listOf(model) + names.map { File(dir, "check_$it.f32") }).filterNot { it.exists() }
        if (missing.isNotEmpty()) {
            log("Missing in ${dir.absolutePath}: ${missing.joinToString { it.name }}\nRun tools/demucs/push_to_phone.sh on the PC.")
            return
        }
        val threads = when (mode) {
            Mode.CPU_ALL_CORES -> Runtime.getRuntime().availableProcessors()
            else -> DeviceInfo.bigCores()
        }
        log("— Demucs, $mode, $threads threads —")
        log(DeviceInfo.state(context))

        val env = OrtEnvironment.getEnvironment()
        val options = OrtSession.SessionOptions().apply {
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            // Measured on the PC (tools/demucs/memory.py): the arena keeps every allocation's peak
            // (one segment: 3.7 GB with it, 1.9 GB without); the memory pattern adds a little more.
            setCPUArenaAllocator(false)
            setMemoryPatternOptimization(false)
            if (mode == Mode.XNNPACK_BIG_CORES) {
                addXnnpack(mapOf("intra_op_num_threads" to threads.toString()))
                setIntraOpNumThreads(1)
            } else {
                setIntraOpNumThreads(threads)
            }
        }
        var t = System.nanoTime()
        env.createSession(model.absolutePath, options).use { session ->
            log("model loaded in ${secondsSince(t)} s; ${DeviceInfo.state(context)}")

            val mix = map(File(dir, "check_mix.f32"))
            val mag = map(File(dir, "check_mag.f32"))
            val inputs = mapOf(
                "mix" to OnnxTensor.createTensor(env, mix, longArrayOf(1, 2, SEGMENT)),
                "mag" to OnnxTensor.createTensor(env, mag, longArrayOf(1, 4, 2048, FRAMES)),
            )

            // 1. Same result as the PC?
            t = System.nanoTime()
            session.run(inputs).use { out ->
                val first = secondsSince(t)
                val spec = (out[0] as OnnxTensor).floatBuffer
                val wave = (out[1] as OnnxTensor).floatBuffer
                log(
                    "first segment ${first} s; vs PC: spectrogram SNR ${"%.1f".format(snr(map(File(dir, "check_spec.f32")), spec))} dB, " +
                        "wave SNR ${"%.1f".format(snr(map(File(dir, "check_wave.f32")), wave))} dB (above 60 = same)"
                )
            }

            // 2. A whole song's worth.
            val start = System.nanoTime()
            val times = DoubleArray(segments)
            for (i in 0 until segments) {
                t = System.nanoTime()
                session.run(inputs).close()
                times[i] = (System.nanoTime() - t) / 1e9
                if ((i + 1) % 5 == 0 || i == segments - 1) {
                    log("  ${i + 1}/$segments: last ${"%.2f".format(times[i])} s/segment; ${DeviceInfo.state(context)}")
                }
            }
            val total = (System.nanoTime() - start) / 1e9
            log(
                "RESULT $mode: ${segments} segments in ${"%.0f".format(total)} s " +
                    "(${"%.1f".format(total / 60)} min for a 4-min song; go if ≤ 6 min), " +
                    "first 5 ${"%.2f".format(times.take(5).average())} s/seg, last 5 ${"%.2f".format(times.takeLast(5).average())} s/seg; " +
                    "peak RAM ${DeviceInfo.peakMemoryMb()} MB (go if ≤ 1536)"
            )
            inputs.values.forEach { it.close() }
        }
    }

    private fun map(file: File): FloatBuffer =
        RandomAccessFile(file, "r").channel.use { ch ->
            ch.map(FileChannel.MapMode.READ_ONLY, 0, ch.size()).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        }

    private fun snr(ref: FloatBuffer, est: FloatBuffer): Double {
        require(ref.remaining() == est.remaining()) { "sizes differ: ${ref.remaining()} vs ${est.remaining()}" }
        var signal = 0.0
        var noise = 0.0
        for (i in 0 until ref.remaining()) {
            val r = ref.get(i).toDouble()
            val d = r - est.get(i)
            signal += r * r
            noise += d * d
        }
        return 10 * log10(signal / maxOf(noise, 1e-20))
    }

    private fun secondsSince(t: Long) = "%.2f".format((System.nanoTime() - t) / 1e9)

    companion object {
        const val SEGMENT = 343980L
        const val FRAMES = 336L
        const val SONG_SEGMENTS = 34
    }
}
