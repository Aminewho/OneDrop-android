package tn.onedropmusic.app.music.download

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.util.Log
import tn.onedropmusic.app.MainActivity
import tn.onedropmusic.app.R
import tn.onedropmusic.app.music.MusicDb
import tn.onedropmusic.app.music.player.Loudness
import tn.onedropmusic.app.music.player.coverFile
import tn.onedropmusic.app.music.sized
import tn.onedropmusic.app.ui.saveThumbnail
import tn.onedropmusic.app.youtube.YouTube
import java.util.concurrent.Executors

/** Downloads the songs [Downloads] queues, one after the other, with a notification (progress, Cancel). */
class DownloadService : Service() {
    private val worker = Executors.newSingleThreadExecutor()
    @Volatile private var running = false
    private lateinit var notifications: NotificationManager

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        notifications = getSystemService(NotificationManager::class.java)
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.downloads_channel), NotificationManager.IMPORTANCE_LOW),
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIFICATION_ID, notification(getString(R.string.download_starting), null, null), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        if (intent?.action == ACTION_CANCEL) {
            Downloads.cancelAll()
            Downloads.state.value.current?.let(Downloads::cancel)
        }
        if (!running) {
            running = true
            worker.execute { runQueue() }
        }
        return START_NOT_STICKY
    }

    private fun runQueue() {
        try {
            val dir = Downloads.dir(this)
            while (true) {
                val song = Downloads.next() ?: break
                notifyProgress(song.title, 0f)
                try {
                    val download = YouTube.download(
                        this, song.id, dir,
                        onProgress = { p ->
                            Downloads.progress((p / 100).toFloat())
                            notifyProgress(song.title, (p / 100).toFloat())
                        },
                        cancelled = { Downloads.cancelled(song.id) },
                    )
                    saveThumbnail(song.id, coverFile(download.file), sized(song.thumbnail, 544))
                    Loudness.put(this, song.id, download.loudnessDb)
                    MusicDb.addDownload(song, download.file.absolutePath, download.file.length())
                    Downloads.finished(song.id, ok = true)
                } catch (e: YouTube.Cancelled) {
                    deletePartial(dir, song.id)
                } catch (e: Exception) {
                    Log.w(TAG, "${song.id}: download failed", e)
                    deletePartial(dir, song.id)
                    Downloads.finished(song.id, ok = false)
                }
            }
        } finally {
            running = false
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    /** What yt-dlp left of a download that didn't finish (never a song downloaded before). */
    private fun deletePartial(dir: java.io.File, id: String) {
        if (id in MusicDb.downloaded.value) return
        dir.listFiles { f -> f.name.startsWith("$id.") }?.forEach { it.delete() }
    }

    private var lastNotified = 0L

    private fun notifyProgress(title: String, progress: Float) {
        val now = System.currentTimeMillis()
        if (now - lastNotified < 500 && progress > 0f && progress < 1f) return
        lastNotified = now
        val s = Downloads.state.value
        val total = s.done + 1 + s.queue.size
        notifications.notify(NOTIFICATION_ID, notification(getString(R.string.downloading_n_of, s.done + 1, total), title, progress))
    }

    private fun notification(title: String, text: String?, progress: Float?): Notification {
        val open = PendingIntent.getActivity(
            this, 15,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra(MainActivity.EXTRA_TAB, MainActivity.TAB_DOWNLOADS),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val cancel = PendingIntent.getService(
            this, 16, Intent(this, DownloadService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(null, getString(R.string.cancel), cancel).build())
        if (text != null) builder.setContentText(text)
        if (progress != null) builder.setProgress(1000, (progress * 1000).toInt(), false)
        return builder.build()
    }

    override fun onDestroy() {
        worker.shutdown()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "OneDropDownloads"
        private const val CHANNEL = "downloads"
        private const val NOTIFICATION_ID = 5
        const val ACTION_CANCEL = "tn.onedropmusic.app.CANCEL_DOWNLOADS"
    }
}
