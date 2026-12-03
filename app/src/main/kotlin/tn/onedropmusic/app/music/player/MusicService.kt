@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package tn.onedropmusic.app.music.player

import android.app.PendingIntent
import android.content.Intent
import android.media.audiofx.AudioEffect
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.decoder.opus.LibopusAudioRenderer
import androidx.media3.decoder.opus.OpusLibrary
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import tn.onedropmusic.app.MainActivity
import tn.onedropmusic.app.R
import tn.onedropmusic.app.music.Catalog
import tn.onedropmusic.app.music.ItemJson
import tn.onedropmusic.app.music.MusicDb
import tn.onedropmusic.app.music.Song
import tn.onedropmusic.app.music.recs.Recommender

/**
 * The music player (YouTube Music's songs, streamed or downloaded): Media3's ExoPlayer in a media
 * session, so the notification, the lock screen, Bluetooth and headphone buttons, audio focus
 * (the stem player and this one pause each other) and unplugging are handled by Media3. Here:
 * what was listened to (for the recommendations), autoplay (the radio of the last song when the
 * queue ends), the ♥ in the notification, and the queue kept for the next launch.
 */
class MusicService : MediaSessionService() {
    private lateinit var player: ExoPlayer
    private var session: MediaSession? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val handler = Handler(Looper.getMainLooper())

    override fun onCreate() {
        super.onCreate()
        // Decoded to 32-bit float: loud masters go past full scale once decoded (+1.2 to +1.6 dB
        // measured, thousands of samples a song); in 16-bit they were clipped, in float the volume
        // (Loudness) brings them back under it. Android's Opus decoder gives 16-bit only (checked
        // on the Galaxy A56), so Opus (YouTube's best audio) goes through libopus, before it.
        val renderers = object : DefaultRenderersFactory(this) {
            override fun buildAudioRenderers(
                context: android.content.Context,
                extensionRendererMode: Int,
                mediaCodecSelector: MediaCodecSelector,
                enableDecoderFallback: Boolean,
                audioSink: AudioSink,
                eventHandler: android.os.Handler,
                eventListener: AudioRendererEventListener,
                out: ArrayList<Renderer>,
            ) {
                if (OpusLibrary.isAvailable()) out.add(LibopusAudioRenderer(eventHandler, eventListener, audioSink))
                super.buildAudioRenderers(context, extensionRendererMode, mediaCodecSelector, enableDecoderFallback, audioSink, eventHandler, eventListener, out)
            }
        }.setEnableAudioFloatOutput(true)
        player = ExoPlayer.Builder(this, renderers)
            .setMediaSourceFactory(DefaultMediaSourceFactory(SongDataSourceFactory(this)))
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
                /* handleAudioFocus = */ true,
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        player.addListener(listener)
        player.addAnalyticsListener(object : AnalyticsListener {
            override fun onAudioDecoderInitialized(eventTime: AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) {
                Log.i(TAG, "audio decoder: $decoderName")
            }

            override fun onAudioTrackInitialized(eventTime: AnalyticsListener.EventTime, audioTrackConfig: AudioSink.AudioTrackConfig) {
                // 4 = float, 2 = 16-bit: whether the phone's decoder gave float.
                Log.i(TAG, "audio out: encoding ${audioTrackConfig.encoding}, ${audioTrackConfig.sampleRate} Hz, offload ${audioTrackConfig.offload}")
            }
        })
        // The phone's equalizer (Samsung's, or an equalizer app) can work on the music, as on Spotify's.
        audioSessionId = player.audioSessionId
        sendBroadcast(effectSession(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION))
        setMediaNotificationProvider(DefaultMediaNotificationProvider.Builder(this).build().apply { setSmallIcon(R.drawable.ic_notification) })
        session = MediaSession.Builder(this, player)
            .setId("OneDropMusic")
            .setSessionActivity(
                PendingIntent.getActivity(
                    this, 14,
                    Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                        .putExtra(MainActivity.EXTRA_TAB, MainActivity.TAB_NOW_PLAYING),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                ),
            )
            .setCallback(callback)
            .build()
        restore()
        // The ♥ follows the song and the likes (also changed in the app).
        scope.launch { MusicDb.liked.collectLatest { updateLikeButton() } }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Swiped away from the recent apps: the music goes on if it plays, else everything stops.
        if (!player.playWhenReady || player.mediaItemCount == 0) stopSelf()
    }

    private fun effectSession(action: String) = Intent(action)
        .putExtra(AudioEffect.EXTRA_AUDIO_SESSION, player.audioSessionId)
        .putExtra(AudioEffect.EXTRA_PACKAGE_NAME, packageName)
        .putExtra(AudioEffect.EXTRA_CONTENT_TYPE, AudioEffect.CONTENT_TYPE_MUSIC)

