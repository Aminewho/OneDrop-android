package tn.onedropmusic.app.youtube

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.IBinder
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import tn.onedropmusic.app.MainActivity
import tn.onedropmusic.app.R
import tn.onedropmusic.app.ui.cachedThumbnail

/**
 * Keeps [Listen] going with the screen off or the app in the background, as the song's
 * PlaybackService does for the player: a foreground service (mediaPlayback) with a media session
 * (lock screen, headphone buttons) and a notification (−10 s, play/pause, close). It takes the
 * audio focus while it plays (a call pauses it, resumed after; the song in the player pauses it),
 * and pauses when headphones are unplugged. Started by [Listen.toggle]; goes with [Listen.stop].
 */
class ListenService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var session: MediaSession
    private lateinit var audio: AudioManager
    private lateinit var focus: AudioFocusRequest
    private lateinit var notifications: NotificationManager
    private var hasFocus = false
    private var resumeAfterFocusLoss = false
    private var noisyRegistered = false
    private var shown: Pair<String?, Int>? = null  // the video and duration in the session's metadata
    private var ticker: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        notifications = getSystemService(NotificationManager::class.java)
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.listening_channel), NotificationManager.IMPORTANCE_LOW),
        )
        audio = getSystemService(AudioManager::class.java)
        focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build(),
            )
            .setOnAudioFocusChangeListener(::onFocusChange)
            .build()
        session = MediaSession(this, "OneDropListen").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = Listen.play()
                override fun onPause() = Listen.pause()
                override fun onStop() = Listen.stop()
                override fun onSeekTo(pos: Long) = Listen.seek(pos.toInt())
                override fun onSkipToNext() = Listen.skip(+10_000)
                override fun onSkipToPrevious() = Listen.skip(-10_000)
                override fun onFastForward() = Listen.skip(+10_000)
                override fun onRewind() = Listen.skip(-10_000)
            })
            setSessionActivity(openApp())
            isActive = true
        }
        scope.launch { Listen.state.collect(::render) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Started with startForegroundService: in the foreground at once.
        goForeground(Listen.state.value)
        when (intent?.action) {
            ACTION_TOGGLE -> if (Listen.state.value.playing) Listen.pause() else Listen.play()
            ACTION_BACK -> Listen.skip(-10_000)
            ACTION_CLOSE -> Listen.stop()
            ACTION_DISMISSED -> if (!Listen.state.value.playing) Listen.stop()  // the paused notification swiped away
        }
        if (Listen.state.value.video == null) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun render(s: Listen.State) {
        val video = s.video
        if (video == null) {  // closed
            ticker?.cancel()
            unregisterNoisy()
            abandonFocus()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }
        if (shown != video.id to s.duration) {
            shown = video.id to s.duration
            session.setMetadata(
                MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, video.title)
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, video.channel ?: "YouTube")
                    .putLong(MediaMetadata.METADATA_KEY_DURATION, s.duration.toLong())
                    .apply { cachedThumbnail(video.thumbnail)?.let { putBitmap(MediaMetadata.METADATA_KEY_ART, it) } }
                    .build(),
            )
        }
        updateSessionState(s)
        if (s.playing || s.loading) {
            if (s.playing) requestFocus()
            registerNoisy()
            goForeground(s)
            ticker?.cancel()
            if (s.playing) {
                ticker = scope.launch {  // the lock screen's position, kept right
                    while (isActive) {
                        delay(1000)
                        updateSessionState(Listen.state.value)
                    }
                }
            }
        } else {
            ticker?.cancel()
            unregisterNoisy()
            if (!resumeAfterFocusLoss) abandonFocus()
            // Paused (or failed): the notification stays, to play again, but can be swiped away.
            stopForeground(STOP_FOREGROUND_DETACH)
            notifications.notify(NOTIFICATION_ID, notification(s))
        }
    }

    private fun updateSessionState(s: Listen.State) {
        session.setPlaybackState(
            PlaybackState.Builder()
                .setActions(
                    PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
                        PlaybackState.ACTION_SEEK_TO or PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS or
                        PlaybackState.ACTION_FAST_FORWARD or PlaybackState.ACTION_REWIND or PlaybackState.ACTION_STOP,
                )
                .setState(
                    when {
                        s.loading -> PlaybackState.STATE_BUFFERING
                        s.playing -> PlaybackState.STATE_PLAYING
                        else -> PlaybackState.STATE_PAUSED
                    },
                    Listen.position().toLong(),
                    if (s.playing) 1f else 0f,
                )
                .build(),
        )
    }

    private fun goForeground(s: Listen.State) {
        startForeground(NOTIFICATION_ID, notification(s), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
    }

    private fun notification(s: Listen.State): Notification {
        fun action(icon: Int, title: Int, act: String, code: Int) = Notification.Action.Builder(
            Icon.createWithResource(this, icon), getString(title),
            PendingIntent.getService(this, code, Intent(this, ListenService::class.java).setAction(act), PendingIntent.FLAG_IMMUTABLE),
        ).build()
        val video = s.video
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(video?.title ?: getString(R.string.listening))
            .setContentText(
                when {
                    s.error != null -> getString(R.string.listen_failed)
                    s.loading -> getString(R.string.listen_loading)
                    else -> video?.channel ?: getString(R.string.listening)
                },
            )
            .apply { video?.let { v -> cachedThumbnail(v.thumbnail)?.let { setLargeIcon(it) } } }
            .setContentIntent(openApp())
            .setDeleteIntent(
                PendingIntent.getService(this, 24, Intent(this, ListenService::class.java).setAction(ACTION_DISMISSED), PendingIntent.FLAG_IMMUTABLE),
            )
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOngoing(s.playing)
            .addAction(action(R.drawable.ic_back5, R.string.back_10, ACTION_BACK, 21))
            .addAction(
                if (s.playing) action(R.drawable.ic_pause, R.string.pause, ACTION_TOGGLE, 22)
                else action(R.drawable.ic_play, R.string.play, ACTION_TOGGLE, 22),
            )
            .addAction(action(R.drawable.ic_close, R.string.close, ACTION_CLOSE, 23))
            .setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken).setShowActionsInCompactView(0, 1, 2))
            .build()
    }

    private fun openApp(): PendingIntent = PendingIntent.getActivity(
        this, 13,
        Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE,
    )

    // ---- Audio focus: another app's sound (a call, a video, the song in the player) pauses it. ----

    private fun requestFocus() {
        if (!hasFocus) hasFocus = audio.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        resumeAfterFocusLoss = false
    }

    private fun abandonFocus() {
        if (hasFocus) audio.abandonAudioFocusRequest(focus)
        hasFocus = false
    }

    private fun onFocusChange(change: Int) {
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS -> {
                resumeAfterFocusLoss = false
                hasFocus = false
                Listen.pause()
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> if (Listen.state.value.playing) {
                resumeAfterFocusLoss = true
                Listen.pause()
            }
            AudioManager.AUDIOFOCUS_GAIN -> if (resumeAfterFocusLoss) {
                resumeAfterFocusLoss = false
                Listen.play()
            }
        }
    }

    // ---- Headphones unplugged, Bluetooth gone: pause, rather than play out of the speaker. ----

    private val noisy = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) Listen.pause()
        }
    }

    private fun registerNoisy() {
        if (!noisyRegistered) {
            ContextCompat.registerReceiver(
                this, noisy, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            noisyRegistered = true
        }
    }

    private fun unregisterNoisy() {
        if (noisyRegistered) {
            unregisterReceiver(noisy)
            noisyRegistered = false
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // The app swiped away from the recent apps: keep playing if it plays (as music apps), else go.
        if (!Listen.state.value.playing) Listen.stop()
    }

    override fun onDestroy() {
        scope.cancel()
        unregisterNoisy()
        abandonFocus()
        session.isActive = false
        session.release()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "listening"
        private const val NOTIFICATION_ID = 4
        private const val ACTION_TOGGLE = "tn.onedropmusic.app.LISTEN_TOGGLE"
        private const val ACTION_BACK = "tn.onedropmusic.app.LISTEN_BACK"
        private const val ACTION_CLOSE = "tn.onedropmusic.app.LISTEN_CLOSE"
        private const val ACTION_DISMISSED = "tn.onedropmusic.app.LISTEN_DISMISSED"
    }
}
