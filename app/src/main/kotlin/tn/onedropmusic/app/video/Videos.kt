package tn.onedropmusic.app.video

import android.content.Context
import org.json.JSONObject
import java.io.File

/**
 * A video downloaded to practise with: a folder `videos/<id>/` in the app's own storage (not the
 * phone's gallery, removed with the app) holding the video, its sound when the site serves it
 * apart (both sites do: they're kept apart and played together), its cover, its waveform once
 * made, and `video.json`.
 */
data class Video(
    val id: String,
    val site: VideoLink.Site,
    val url: String,
    /** Instagram: @username; YouTube: the video's title. */
    val title: String,
    /** Instagram: the caption's first line; YouTube: the channel. */
    val subtitle: String?,
    val duration: Double,
    val added: Long,
    val dir: File,
    val videoFile: File,
    val audioFile: File?,
) {
    val cover: File get() = File(dir, COVER)
    val peaksFile: File get() = File(dir, PEAKS)

    companion object {
        const val FILE = "video.json"
        const val COVER = "cover.jpg"
        const val PEAKS = "peaks.f32"

        fun read(dir: File): Video? = runCatching {
            val json = JSONObject(File(dir, FILE).readText())
            Video(
                id = json.getString("id"),
                site = VideoLink.Site.valueOf(json.getString("site")),
                url = json.getString("url"),
                title = json.getString("title"),
                subtitle = json.optString("subtitle").takeIf { it.isNotBlank() && it != "null" },
                duration = json.optDouble("duration", 0.0),
                added = json.optLong("added"),
                dir = dir,
                videoFile = File(dir, json.getString("video")),
                audioFile = json.optString("audio").takeIf { it.isNotBlank() && it != "null" }?.let { File(dir, it) },
            ).takeIf { it.videoFile.isFile && (it.audioFile == null || it.audioFile.isFile) }
        }.getOrNull()

        fun write(video: Video) {
            val json = JSONObject()
                .put("id", video.id)
                .put("site", video.site.name)
                .put("url", video.url)
                .put("title", video.title)
                .put("subtitle", video.subtitle ?: JSONObject.NULL)
                .put("duration", Math.round(video.duration * 1000) / 1000.0)
                .put("added", video.added)
                .put("video", video.videoFile.name)
                .put("audio", video.audioFile?.name ?: JSONObject.NULL)
            File(video.dir, FILE).writeText(json.toString(1))
        }
    }
}

/** The videos downloaded, newest first. */
object Videos {
    fun root(context: Context): File = File(context.getExternalFilesDir(null), "videos").apply { mkdirs() }

    fun list(context: Context): List<Video> =
        root(context).listFiles { f -> f.isDirectory && !f.name.startsWith(".") }.orEmpty()
            .mapNotNull { Video.read(it) }
            .sortedByDescending { it.added }

    fun find(context: Context, id: String): Video? = Video.read(File(root(context), id))

    fun delete(video: Video) {
        video.dir.deleteRecursively()
    }
}
