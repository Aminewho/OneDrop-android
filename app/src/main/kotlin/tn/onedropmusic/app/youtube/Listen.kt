package tn.onedropmusic.app.youtube

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.util.Log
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
 * time; the song in the player pauses meanwhile. Stops when the search screen goes or the app goes
 * to the background (no service keeps it).
 */
object Listen {
    data class State(
        val video: YouTube.Video? = null,
        val loading: Boolean = false,
        val playing: Boolean = false,
        val error: String? = null,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state
    private var player: MediaPlayer? = null
    private var job: Job? = null

    /** Plays [video] (or pauses / resumes it if it's the one). */
    fun toggle(context: Context, video: YouTube.Video) {
        val s = _state.value
        if (s.video?.id == video.id && s.error == null) {
            val p = player ?: return  // still finding it
            if (p.isPlaying) pause() else resume()
            return
        }
        stop()
        Playback.pause()
        _state.value = State(video = video, loading = true)
        val app = context.applicationContext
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
            p.setOnPreparedListener {
                if (player !== it) return@setOnPreparedListener
                it.start()
                _state.update { s -> s.copy(loading = false, playing = true) }
            }
            p.setOnCompletionListener { if (player === it) _state.update { s -> s.copy(playing = false) } }
            p.setOnErrorListener { mp, what, extra ->
                Log.w(TAG, "${video.id}: player error $what / $extra")
                if (player === mp) _state.update { s -> s.copy(loading = false, playing = false, error = "error $what/$extra") }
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

    fun pause() {
        val p = player ?: return
        if (p.isPlaying) p.pause()
        _state.update { it.copy(playing = false) }
    }

    private fun resume() {
        val p = player ?: return
        Playback.pause()
        if (_state.value.loading) return
        // At the end: from the start again.
        if (p.duration > 0 && p.currentPosition >= p.duration - 500) p.seekTo(0)
        p.start()
        _state.update { it.copy(playing = true) }
    }

    /** Milliseconds: where it is and how long (0 until known). */
    fun position(): Int = runCatching { player?.takeIf { !_state.value.loading }?.currentPosition ?: 0 }.getOrDefault(0)
    fun duration(): Int = runCatching { player?.takeIf { !_state.value.loading }?.duration?.coerceAtLeast(0) ?: 0 }.getOrDefault(0)

    fun seek(ms: Int) {
        val p = player ?: return
        if (!_state.value.loading) p.seekTo(ms)
    }

    fun stop() {
        job?.cancel()
        job = null
        player?.release()
        player = null
        _state.value = State()
    }

    private const val TAG = "OneDropListen"
}
