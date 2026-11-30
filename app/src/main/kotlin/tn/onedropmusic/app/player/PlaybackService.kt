package tn.onedropmusic.app.player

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

/**
 * Keeps [Playback] going with the app in the background or the screen locked: a foreground service
 * (mediaPlayback) with Android's own media session (lock screen, earbuds, the media notification:
 * play/pause, −5 s / +5 s, seeking), no media library (APK size). Started by [Playback.play]; it
 * follows [Playback.state]. Also, as music apps do: it pauses when another app takes the audio (a
 * call: resumes after it), and when headphones are unplugged or Bluetooth disconnects.
 */
class PlaybackService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var session: MediaSession
    private lateinit var audio: AudioManager
    private lateinit var focus: AudioFocusRequest
    private lateinit var notifications: NotificationManager
    private var hasFocus = false
    private var resumeAfterFocusLoss = false
    private var noisyRegistered = false
    private var shownTrackId: String? = null
    private var ticker: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        notifications = getSystemService(NotificationManager::class.java)
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.playback_channel), NotificationManager.IMPORTANCE_LOW),
        )
        audio = getSystemService(AudioManager::class.java)
        focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build(),
            )
            .setOnAudioFocusChangeListener(::onFocusChange)
            .build()
        session = MediaSession(this, "OneDrop").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = Playback.play()
                override fun onPause() = Playback.pause()
                override fun onStop() = Playback.pause()
                override fun onSeekTo(pos: Long) = Playback.seek(pos / 1000.0)
                override fun onSkipToNext() = Playback.skip(+5.0)
                override fun onSkipToPrevious() = Playback.skip(-5.0)
                override fun onFastForward() = Playback.skip(+5.0)
                override fun onRewind() = Playback.skip(-5.0)
            })
            setSessionActivity(openApp())
            isActive = true
        }
        scope.launch { Playback.state.collect(::render) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Started with startForegroundService (Playback.play): show the notification at once.
        if (Playback.state.value.playing) goForeground()
        when (intent?.action) {
            ACTION_TOGGLE -> Playback.togglePlay()
            ACTION_BACK -> Playback.skip(-5.0)
            ACTION_FORWARD -> Playback.skip(+5.0)
            ACTION_DISMISSED -> if (!Playback.state.value.playing) stopSelf()  // the paused notification swiped away
        }
        return START_NOT_STICKY
    }

    private fun render(state: Playback.UiState) {
        val track = state.track
        if (track == null) {  // nothing to play any more
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }
        if (track.id != shownTrackId || state.duration > 0 && !session.controller.metadata.hasDuration()) {
            shownTrackId = track.id
            session.setMetadata(
                MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, track.title)
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, listOfNotNull(state.shownKey, state.bpm?.let { "${formatBpm(it)} BPM" }).joinToString(" · "))
                    .putLong(MediaMetadata.METADATA_KEY_DURATION, (state.duration * 1000).toLong())
                    .build(),
            )
        }
        updateSessionState(state)
        if (state.playing) {
            requestFocus()
            registerNoisy()
            goForeground()
            ticker?.cancel()
            ticker = scope.launch {  // the lock screen's position, kept right (the speed follows the tempo)
                while (isActive) {
                    delay(1000)
                    updateSessionState(Playback.state.value)
                }
            }
        } else {
            ticker?.cancel()
            unregisterNoisy()
            if (!resumeAfterFocusLoss) abandonFocus()
            // Paused: the notification stays (to play again) but can be swiped away.
            stopForeground(STOP_FOREGROUND_DETACH)
            notifications.notify(NOTIFICATION_ID, notification(state))
        }
    }

    private fun MediaMetadata?.hasDuration() = this != null && getLong(MediaMetadata.METADATA_KEY_DURATION) > 0

    private fun updateSessionState(state: Playback.UiState) {
        session.setPlaybackState(
            PlaybackState.Builder()
                .setActions(
                    PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
                        PlaybackState.ACTION_SEEK_TO or PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS or
                        PlaybackState.ACTION_FAST_FORWARD or PlaybackState.ACTION_REWIND or PlaybackState.ACTION_STOP,
                )
                .setState(
                    if (state.playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
                    (Playback.position() * 1000).toLong(),
                    if (state.playing) state.tempoRatio.toFloat() else 0f,
                )
                .build(),
        )
    }

    private fun goForeground() {
        startForeground(NOTIFICATION_ID, notification(Playback.state.value), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
    }

    private fun notification(state: Playback.UiState): Notification {
        fun action(icon: Int, title: Int, act: String, code: Int) = Notification.Action.Builder(
            Icon.createWithResource(this, icon), getString(title),
            PendingIntent.getService(this, code, Intent(this, PlaybackService::class.java).setAction(act), PendingIntent.FLAG_IMMUTABLE),
        ).build()
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(state.track?.title ?: getString(R.string.app_name))
            .setContentText(listOfNotNull(state.shownKey, state.bpm?.let { "${formatBpm(it)} BPM" }).joinToString(" · "))
            .setContentIntent(openApp())
            .setDeleteIntent(
                PendingIntent.getService(this, 4, Intent(this, PlaybackService::class.java).setAction(ACTION_DISMISSED), PendingIntent.FLAG_IMMUTABLE),
            )
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOngoing(state.playing)
            .addAction(action(R.drawable.ic_back5, R.string.back_5, ACTION_BACK, 1))
            .addAction(
                if (state.playing) action(R.drawable.ic_pause, R.string.pause, ACTION_TOGGLE, 2)
                else action(R.drawable.ic_play, R.string.play, ACTION_TOGGLE, 2),
            )
            .addAction(action(R.drawable.ic_forward5, R.string.forward_5, ACTION_FORWARD, 3))
            .setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken).setShowActionsInCompactView(0, 1, 2))
            .build()
    }

    private fun openApp(): PendingIntent = PendingIntent.getActivity(
        this, 10, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra(MainActivity.EXTRA_TAB, MainActivity.TAB_PLAYER),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    // ---- Audio focus: another app's sound (a call, a video) pauses us; a short one, we resume after. ----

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
                Playback.pause()
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> if (Playback.state.value.playing) {
                resumeAfterFocusLoss = true
                Playback.pause()
            }
            AudioManager.AUDIOFOCUS_GAIN -> if (resumeAfterFocusLoss) {
                resumeAfterFocusLoss = false
                Playback.play()
            }
            // AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK: Android lowers our volume itself.
        }
    }

    // ---- Headphones unplugged, Bluetooth gone: pause, rather than play out of the speaker. ----

    private val noisy = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) Playback.pause()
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
        if (!Playback.state.value.playing) stopSelf()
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
        private const val CHANNEL = "playback"
        private const val NOTIFICATION_ID = 2
        private const val ACTION_TOGGLE = "tn.onedropmusic.app.PLAYBACK_TOGGLE"
        private const val ACTION_BACK = "tn.onedropmusic.app.PLAYBACK_BACK"
        private const val ACTION_FORWARD = "tn.onedropmusic.app.PLAYBACK_FORWARD"
        private const val ACTION_DISMISSED = "tn.onedropmusic.app.PLAYBACK_DISMISSED"
    }
}
