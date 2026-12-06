@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package tn.onedropmusic.app.video

import android.content.Context
import android.os.Looper
import android.view.TextureView
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.PlayerMessage
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tn.onedropmusic.app.music.player.Music
import tn.onedropmusic.app.player.Playback
import kotlin.math.roundToInt

/**
 * The video open in the video player: ExoPlayer, the video and its sound (two files, played
 * together), the tempo by Signalsmith Stretch ([TempoRenderersFactory]), an A-B loop. No
 * transpose, chords, key or BPM: nothing is separated or analysed. It lives while the player is
 * open; it pauses when the app is left or the screen goes off (VideoPlayerScreen).
 */
object VideoPlayer {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var player: ExoPlayer? = null
    private var loopMessage: PlayerMessage? = null

    data class UiState(
        val video: Video? = null,
        val ready: Boolean = false,
        val error: String? = null,
        val playing: Boolean = false,
        val duration: Double = 0.0,
        /** Width / height of the picture (1 until it's known). */
        val aspect: Float = 1f,
        /** The tempo, in percent of the original. */
        val tempo: Int = 100,
        val loopOn: Boolean = false,
        val loopA: Double = 0.0,
        val loopB: Double = 0.0,
        /** The sound's waveform: min/max pairs in [-1, 1] (empty until made). */
        val peaks: FloatArray = FloatArray(0),
    )

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state

    private val listener = object : Player.Listener {
        // Playing as the user asked, not as ExoPlayer is this instant: each loop's jump back to A
        // buffers a moment, and the button shouldn't flicker.
        private fun syncPlaying() {
            val p = player ?: return
            val playing = p.playWhenReady && p.playbackState != Player.STATE_ENDED && p.playbackState != Player.STATE_IDLE
            _state.update { it.copy(playing = playing) }
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) = syncPlaying()

        override fun onPlaybackStateChanged(playbackState: Int) {
            val p = player ?: return
            syncPlaying()
            when (playbackState) {
                Player.STATE_READY -> {
                    val duration = p.duration.takeIf { it != C.TIME_UNSET }?.div(1000.0) ?: _state.value.video?.duration ?: 0.0
                    if (!_state.value.ready) {
                        _state.update { it.copy(ready = true, duration = duration, loopA = LOOP_START, loopB = duration) }
                    }
                }
                Player.STATE_ENDED -> {
                    val s = _state.value
                    if (s.loopOn) {  // B at the very end: the loop goes round from there
                        p.seekTo((s.loopA * 1000).toLong())
                        p.play()
                    }
                }
                else -> Unit
            }
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            if (videoSize.width > 0 && videoSize.height > 0) {
                val aspect = videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height
                _state.update { it.copy(aspect = aspect) }
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            _state.update { it.copy(error = error.message ?: error.errorCodeName, playing = false) }
        }
    }

    /** Opens [video] and plays it. */
    fun open(context: Context, video: Video) {
        if (_state.value.video?.id == video.id && player != null) {
            play()
            return
        }
        close()
        val app = context.applicationContext
        val p = ExoPlayer.Builder(app, TempoRenderersFactory(app))
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
                /* handleAudioFocus = */ true,
            )
            .setHandleAudioBecomingNoisy(true)
            .setSeekParameters(androidx.media3.exoplayer.SeekParameters.EXACT)
            .build()
        p.addListener(listener)
        val files = DefaultDataSource.Factory(app)
        fun source(file: java.io.File) = ProgressiveMediaSource.Factory(files).createMediaSource(MediaItem.fromUri(android.net.Uri.fromFile(file)))
        val audio = video.audioFile
        p.setMediaSource(if (audio != null) MergingMediaSource(source(video.videoFile), source(audio)) else source(video.videoFile))
        p.prepare()
        player = p
        _state.value = UiState(video = video, duration = video.duration, loopB = video.duration)
        play()
        scope.launch {
            val peaks = withContext(Dispatchers.IO) { Peaks.of(video) }
            if (_state.value.video?.id == video.id) _state.update { it.copy(peaks = peaks) }
        }
    }

