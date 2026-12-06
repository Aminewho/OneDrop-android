package tn.onedropmusic.app.youtube

import android.content.Context
import com.chaquo.python.PyObject
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * YouTube through yt-dlp, in the app's embedded Python (src/main/python/onedrop_yt.py). Every call
 * blocks (network): call them off the main thread. Python starts on the first call (0.5 s; 3.5 s
 * the very first time after an install).
 */
object YouTube {
    data class Video(val id: String, val title: String, val channel: String?, val durationSeconds: Int?, val views: Long?) {
        val thumbnail: String get() = "https://i.ytimg.com/vi/$id/mqdefault.jpg"
    }

    class Cancelled : RuntimeException("cancelled")

    private fun module(context: Context): PyObject = python(context, "onedrop_yt")

    /** A module of the app's embedded Python (src/main/python), Python started on the first call. */
    @Synchronized
    internal fun python(context: Context, module: String): PyObject {
        if (!Python.isStarted()) Python.start(AndroidPlatform(context.applicationContext))
        return Python.getInstance().getModule(module)
    }

    /** A pasted link: that video; anything else: a search (10 results). */
    fun lookup(context: Context, text: String): List<Video> {
        val json = JSONArray(module(context).callAttr("lookup", text, 10).toString())
        return (0 until json.length()).map { json.getJSONObject(it) }.mapNotNull { o ->
            val id = o.optString("videoId").takeIf { it.length == 11 } ?: return@mapNotNull null
            Video(
                id = id,
                title = o.optString("title").ifBlank { id },
                channel = o.optString("channelTitle").takeIf { it.isNotBlank() && it != "null" },
                durationSeconds = o.optDouble("duration").takeIf { !it.isNaN() }?.toInt(),
                views = o.optLong("viewCount", -1).takeIf { it >= 0 },
            )
        }
    }

    /** [loudnessDb]: YouTube's loudness of the song (the volume its players take off), when known. */
    class Stream(val url: String, val headers: Map<String, String>, val loudnessDb: Double?)

    /** Where to listen to [videoId]'s audio (the format a download takes), with the headers to send. */
    fun stream(context: Context, videoId: String): Stream {
        val info = JSONObject(module(context).callAttr("stream", videoId).toString())
        val url = info.optString("url").takeIf { it.startsWith("https://") } ?: error("no audio for $videoId")
        val headers = info.optJSONObject("headers")?.let { h -> h.keys().asSequence().associateWith { h.getString(it) } } ?: emptyMap()
        return Stream(url, headers, info.loudness())
    }

    private fun JSONObject.loudness(): Double? = if (isNull("loudness")) null else optDouble("loudness").takeIf { !it.isNaN() }

    class Download(val file: File, val title: String, val durationSeconds: Double, val loudnessDb: Double? = null)

    /** The best audio of [videoId] into [dir]; [onProgress] gets percents; [cancelled] stops it (throws [Cancelled]). */
    fun download(context: Context, videoId: String, dir: File, onProgress: (Double) -> Unit, cancelled: () -> Boolean): Download {
        val callback = ProgressCallback(onProgress, cancelled)
        val info = try {
            JSONObject(module(context).callAttr("download", videoId, dir.absolutePath, callback).toString())
        } catch (e: Exception) {
            if (cancelled()) throw Cancelled()
            throw e
        }
        return Download(File(info.getString("path")), info.optString("title", videoId), info.optDouble("duration", 0.0), info.loudness())
    }

    /** Called from Python: `progress.invoke(percent)`. Throwing here stops yt-dlp. */
    class ProgressCallback(private val onProgress: (Double) -> Unit, private val cancelled: () -> Boolean) {
        fun invoke(percent: Double) {
            check()
            onProgress(percent)
        }

        /** Called from Python where no progress comes (between yt-dlp's retries): throws if cancelled. */
        fun check() {
            if (cancelled()) throw Cancelled()
        }
    }
}
