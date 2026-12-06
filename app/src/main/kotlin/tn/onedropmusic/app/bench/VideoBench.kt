package tn.onedropmusic.app.bench

import android.content.Context
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import org.json.JSONObject
import java.io.File

/**
 * The test before practising Instagram and YouTube videos (README: "Next: practising Instagram and
 * YouTube videos"): for each link in video-urls.txt (the app's files folder, `adb push` it), yt-dlp
 * reads it with no account and downloads the formats the feature would take
 * (`python/bench_video.py`); then Android's own extractor opens each file and a decoder is looked
 * for. Go if at least 12 of 15 reels work on Wi-Fi.
 */
class VideoBench(private val context: Context, private val log: (String) -> Unit) {

    var verifyCertificates = true

    fun run() {
        val list = File(context.getExternalFilesDir(null), "video-urls.txt")
        val urls = list.takeIf { it.exists() }?.readLines()?.map { it.trim() }?.filter { it.isNotEmpty() && !it.startsWith("#") }.orEmpty()
        log("— Video links: ${urls.size} in ${list.name} —")
        if (urls.isEmpty()) return
        if (!Python.isStarted()) Python.start(AndroidPlatform(context))
        val bench = Python.getInstance().getModule("bench_video")
        val dir = File(context.cacheDir, "video-test").apply { mkdirs() }
        val decoders = MediaCodecList(MediaCodecList.REGULAR_CODECS)

        val passed = mutableMapOf<String, Int>()
        val tried = mutableMapOf<String, Int>()
        urls.forEachIndexed { i, url ->
            if (i > 0) Thread.sleep(PAUSE_MS)  // one link at a time, as a person would
            dir.listFiles()?.forEach { it.delete() }
            val r = JSONObject(bench.callAttr("probe", url, dir.absolutePath, verifyCertificates).toString())
            val site = if (url.contains("instagram.com")) "Instagram" else "YouTube"
            tried.merge(site, 1, Int::plus)
            log("[${i + 1}/${urls.size}] $url")
            if (!r.optBoolean("ok")) {
                log("  FAILED after ${r.optDouble("total_s")} s: ${r.optString("error")}")
                return@forEachIndexed
            }
            log(
                "  ${r.optString("extractor")} ${r.optString("id")}: info ${r.optDouble("info_s")} s, download ${r.optDouble("download_s")} s; " +
                    "title \"${r.optString("title")}\", by ${r.optString("uploader")} (${r.optString("uploader_id")}), " +
                    "caption \"${r.optString("caption")}\", ${r.opt("duration")} s, thumbnail ${r.optBoolean("thumbnail")}"
            )
            log("  formats: both ${r.opt("both_sides")}, video only ${r.opt("video_only_sides")}, sound only ${r.optInt("audio_only")}")
            val chosen = r.getJSONArray("chosen")
            for (k in 0 until chosen.length()) {
                val f = chosen.getJSONObject(k)
                log("  chosen ${f.optString("id")}: ${f.optString("ext")} ${f.optString("vcodec")} / ${f.optString("acodec")} ${f.opt("width")}×${f.opt("height")}")
            }
            var readable = true
            val files = r.getJSONArray("files")
            for (k in 0 until files.length()) {
                val file = File(files.getString(k))
                val line = StringBuilder("  ${file.name}: ${file.length() / 1024} KB")
                runCatching {
                    val ex = MediaExtractor().apply { setDataSource(file.absolutePath) }
                    for (t in 0 until ex.trackCount) {
                        val fmt = ex.getTrackFormat(t)
                        val mime = fmt.getString(MediaFormat.KEY_MIME)
                        // Frame rate isn't wanted for finding a decoder: some files give a wrong one.
                        fmt.setString(MediaFormat.KEY_FRAME_RATE, null)
                        val decoder = decoders.findDecoderForFormat(fmt)
                        if (decoder == null) readable = false
                        val size = if (mime?.startsWith("video/") == true) " ${fmt.getInteger(MediaFormat.KEY_WIDTH)}×${fmt.getInteger(MediaFormat.KEY_HEIGHT)}" else ""
                        line.append(", $mime$size → ${decoder ?: "NO DECODER"}")
                    }
                    ex.release()
                }.onFailure {
                    readable = false
                    line.append(", Android can't open it: ${it.message}")
                }
                log(line.toString())
            }
            if (readable) passed.merge(site, 1, Int::plus) else log("  FAILED: Android can't play what came back")
        }
        dir.listFiles()?.forEach { it.delete() }
        for ((site, n) in tried) log("$site: ${passed[site] ?: 0} of $n downloaded and playable")
    }

    private companion object {
        const val PAUSE_MS = 3_000L
    }
}
