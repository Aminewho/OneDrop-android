package tn.onedropmusic.app.video

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import org.json.JSONObject
import tn.onedropmusic.app.MainActivity
import tn.onedropmusic.app.R
import tn.onedropmusic.app.ui.saveThumbnail
import tn.onedropmusic.app.youtube.YouTube
import java.io.File
import java.util.concurrent.Executors

/**
 * Downloads the videos [VideoDownloads] queues, one after the other (python/onedrop_video.py), with
 * a notification (progress, Cancel). A foreground service: with the screen off and locked, an app
 * that only has a screen open gets no network (Android's Doze; the test before the feature lost
 * all its downloads that way).
 */
class VideoDownloadService : Service() {
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    /** The queue is being worked through. Changed on the main thread only, where links are added (and starts arrive). */
    private var running = false
    /** The job being downloaded. */
    @Volatile private var current: VideoDownloads.Job? = null
    /** The notification last shown (another start doesn't put "Starting…" back over a download's progress). */
    @Volatile private var shown: Notification? = null
    private lateinit var notifications: NotificationManager

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        notifications = getSystemService(NotificationManager::class.java)
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.video_downloads_channel), NotificationManager.IMPORTANCE_LOW),
        )
        // What a download cut short by the app's end left (nothing runs yet: the queue starts below).
        Videos.root(this).listFiles { f -> f.isDirectory && f.name.startsWith(".") }?.forEach { it.deleteRecursively() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            // The notification's Cancel, or VideoDownloads.cancel (the job is marked already): the
            // notification says so at once; the download stops as soon as yt-dlp hands back.
            val job = current
            if (job != null && (VideoDownloads.stop(job.serial) != null || VideoDownloads.cancelled(job.serial))) {
                show(notification(getString(R.string.video_downloading, siteName(job.link.site)), getString(R.string.stage_cancelled), null, cancel = false))
            }
            if (!running) stopSelf(startId)
            return START_NOT_STICKY
        }
        startForeground(
            NOTIFICATION_ID, shown ?: notification(getString(R.string.download_starting), null, null),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )
        if (!running) {
            running = true
            worker.execute { runQueue() }
        }
        return START_NOT_STICKY
    }

    private fun runQueue() {
        try {
            while (true) {
                val job = VideoDownloads.next() ?: break
                current = job
                run(job)
            }
        } finally {
            current = null
            main.post(::queueEnded)
        }
    }

    /**
     * On the main thread, as VideoDownloads.add and onStartCommand: a link added while the queue was
     * ending is downloaded (its start found the queue still running); else the service ends.
     */
    private fun queueEnded() {
        if (VideoDownloads.next() != null) {
            worker.execute { runQueue() }
            return
        }
        running = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun run(job: VideoDownloads.Job) {
        val id = job.id
        val serial = job.serial
        val name = siteName(job.link.site)
        val work = File(Videos.root(this), ".$id").apply { deleteRecursively(); mkdirs() }
        try {
            var attempt = 0
            var info: JSONObject
            while (true) {
                // update() leaves a cancelled job as it is: false then.
                if (!VideoDownloads.update(serial) { it.copy(stage = VideoDownloads.Stage.DOWNLOADING, progress = 0f, message = null) }) {
                    throw YouTube.Cancelled()
                }
                notifyProgress(name, 0f)
                Log.i(TAG, "$id (#$serial): downloading" + if (attempt > 0) ", attempt ${attempt + 1}" else "")
                try {
                    info = download(job, work)
                    break
                } catch (e: YouTube.Cancelled) {
                    throw e
                } catch (e: Exception) {
                    if (VideoDownloads.cancelled(serial)) throw YouTube.Cancelled()
                    // YouTube refuses for a while after many downloads (503), connections drop:
                    // a pause and once more, twice, before giving up.
                    if (attempt >= RETRY_DELAYS_MS.size || !transient(e)) throw e
                    Log.w(TAG, "$id: ${e.message}; trying again", e)
                    pause(RETRY_DELAYS_MS[attempt++], serial)
                    work.listFiles()?.forEach { it.deleteRecursively() }
                }
            }
            // Saving: Cancel no longer stops it from here.
            if (!VideoDownloads.update(serial) { it.copy(stage = VideoDownloads.Stage.FINISHING, progress = 1f) }) throw YouTube.Cancelled()
            finish(job, info, work)
            VideoDownloads.finished(serial)
            Log.i(TAG, "$id (#$serial): saved")
        } catch (e: YouTube.Cancelled) {
            Log.i(TAG, "$id (#$serial): cancelled")
            work.deleteRecursively()  // the job is marked cancelled already (VideoDownloads.stop)
        } catch (e: Exception) {
            Log.w(TAG, "$id: download failed", e)
            work.deleteRecursively()
            VideoDownloads.update(serial) { it.copy(stage = VideoDownloads.Stage.FAILED, message = explain(e, job.link.site)) }
        }
    }

    /** [ms] of pause, cut short by a cancel. */
    private fun pause(ms: Long, serial: Long) {
        val end = System.nanoTime() + ms * 1_000_000
        while (System.nanoTime() < end) {
            if (VideoDownloads.cancelled(serial)) throw YouTube.Cancelled()
            Thread.sleep(100)
        }
    }

    private fun download(job: VideoDownloads.Job, work: File): JSONObject {
        val name = siteName(job.link.site)
        val callback = YouTube.ProgressCallback(
            onProgress = { p ->
                if (VideoDownloads.update(job.serial) { it.copy(progress = (p / 100).toFloat()) }) notifyProgress(name, (p / 100).toFloat())
            },
            cancelled = { VideoDownloads.cancelled(job.serial) },
        )
        val module = YouTube.python(this, "onedrop_video")
        return try {
            JSONObject(module.callAttr("download", job.link.url, work.absolutePath, callback).toString())
        } catch (e: Exception) {
            if (VideoDownloads.cancelled(job.serial)) throw YouTube.Cancelled()
            throw e
        }
    }

    /** The files into videos/<id>/, the cover, the details. */
    private fun finish(job: VideoDownloads.Job, info: JSONObject, work: File) {
        val dir = File(Videos.root(this), job.id)
        dir.deleteRecursively()
        fun moveIn(path: String?, base: String): File? {
            if (path.isNullOrBlank() || path == "null") return null
            val from = File(path)
            val to = File(work, base + "." + from.extension.ifBlank { "bin" })
            if (!from.renameTo(to)) error("can't move ${from.name}")
            return to
        }
        val video = moveIn(info.optString("video"), "video") ?: error("no video file")
        val audio = moveIn(info.optString("audio"), "audio")
        work.listFiles()?.filter { it != video && it != audio }?.forEach { it.deleteRecursively() }
        if (!work.renameTo(dir)) error("can't move the video into the library")

        val cover = File(dir, Video.COVER)
        val thumbnail = info.optString("thumbnail").takeIf { it.startsWith("https://") }
        if (thumbnail == null || !saveThumbnail(job.id, cover, thumbnail)) saveFrame(File(dir, video.name), cover)

        val description = info.optString("description").takeIf { it.isNotBlank() && it != "null" }
        val uploader = info.optString("uploader").takeIf { it.isNotBlank() && it != "null" }
        val (title, subtitle) = when (job.link.site) {
            // Instagram's titles are only "Video by <username>": the username and the caption instead.
            VideoLink.Site.INSTAGRAM -> (uploader?.let { "@$it" } ?: getString(R.string.instagram)) to firstLine(description)
            VideoLink.Site.YOUTUBE -> (info.optString("title").takeIf { it.isNotBlank() && it != "null" } ?: job.link.code) to uploader
        }
        Video.write(
            Video(
                id = job.id, site = job.link.site, url = job.link.url, title = title, subtitle = subtitle,
                duration = durationOf(File(dir, video.name)), added = System.currentTimeMillis(), dir = dir,
                videoFile = File(dir, video.name), audioFile = audio?.let { File(dir, it.name) },
            ),
        )
    }

    /** The caption's first line with words in it (some start with a line of dots or of hashtags). */
    private fun firstLine(text: String?): String? = text?.lineSequence()?.map { it.trim() }
        ?.firstOrNull { line -> line.any { it.isLetterOrDigit() } && !line.startsWith("#") }
        ?.take(120)

    private fun durationOf(file: File): Double = runCatching {
        MediaMetadataRetriever().use { r ->
            r.setDataSource(file.absolutePath)
            (r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L) / 1000.0
        }
    }.getOrDefault(0.0)

    /** No picture from the site: a frame of the video, a second in. */
    private fun saveFrame(video: File, cover: File) {
        runCatching {
            MediaMetadataRetriever().use { r ->
                r.setDataSource(video.absolutePath)
                val frame = r.getFrameAtTime(1_000_000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: return
                cover.outputStream().use { frame.compress(Bitmap.CompressFormat.JPEG, 85, it) }
            }
        }
    }

    private fun transient(e: Exception): Boolean {
        val m = e.message.orEmpty()
        return listOf("503", "429", "timed out", "Connection", "connection", "Temporary failure", "IncompleteRead").any { it in m }
    }

    /** yt-dlp's message, in the user's words. */
    private fun explain(e: Exception, site: VideoLink.Site): String {
        val m = e.message.orEmpty()
        val lower = m.lowercase()
        val name = siteName(site)
        return when {
            "no video" in lower -> getString(R.string.video_error_no_video)
            // YouTube's "Sign in to confirm you're not a bot" (after many downloads, for a while):
            // before the sign-in test below.
            "503" in m || "429" in m || "rate-limit" in m || "not a bot" in lower -> getString(R.string.video_error_refused, name)
            "login" in lower || "private" in lower || "sign in" in lower -> getString(R.string.video_error_login, name)
            "unavailable" in lower || "not available" in m || "404" in m -> getString(R.string.video_error_gone)
            "resolve" in m || "No address" in m || "Network is unreachable" in m || "timed out" in m -> getString(R.string.video_error_offline)
            else -> m.substringAfter("ERROR: ").substringAfter("] ").take(160)
        }
    }

    private fun siteName(site: VideoLink.Site) = getString(if (site == VideoLink.Site.INSTAGRAM) R.string.instagram else R.string.youtube)

    private var lastNotified = 0L

    private fun notifyProgress(name: String, progress: Float) {
        val now = System.currentTimeMillis()
        if (now - lastNotified < 500 && progress > 0f && progress < 1f) return
        lastNotified = now
        show(notification(getString(R.string.video_downloading, name), null, progress))
    }

    private fun show(notification: Notification) {
        shown = notification
        notifications.notify(NOTIFICATION_ID, notification)
    }

    private fun notification(title: String, text: String?, progress: Float?, cancel: Boolean = true): Notification {
        val open = PendingIntent.getActivity(
            this, 17,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra(MainActivity.EXTRA_TAB, MainActivity.TAB_VIDEOS),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
        if (cancel) {
            val stop = PendingIntent.getService(
                this, 18, Intent(this, VideoDownloadService::class.java).setAction(ACTION_CANCEL),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            builder.addAction(Notification.Action.Builder(null, getString(R.string.cancel), stop).build())
        }
        if (text != null) builder.setContentText(text)
        if (progress != null) builder.setProgress(1000, (progress * 1000).toInt(), false)
        return builder.build()
    }

    override fun onDestroy() {
        worker.shutdown()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "OneDropVideos"
        private const val CHANNEL = "video_downloads"
        private const val NOTIFICATION_ID = 6
        private val RETRY_DELAYS_MS = longArrayOf(4_000, 12_000)
        const val ACTION_CANCEL = "tn.onedropmusic.app.CANCEL_VIDEO_DOWNLOAD"
    }
}