    /** The song's loudness (Loudness): the player's volume, set when a song starts or gets ready. */
    private fun applyLoudness() {
        val id = player.currentMediaItem?.mediaId ?: return
        player.volume = Loudness.gain(this, id)
    }

    override fun onDestroy() {
        sendBroadcast(effectSession(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION))
        audioSessionId = C.AUDIO_SESSION_ID_UNSET
        finishListen(auto = true)
        save()
        scope.cancel()
        handler.removeCallbacksAndMessages(null)
        session?.release()
        session = null
        player.release()
        super.onDestroy()
    }

    // ---- the ♥ ------------------------------------------------------------------------------------

    private val likeCommand = SessionCommand(COMMAND_LIKE, Bundle.EMPTY)

    private fun likeButton(): CommandButton {
        val liked = player.currentMediaItem?.mediaId?.let { it in MusicDb.liked.value } == true
        return CommandButton.Builder(if (liked) CommandButton.ICON_HEART_FILLED else CommandButton.ICON_HEART_UNFILLED)
            .setDisplayName(getString(if (liked) R.string.unlike else R.string.like))
            .setSessionCommand(likeCommand)
            .setSlots(CommandButton.SLOT_FORWARD_SECONDARY, CommandButton.SLOT_OVERFLOW)
            .build()
    }

    private fun updateLikeButton() {
        session?.setMediaButtonPreferences(listOf(likeButton()))
    }

    private val callback = object : MediaSession.Callback {
        override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult =
            MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(
                    MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon().add(likeCommand).build(),
                )
                .setMediaButtonPreferences(listOf(likeButton()))
                .build()

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            if (customCommand.customAction == COMMAND_LIKE) {
                player.currentMediaItem?.song()?.let { song -> MusicDb.setLiked(song, song.id !in MusicDb.liked.value) }
                return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            }
            return super.onCustomCommand(session, controller, customCommand, args)
        }