    fun attach(view: TextureView) {
        player?.setVideoTextureView(view)
    }

    fun detach(view: TextureView) {
        player?.clearVideoTextureView(view)
    }

    /** Seconds being heard. */
    fun position(): Double = (player?.currentPosition ?: 0L) / 1000.0

    fun play() {
        val p = player ?: return
        // The other players (they'd also stop through audio focus).
        Music.pause()
        Playback.pause()
        if (p.playbackState == Player.STATE_ENDED) p.seekTo(if (_state.value.loopOn) (_state.value.loopA * 1000).toLong() else 0L)
        p.play()
    }

    fun pause() {
        player?.pause()
    }

    fun togglePlay() = if (_state.value.playing) pause() else play()

    fun seek(seconds: Double) {
        player?.seekTo((seconds.coerceIn(0.0, _state.value.duration) * 1000).toLong())
    }

    fun skip(delta: Double) {
        val duration = _state.value.duration
        if (duration <= 0) return
        val now = position()
        seek(if (delta < 0) maxOf(0.0, now + delta) else (now + delta) % duration)
    }

    // Tempo: in percent, by 5, from 25 % up to the original.
    fun changeTempo(delta: Int) = setTempo(_state.value.tempo + delta)

    fun resetTempo() = setTempo(100)

    private fun setTempo(percent: Int) {
        val t = (percent / 5.0).roundToInt() * 5
        val tempo = t.coerceIn(MIN_TEMPO, 100)
        _state.update { it.copy(tempo = tempo) }
        player?.playbackParameters = PlaybackParameters(tempo / 100f)
    }

    fun toggleLoop() {
        val s = _state.value
        val on = !s.loopOn
        val (a, b) = if (on) s.loopA to s.loopB else LOOP_START to s.duration
        _state.update { it.copy(loopOn = on, loopA = a, loopB = b) }
        armLoop()
        if (on) {
            val now = position()
            if (now < a || now >= b) seek(a)  // as the stem player: a playhead outside A-B goes to A
        }
    }

    /** Moves A (or B) to [seconds], keeping at least [MIN_LOOP] between them. */
    fun setLoopPoint(isA: Boolean, seconds: Double) {
        val s = _state.value
        val a = if (isA) seconds.coerceIn(LOOP_START, s.loopB - MIN_LOOP) else s.loopA
        val b = if (isA) s.loopB else seconds.coerceIn(s.loopA + MIN_LOOP, s.duration)
        _state.update { it.copy(loopA = a, loopB = b) }
        armLoop()
    }

    /**
     * Back to A each time the playhead reaches B: a message ExoPlayer delivers at that position (on
     * the main thread), kept for every pass. [checkLoop] catches what it misses.
     */
    private fun armLoop() {
        loopMessage?.cancel()
        loopMessage = null
        val p = player ?: return
        val s = _state.value
        if (!s.loopOn || s.loopB >= s.duration - 0.05) return  // B at the end: STATE_ENDED does it
        loopMessage = p.createMessage { _, _ -> if (_state.value.loopOn) p.seekTo((_state.value.loopA * 1000).toLong()) }
            .setLooper(Looper.getMainLooper())
            .setPosition((s.loopB * 1000).toLong())
            .setDeleteAfterDelivery(false)
            .send()
    }

    /** Called every frame by the screen: a playhead past B (a message missed) goes back to A. */
    fun checkLoop(position: Double) {
        val s = _state.value
        if (s.loopOn && s.playing && position > s.loopB + 0.15 && position < s.duration - 0.05) seek(s.loopA)
    }

    /** Stops and lets the video go (the player closed, or the video deleted). */
    fun close() {
        loopMessage?.cancel()
        loopMessage = null
        player?.removeListener(listener)
        player?.release()
        player = null
        _state.value = UiState()
    }

    const val MIN_TEMPO = 25
    private const val LOOP_START = 0.01  // as the stem player
    private const val MIN_LOOP = 0.5     // seconds between A and B
}
