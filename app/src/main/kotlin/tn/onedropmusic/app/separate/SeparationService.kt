package tn.onedropmusic.app.separate

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import org.json.JSONArray
import tn.onedropmusic.app.MainActivity
import tn.onedropmusic.app.R
import tn.onedropmusic.app.library.Chord
import tn.onedropmusic.app.library.Library
import tn.onedropmusic.app.library.Track
import tn.onedropmusic.app.music.ChordKey
import tn.onedropmusic.app.music.KeyDetector
import tn.onedropmusic.app.ui.saveThumbnail
import tn.onedropmusic.app.ui.youTubeThumbnail
import tn.onedropmusic.app.youtube.YouTube
import java.io.File
import java.util.concurrent.Executors

/**
 * Separates the queued songs ([Jobs]), one after the other, as a foreground service: it keeps
 * running with the app in the background or the screen off (a partial wake lock), with a
 * notification showing the progress and a Cancel button.
 *
 * A job: download (yt-dlp) → ready the audio (AudioInput) → the native job (NativeSeparator:
 * stems, BPM, chords) → the key → track.json, written into `tracks/<id>.part/`, renamed to
 * `tracks/<id>/` only when everything is there.
 */
class SeparationService : Service() {
    private val worker = Executors.newSingleThreadExecutor()
    @Volatile private var running = false
    @Volatile private var currentId: String? = null
    @Volatile private var current: NativeSeparator? = null
    @Volatile private var cancelled = false
    private lateinit var notifications: NotificationManager

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        notifications = getSystemService(NotificationManager::class.java)
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.separation_channel), NotificationManager.IMPORTANCE_LOW),
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startInForeground(notification(getString(R.string.separation_starting), null, null))
        if (intent?.action == ACTION_CANCEL) {
            val id = intent.getStringExtra("id")
            if (id != null && id == currentId) {
                cancelled = true
                current?.cancel()
            } else if (id != null) {
                Jobs.update(id) { if (it.stage == Jobs.Stage.QUEUED) it.copy(stage = Jobs.Stage.CANCELLED) else it }
            }
        }
        if (!running) {
            running = true
            worker.execute { runQueue() }
        }
        return START_NOT_STICKY
    }

    private fun startInForeground(notification: Notification) {
        val type = if (Build.VERSION.SDK_INT >= 35) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
        } else {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        }
        startForeground(NOTIFICATION_ID, notification, type)
    }

    private fun runQueue() {
        val wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "OneDrop:separation")
        wakeLock.acquire(3 * 60 * 60 * 1000L)  // released below; the timeout is only a safety net
        try {
            while (true) {
                val job = Jobs.next() ?: break
                runJob(job)
            }
        } finally {
            if (wakeLock.isHeld) wakeLock.release()
            running = false
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun runJob(job: Jobs.Job) {
        currentId = job.id
        cancelled = false
        val library = Library(this)
        val workDir = File(cacheDir, "jobs/${job.id}").apply { deleteRecursively(); mkdirs() }
        val outDir = File(library.root, "${job.id}.part").apply { deleteRecursively(); mkdirs() }
        var title = job.title
        val started = System.nanoTime()
        try {
            val models = Models(this)
            if (models.missing().isNotEmpty()) {  // the first separation: ~100 MB, once
                stage(job.id, Jobs.Stage.MODELS, 0f, title)
                try {
                    models.download(onProgress = { p -> stage(job.id, Jobs.Stage.MODELS, p, title) }, cancelled = { cancelled })
                } catch (e: java.io.IOException) {
                    if (cancelled) throw YouTube.Cancelled()
                    error(getString(R.string.models_download_failed, e.message ?: ""))
                }
            }

            val source = when (val s = job.source) {
                is Jobs.Source.YouTube -> {
                    stage(job.id, Jobs.Stage.DOWNLOADING, 0f, title)
                    val download = YouTube.download(
                        this, s.videoId, workDir,
                        onProgress = { p -> stage(job.id, Jobs.Stage.DOWNLOADING, (p / 100).toFloat(), title) },
                        cancelled = { cancelled },
                    )
                    // YouTube's title when the job had none (a debug job: its id); the catalog's
                    // "Artist - Title" is better than the video's "Title".
                    if (title.isBlank() || title == job.id) title = download.title.ifBlank { title }
                    download.file
                }
                is Jobs.Source.LocalFile -> File(s.path)
            }
            if (cancelled) throw YouTube.Cancelled()

            stage(job.id, Jobs.Stage.PREPARING, 0f, title)
            val input = AudioInput.prepare(source, workDir)
            if (cancelled) throw YouTube.Cancelled()

            stage(job.id, Jobs.Stage.SEPARATING, 0f, title)
            val listener = object : NativeSeparator.Listener {
                override fun onProgress(done: Int, total: Int) = stage(job.id, Jobs.Stage.SEPARATING, done.toFloat() / total, title)
                override fun onChords() = stage(job.id, Jobs.Stage.CHORDS, 0f, title)
            }
            val result = NativeSeparator(models.files).use { separator ->
                current = separator
                if (cancelled) separator.cancel()
                when (input) {
                    is AudioInput.Opus -> separator.processOpus(input.file.absolutePath, outDir.absolutePath, NativeSeparator.STEM_BITRATE, listener)
                    is AudioInput.Pcm -> separator.processPcm(
                        input.file.absolutePath, input.sampleRate, input.channels, outDir.absolutePath, NativeSeparator.STEM_BITRATE, listener,
                    )
                }
            }
            current = null
            if (result.error == "cancelled") throw YouTube.Cancelled()
            if (result.error.isNotEmpty()) error(result.error)
            result.chordsError?.let { Log.w(TAG, "${job.id}: no chords: $it") }

            // The key from the chords, as the desktop (ChordKey); from the audio when they say too little.
            val chords = result.chordsJson?.let(::parseChords) ?: emptyList()
            val key = ChordKey.fromChords(chords) ?: result.keyInput?.let { KeyDetector.detect(it, 22050) }

            Track.write(
                dir = outDir,
                id = job.id,
                title = title,
                duration = input.durationSeconds,
                bpm = result.bpm.takeIf { it > 0 }?.let { Math.round(it * 10) / 10.0 },
                key = key,
                chordsJson = result.chordsJson ?: "[]",
            )
            // The library shows it, offline too; without it, a placeholder.
            saveThumbnail(job.id, File(outDir, Track.THUMBNAIL), job.thumbnail ?: youTubeThumbnail(job.id))
            val finalDir = File(library.root, job.id)
            finalDir.deleteRecursively()
            if (!outDir.renameTo(finalDir)) error("can't move ${outDir.name} into the library")
            Log.i(TAG, "${job.id}: done in %.0f s".format((System.nanoTime() - started) / 1e9))
            Jobs.update(job.id) { it.copy(title = title, stage = Jobs.Stage.DONE, progress = 1f, message = null) }
            Jobs.trackAdded()
        } catch (e: YouTube.Cancelled) {
            Jobs.update(job.id) { it.copy(title = title, stage = Jobs.Stage.CANCELLED) }
        } catch (e: Throwable) {
            Log.e(TAG, "${job.id}: failed", e)
            Jobs.update(job.id) { it.copy(title = title, stage = Jobs.Stage.FAILED, message = e.message ?: e.javaClass.simpleName) }
        } finally {
            current = null
            currentId = null
            workDir.deleteRecursively()
            outDir.deleteRecursively()  // still there only if the job didn't finish
            (job.source as? Jobs.Source.LocalFile)?.takeIf { !it.keep }?.let { File(it.path).delete() }  // the imported copy
        }
    }

    private fun parseChords(json: String): List<Chord> {
        val array = JSONArray(json)
        return (0 until array.length()).map {
            val c = array.getJSONObject(it)
            Chord(c.getDouble("start_time"), c.getDouble("end_time"), c.getString("chord"))
        }
    }

    private var lastNotified = 0L

    private fun stage(id: String, stage: Jobs.Stage, progress: Float, title: String) {
        Jobs.update(id) { it.copy(title = title, stage = stage, progress = progress) }
        val now = System.currentTimeMillis()
        if (now - lastNotified < 500 && progress > 0f && progress < 1f) return  // the notification at most twice a second
        lastNotified = now
        val text = when (stage) {
            Jobs.Stage.MODELS -> getString(R.string.stage_models, Models.TOTAL_MB)
            Jobs.Stage.DOWNLOADING -> getString(R.string.stage_downloading)
            Jobs.Stage.PREPARING -> getString(R.string.stage_preparing)
            Jobs.Stage.SEPARATING -> getString(R.string.stage_separating)
            Jobs.Stage.CHORDS -> getString(R.string.stage_chords)
            else -> ""
        }
        notifications.notify(NOTIFICATION_ID, notification(title, text, if (stage == Jobs.Stage.PREPARING || stage == Jobs.Stage.CHORDS) -1f else progress, id))
    }

    private fun notification(title: String, text: String?, progress: Float?, jobId: String? = null): Notification {
        val open = PendingIntent.getActivity(
            this, 11, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra(MainActivity.EXTRA_TAB, MainActivity.TAB_LIBRARY),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
        if (text != null) builder.setContentText(text)
        when {
            progress == null -> {}
            progress < 0f -> builder.setProgress(0, 0, true)
            else -> builder.setProgress(1000, (progress * 1000).toInt(), false)
        }
        if (jobId != null) {
            val cancel = PendingIntent.getService(
                this, jobId.hashCode(),
                Intent(this, SeparationService::class.java).setAction(ACTION_CANCEL).putExtra("id", jobId),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            builder.addAction(Notification.Action.Builder(null, getString(R.string.cancel), cancel).build())
        }
        return builder.build()
    }

    override fun onDestroy() {
        worker.shutdown()
        super.onDestroy()
    }

    companion object {
        const val ACTION_CANCEL = "tn.onedropmusic.app.CANCEL_SEPARATION"
        private const val CHANNEL = "separation"
        private const val NOTIFICATION_ID = 1
        private const val TAG = "OneDropSeparation"
    }
}