        // Items from a controller (the app, Bluetooth, the system) as the player's: their address
        // rebuilt from the song (its file if it was downloaded meanwhile).
        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> =
            Futures.immediateFuture(mediaItems.map { item -> item.song()?.toMediaItem(item.queued) ?: item }.toMutableList())
    }

    // ---- what is listened to -------------------------------------------------------------------------

    private var current: Song? = null
    private var listenedMs = 0L
    private var playingSince = 0L
    private var currentDurationMs = 0L

    private fun startListen() {
        if (playingSince == 0L) playingSince = SystemClock.elapsedRealtime()
    }

    private fun pauseListen() {
        if (playingSince != 0L) {
            listenedMs += SystemClock.elapsedRealtime() - playingSince
            playingSince = 0L
        }
    }

    /** The song that was playing is done: [auto] when it ended by itself (not skipped). */
    private fun finishListen(auto: Boolean) {
        pauseListen()
        val song = current
        if (song != null && listenedMs >= 1_000) {
            MusicDb.logPlay(song, listenedMs, currentDurationMs, skipped = !auto && listenedMs < SKIP_MS)
        }
        current = null
        listenedMs = 0L
    }

    // ---- events ---------------------------------------------------------------------------------

    /** Tries left for the current song after an error: back to 0 once it plays, or for the next song. */
    private var retries = 0
    private var autoplayFor: String? = null

    private val listener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying) startListen() else pauseListen()
            if (!isPlaying) saveSoon()
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            finishListen(auto = reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO || reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT)
            current = mediaItem?.song()
            currentDurationMs = 0L
            if (player.isPlaying) startListen()
            retries = 0
            applyLoudness()
            updateLikeButton()
            autoplay()
            prefetchNext()
            saveSoon()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_READY) {
                currentDurationMs = player.duration.coerceAtLeast(0)
                applyLoudness()  // its address (and loudness) was just asked for
                retries = 0
            }
        }

        override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
            autoplay()
            saveSoon()
        }

        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) = saveSoon()
        override fun onRepeatModeChanged(repeatMode: Int) = saveSoon()

        override fun onPlayerError(error: PlaybackException) {
            val id = player.currentMediaItem?.mediaId ?: return
            Log.w(TAG, "$id: ${error.errorCodeName}", error)
            val message = generateSequence<Throwable>(error) { it.cause }.mapNotNull { it.message }.joinToString(" ")
            if (UNPLAYABLE.any { message.contains(it, ignoreCase = true) }) {
                // That video is gone or blocked here: on to the next song, as Spotify does.
                if (player.hasNextMediaItem()) {
                    player.seekToNextMediaItem()
                    player.prepare()
                    player.play()
                }
                return
            }
            if (retries < MAX_RETRIES) {
                // YouTube refused the address (expired, another network: 403; busy: 503…) or the
                // connection dropped: a new address from yt-dlp, and the song goes on where it was.
                retries++
                Streams.forget(id)
                handler.postDelayed({ if (player.playerError != null && player.currentMediaItem?.mediaId == id) player.prepare() }, 1_000L * retries)
            }
        }
    }

    /**
     * The next song's address asked of yt-dlp now (1–3 s), so Next starts it at once; the player
     * itself only loads it near the end of the current one.
     */
    private fun prefetchNext() {
        val next = player.nextMediaItemIndex.takeIf { it != C.INDEX_UNSET }?.let { player.getMediaItemAt(it) } ?: return
        if (next.localConfiguration?.uri?.scheme != "ytm") return
        val id = next.mediaId
        val app = applicationContext
        scope.launch(Dispatchers.IO) { runCatching { Streams.resolve(app, id) } }
    }

    /** When the queue reaches its last song (repeat off): YouTube Music's radio of that song after it. */
    private fun autoplay() {
        if (player.repeatMode != Player.REPEAT_MODE_OFF || player.mediaItemCount == 0) return
        if (player.currentMediaItemIndex < player.mediaItemCount - 2) return
        val last = player.getMediaItemAt(player.mediaItemCount - 1).song() ?: return
        if (autoplayFor == last.id) return
        autoplayFor = last.id
        scope.launch {
            val radio = runCatching { Catalog.radio(last.id) }.getOrNull() ?: return@launch
            val inQueue = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId }.toSet()
            val next = Recommender.forAutoplay(radio.tracks, inQueue).take(AUTOPLAY_SONGS)
            if (next.isNotEmpty()) player.addMediaItems(next.map { it.toMediaItem() })
        }
    }

    // ---- the queue, kept for the next launch ------------------------------------------------------

    private val saveRunnable = Runnable { save() }

    private fun saveSoon() {
        handler.removeCallbacks(saveRunnable)
        handler.postDelayed(saveRunnable, 1_000)
    }

    private fun save() {
        val items = JSONArray()
        for (i in 0 until minOf(player.mediaItemCount, 500)) {
            val item = player.getMediaItemAt(i)
            val song = item.song() ?: continue
            items.put(ItemJson.toJson(song).put(QUEUED, item.queued))
        }
        val json = JSONObject()
            .put("items", items)
            .put("index", player.currentMediaItemIndex)
            .put("position", player.currentPosition.coerceAtLeast(0))
            .put("shuffle", player.shuffleModeEnabled)
            .put("repeat", player.repeatMode)
        MusicDb.putValue(KEY_QUEUE, json.toString())
    }

    private fun restore() {
        scope.launch {
            val text = MusicDb.value(KEY_QUEUE) ?: return@launch
            if (player.mediaItemCount > 0) return@launch
            runCatching {
                val json = JSONObject(text)
                val array = json.getJSONArray("items")
                val items = (0 until array.length()).mapNotNull { i ->
                    val o = array.getJSONObject(i)
                    ItemJson.song(o)?.toMediaItem(o.optBoolean(QUEUED))
                }
                if (items.isEmpty()) return@launch
                val index = json.optInt("index").coerceIn(0, items.size - 1)
                player.setMediaItems(items, index, json.optLong("position"))
                player.shuffleModeEnabled = json.optBoolean("shuffle")
                player.repeatMode = json.optInt("repeat")
                // Not prepared: nothing is fetched until play is pressed (Music.resume prepares).
            }.onFailure { Log.w(TAG, "queue not restored", it) }
        }
    }

    companion object {
        /** The music's audio session (the equalizer opens on it), while the service runs. */
        @Volatile
        var audioSessionId: Int = C.AUDIO_SESSION_ID_UNSET
            private set

        private const val TAG = "OneDropMusic"
        const val COMMAND_LIKE = "tn.onedropmusic.LIKE"
        private const val KEY_QUEUE = "queue"
        /** Left before this: a skip (it counts against the song in the recommendations). */
        const val SKIP_MS = 30_000L
        private const val AUTOPLAY_SONGS = 25
        private const val MAX_RETRIES = 2
        /** yt-dlp's words for a video that can't be played (rather than no connection). */
        private val UNPLAYABLE = listOf("Video unavailable", "private video", "not available", "removed", "blocked", "confirm your age")
    }
}
