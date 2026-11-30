package tn.onedropmusic.app.youtube

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.PowerManager
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tn.onedropmusic.app.player.Playback

/**
 * Listening to a YouTube result before separating it: its audio only (no video), streamed by
 * Android's own player from the address yt-dlp finds (YouTube.stream), nothing saved. One at a
 * time; the song in the player pauses meanwhile (and pauses this when it plays). Like a music app,
 * it goes on with the screen off or in another tab: [ListenService] keeps it (notification, lock
 * screen, headphone buttons); closed with ✕ there or in the app.
 */
object Listen {
    data class State(
        val video: YouTube.Video? = null,
        val loading: Boolean = false,
        val playing: Boolean = false,
        val error: String? = null,
        /** Milliseconds, once known. */
        val duration: Int = 0,
    )

    private lateinit var app: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state
    private var player: MediaPlayer? = null
    private var job: Job? = null
    // Streaming with the screen off: Wi-Fi kept awake while it plays (the player keeps the CPU).
    private val wifi by lazy {
        @Suppress("DEPRECATION")
        app.getSystemService(WifiManager::class.java).createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "OneDrop:listen")
            .apply { setReferenceCounted(false) }
    }

    /** Plays [video] (or pauses / resumes it if it's the one). */
    fun toggle(context: Context, video: YouTube.Video) {
        if (!::app.isInitialized) app = context.applicationContext
        val s = _state.value
        if (s.video?.id == video.id && s.error == null) {
            if (s.playing) pause() else play()
            return
        }
        stop()
        Playback.pause()
        _state.value = State(video = video, loading = true)
        ContextCompat.startForegroundService(app, Intent(app, ListenService::class.java))
        job = scope.launch {
            val stream = runCatching { withContext(Dispatchers.IO) { YouTube.stream(app, video.id) } }.getOrElse {
                Log.w(TAG, "${video.id}: no stream", it)
                _state.update { s -> s.copy(loading = false, error = it.message ?: it.javaClass.simpleName) }
                return@launch
            }
            val p = MediaPlayer()
            player = p
            p.setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build(),
            )
            p.setWakeMode(app, PowerManager.PARTIAL_WAKE_LOCK)
            p.setOnPreparedListener {
                if (player !== it) return@setOnPreparedListener
                _state.update { s -> s.copy(loading = false, duration = it.duration.coerceAtLeast(0)) }
                play()
            }
            p.setOnCompletionListener {
                if (player !== it) return@setOnCompletionListener
                wifi.release()
                _state.update { s -> s.copy(playing = false) }
            }
            p.setOnErrorListener { mp, what, extra ->
                Log.w(TAG, "${video.id}: player error $what / $extra")
                if (player === mp) {
                    wifi.release()
                    _state.update { s -> s.copy(loading = false, playing = false, error = "error $what/$extra") }
                }
                true
            }
            try {
                p.setDataSource(app, Uri.parse(stream.url), stream.headers)
                p.prepareAsync()
            } catch (e: Exception) {
                Log.w(TAG, "${video.id}: can't open the stream", e)
                _state.update { s -> s.copy(loading = false, error = e.message ?: e.javaClass.simpleName) }
            }
        }
    }

    fun play() {
        val p = player ?: return
        if (_state.value.loading) return
        Playback.pause()
        // At the end: from the start again.
        if (p.duration > 0 && p.currentPosition >= p.duration - 500) p.seekTo(0)
        p.start()
        wifi.acquire()
        _state.update { it.copy(playing = true) }
    }

    fun pause() {
        val p = player ?: return
        if (p.isPlaying) p.pause()
        wifi.release()
        _state.update { it.copy(playing = false) }
    }

    /** Milliseconds: where it is (0 until known). */
    fun position(): Int = runCatching { player?.takeIf { !_state.value.loading }?.currentPosition ?: 0 }.getOrDefault(0)

    fun seek(ms: Int) {
        val p = player ?: return
        if (!_state.value.loading) p.seekTo(ms.coerceIn(0, _state.value.duration.coerceAtLeast(0)))
    }

    fun skip(deltaMs: Int) = seek(position() + deltaMs)

    /** Done listening: the player and its notification go. */
    fun stop() {
        job?.cancel()
        job = null
        player?.release()
        player = null
        if (::app.isInitialized) wifi.release()
        _state.value = State()
    }

    private const val TAG = "OneDropListen"
}
