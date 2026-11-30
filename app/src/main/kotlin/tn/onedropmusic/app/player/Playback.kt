package tn.onedropmusic.app.player

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tn.onedropmusic.app.audio.NativePlayer
import tn.onedropmusic.app.audio.PcmCache
import tn.onedropmusic.app.library.Track
import tn.onedropmusic.app.music.Transpose
import tn.onedropmusic.app.music.player.Music
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * The song being played, for the whole app: the player screen shows it and drives it, and
 * [PlaybackService] keeps it playing with the app in the background or the screen locked (media
 * notification, lock-screen and earbud controls, audio focus). It lives as long as the process, not
 * as long as a screen.
 *
 * The desktop Separator's rules (pages/Separator.tsx, hooks/useBpm.ts, lib/transpose.ts): tempo from
 * the detected BPM, down to 40 and back up to it; transposition −12…+12, not the drums; the vocals
 * keep their formants; −5 s / +5 s (wrapping at the end); an A-B loop over the whole song until its
 * markers move.
 */
object Playback {
    private lateinit var app: Context
    private val cache by lazy { PcmCache(app) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var player: NativePlayer? = null
    private var watcher: Job? = null

    data class StemState(val name: String, val gain: Float = DEFAULT_GAIN, val muted: Boolean = false, val solo: Boolean = false)

    data class UiState(
        val track: Track? = null,
        val loading: Boolean = false,
        val error: String? = null,
        val duration: Double = 0.0,
        val playing: Boolean = false,
        val stems: List<StemState> = emptyList(),
        /** The mix's waveform: min/max pairs in [-1, 1]. */
        val waveform: FloatArray = FloatArray(0),
        val bpm: Double? = null,
        val semitones: Int = 0,
        val loopOn: Boolean = false,
        val loopA: Double = 0.0,
        val loopB: Double = 0.0,
    ) {
        val originalBpm: Double? get() = track?.bpm
        val tempoRatio: Double get() = bpm?.let { b -> originalBpm?.let { b / it } } ?: 1.0
        val shownKey: String? get() = track?.key?.let { Transpose.transposeKey(it, semitones) }
    }

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state

    /** Once, with any context (the application's is kept). */
    fun init(context: Context) {
        if (!::app.isInitialized) app = context.applicationContext
    }

    fun open(track: Track) {
        if (_state.value.track?.id == track.id && _state.value.error == null) return
        player?.close()
        player = null
        watcher?.cancel()
        _state.value = UiState(track = track, loading = true, bpm = track.bpm, stems = track.stems.map { StemState(it) })
        scope.launch {
            val started = System.nanoTime()
            val (opened, error) = withContext(Dispatchers.IO) {
                cache.prepare(track)
                val p = NativePlayer()
                val error = p.open(track.stems.map { stem ->
                    NativePlayer.Stem(
                        opus = track.stemFile(stem),
                        pcmCache = cache.fileFor(track, stem),
                        pitched = Transpose.isPitchedStem(stem),
                        formants = stem == "vocals",
                    )
                })
                if (error != null) {
                    p.close()
                    null to error
                } else {
                    p to null
                }
            }
            if (_state.value.track?.id != track.id) {  // another song was opened meanwhile
                opened?.close()
                return@launch
            }
            if (opened == null) {
                _state.update { it.copy(loading = false, error = error) }
                return@launch
            }
            player = opened
            val duration = opened.duration
            Log.i(TAG, "${track.id}: ready in %.2f s".format((System.nanoTime() - started) / 1e9))
            _state.update {
                it.copy(
                    loading = false,
                    duration = duration,
                    waveform = mixWaveform((0 until track.stems.size).map { i -> opened.peaks(i) }),
                    loopA = LOOP_START,
                    loopB = duration,
                )
            }
        }
    }

    /** Seconds being heard. */
    fun position(): Double = player?.position ?: 0.0

    /** The engine stops by itself at the end of the song: follow it. */
    fun syncPlaying() {
        val p = player ?: return
        val playing = p.playing
        if (playing != _state.value.playing) _state.update { it.copy(playing = playing) }
    }

    fun play() {
        val p = player ?: return
        if (_state.value.playing) return
        Music.pause()  // the music player (they also pause each other through audio focus)
        p.play()
        _state.update { it.copy(playing = true) }
        // Keeps the music going outside the app; the service follows [state] from there.
        ContextCompat.startForegroundService(app, Intent(app, PlaybackService::class.java))
        watcher?.cancel()
        watcher = scope.launch {  // the end of the song, with no screen to notice it
            while (isActive && _state.value.playing) {
                delay(500)
                syncPlaying()
            }
        }
    }

    fun pause() {
        val p = player ?: return
        if (!_state.value.playing) return
        p.pause()
        _state.update { it.copy(playing = false) }
    }

    fun togglePlay() = if (_state.value.playing) pause() else play()

    fun seek(seconds: Double) {
        player?.seek(seconds.coerceIn(0.0, _state.value.duration))
    }

    fun skip(delta: Double) {
        val duration = _state.value.duration
        if (duration <= 0) return
        val now = position()
        seek(if (delta < 0) max(0.0, now + delta) else (now + delta) % duration)
    }

    // Tempo: from the detected BPM, down to 40 and back up to it, by 1 BPM (the desktop's buttons).
    fun changeBpm(delta: Double) {
        val original = _state.value.originalBpm ?: return
        val current = _state.value.bpm ?: original
        val next = ((current + delta) * 10).roundToInt() / 10.0
        setBpm(next.coerceIn(MIN_BPM, original))
    }

    fun resetBpm() {
        _state.value.originalBpm?.let(::setBpm)
    }

    private fun setBpm(bpm: Double) {
        _state.update { it.copy(bpm = bpm) }
        player?.setRate(_state.value.tempoRatio)
    }

    fun transpose(delta: Int) = setSemitones(_state.value.semitones + delta)
    fun resetTranspose() = setSemitones(0)

    private fun setSemitones(semitones: Int) {
        val st = Transpose.clampSemitones(semitones.toDouble())
        _state.update { it.copy(semitones = st) }
        player?.setSemitones(st)
    }

    fun toggleLoop() {
        val s = _state.value
        val on = !s.loopOn
        val (a, b) = if (on) s.loopA to s.loopB else LOOP_START to s.duration
        _state.update { it.copy(loopOn = on, loopA = a, loopB = b) }
        player?.setLoop(on, a, b)
        if (on) {
            val now = position()
            if (now < a || now >= b) seek(a)  // as the desktop: a playhead outside A-B goes to A
        }
    }

    /** Moves A (or B) to [seconds], keeping at least [MIN_LOOP] between them. */
    fun setLoopPoint(isA: Boolean, seconds: Double) {
        val s = _state.value
        val a = if (isA) seconds.coerceIn(LOOP_START, s.loopB - MIN_LOOP) else s.loopA
        val b = if (isA) s.loopB else seconds.coerceIn(s.loopA + MIN_LOOP, s.duration)
        _state.update { it.copy(loopA = a, loopB = b) }
        player?.setLoop(s.loopOn, a, b)
    }

    fun setStemGain(index: Int, gain: Float) {
        updateStem(index) { it.copy(gain = gain) }
        player?.setStemGain(index, gain)
    }

    fun toggleMute(index: Int) {
        val muted = !_state.value.stems[index].muted
        updateStem(index) { it.copy(muted = muted) }
        player?.setStemMuted(index, muted)
    }

    fun toggleSolo(index: Int) {
        val solo = !_state.value.stems[index].solo
        updateStem(index) { it.copy(solo = solo) }
        player?.setStemSolo(index, solo)
    }

    private fun updateStem(index: Int, change: (StemState) -> StemState) {
        _state.update { s -> s.copy(stems = s.stems.mapIndexed { i, st -> if (i == index) change(st) else st }) }
    }

    fun stats(): String = player?.stats ?: ""

    /** Stops and lets the song go (its notification dismissed, or the song deleted). */
    fun close() {
        watcher?.cancel()
        player?.close()
        player = null
        _state.value = UiState()
    }

    private const val TAG = "OneDropPlayer"
    const val DEFAULT_GAIN = 0.8f  // the desktop's starting volume
    const val MIN_BPM = 40.0
    const val LOOP_START = 0.01   // the desktop's A when the loop covers the whole song
    const val MIN_LOOP = 0.5      // seconds between A and B

    /** The stems' waveforms summed, scaled so the loudest point fills the height. */
    fun mixWaveform(stems: List<FloatArray>): FloatArray {
        if (stems.isEmpty()) return FloatArray(0)
        val out = FloatArray(stems.minOf { it.size })
        for (s in stems) for (i in out.indices) out[i] += s[i]
        val peak = out.maxOfOrNull { abs(it) }?.takeIf { it > 0f } ?: 1f
        for (i in out.indices) out[i] /= peak
        return out
    }
}
