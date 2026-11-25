package tn.onedropmusic.app.bench

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Phase 0 spike: yt-dlp inside the app (Chaquopy), then Android's own decoder on what it downloads
 * (the app has no ffmpeg).
 */
class YtdlpBench(private val context: Context, private val log: (String) -> Unit) {

    /** False only for the emulator on a PC whose antivirus re-signs HTTPS. */
    var verifyCertificates = true

    fun run(query: String = "Beethoven Fur Elise piano") {
        log("— yt-dlp —" + if (verifyCertificates) "" else " (certificates NOT checked: test mode)")
        var t = System.nanoTime()
        if (!Python.isStarted()) Python.start(AndroidPlatform(context))
        val yt = Python.getInstance().getModule("onedrop_yt")
        log("Python started and yt-dlp ${yt.callAttr("version")} imported in ${since(t)} s; peak RAM ${DeviceInfo.peakMemoryMb()} MB")

        t = System.nanoTime()
        val results = JSONArray(yt.callAttr("search", query, 5, verifyCertificates).toString())
        log("search \"$query\": ${results.length()} results in ${since(t)} s")
        for (i in 0 until results.length()) {
            val r = results.getJSONObject(i)
            log("  ${r.optString("videoId")}  ${r.optString("title")}  (${r.optInt("duration")} s)")
        }
        if (results.length() == 0) return
        val first = results.getJSONObject(0)

        val dir = File(context.cacheDir, "downloads").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        t = System.nanoTime()
        var lastLogged = -1
        val progress = { p: Double ->
            val step = (p / 25).toInt()
            if (step > lastLogged) {
                lastLogged = step
                log("  download ${p.toInt()} %")
            }
        }
        val info = JSONObject(yt.callAttr("download", first.getString("videoId"), dir.absolutePath, ProgressCallback(progress), verifyCertificates).toString())
        val file = File(info.getString("path"))
        log(
            "downloaded ${file.name}: ${file.length() / 1024} KB, ${info.optString("acodec")} ${info.optDouble("abr").toInt()} kb/s, " +
                "${info.optInt("duration")} s, in ${since(t)} s"
        )
        decode(file)
    }

    /** Decodes the whole file with MediaCodec, as the app will before separation. */
    private fun decode(file: File) {
        val t = System.nanoTime()
        val extractor = MediaExtractor().apply { setDataSource(file.absolutePath) }
        val track = (0 until extractor.trackCount).first {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("audio/")
        }
        extractor.selectTrack(track)
        val format = extractor.getTrackFormat(track)
        val mime = format.getString(MediaFormat.KEY_MIME)!!
        val codec = MediaCodec.createDecoderByType(mime)
        val codecName = codec.name
        codec.configure(format, null, null, 0)
        codec.start()
        val info = MediaCodec.BufferInfo()
        var inputDone = false
        var bytes = 0L
        var outFormat = format
        while (true) {
            // Feed every free input buffer without waiting; wait (briefly) only for output.
            while (!inputDone) {
                val i = codec.dequeueInputBuffer(0)
                if (i < 0) break
                val n = extractor.readSampleData(codec.getInputBuffer(i)!!, 0)
                if (n < 0) {
                    codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    inputDone = true
                } else {
                    codec.queueInputBuffer(i, 0, n, extractor.sampleTime, 0)
                    extractor.advance()
                }
            }
            val o = codec.dequeueOutputBuffer(info, 1_000)
            if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) outFormat = codec.outputFormat
            if (o >= 0) {
                bytes += info.size
                codec.releaseOutputBuffer(o, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
        }
        codec.stop()
        codec.release()
        extractor.release()
        val rate = outFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        val channels = outFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        val seconds = bytes / 2.0 / channels / rate
        log("decoded $mime with $codecName: ${"%.1f".format(seconds)} s at $rate Hz, $channels ch, in ${since(t)} s")
    }

    private fun since(t: Long) = "%.2f".format((System.nanoTime() - t) / 1e9)

    /** Called from Python: `progress.invoke(percent)`. */
    class ProgressCallback(private val f: (Double) -> Unit) {
        fun invoke(percent: Double) = f(percent)
    }
}
