package tn.onedropmusic.app.metronome

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * The metronome, for the whole app: the desktop's (OneDropMusic/client/src/hooks/useMetronome.ts),
 * independent of the song: its own BPM (30-300, set by hand, by tapping, or from the song), beats
 * per bar with a level each (normal, accent, silent: tap a beat to cycle), subdivisions, three
 * sounds, a volume. Settings are kept between launches; it keeps going with the screen off
 * ([MetronomeService]) until stopped.
 */
object Metronome {
    const val MIN_BPM = 30
    const val MAX_BPM = 300
    val BEATS = listOf(2, 3, 4, 5, 6)   // the desktop's time signatures
    val SUBDIVISIONS = listOf(1, 2, 3, 4)  // quarter, eighths, triplets, sixteenths
    const val SILENT = 0
    const val NORMAL = 1
    const val ACCENT = 2

    enum class Sound { CLASSIC, WOODBLOCK, BEEP }

    data class State(
        val running: Boolean = false,
        val bpm: Int = 120,
        val volume: Float = 0.5f,
        val beats: Int = 4,
        val levels: List<Int> = defaultLevels(4),
        val subdivision: Int = 1,
        val sound: Sound = Sound.CLASSIC,
        /** Briefly true after each tap, for the button's flash. */
        val tapped: Boolean = false,
        /** The output couldn't open. */
        val failed: Boolean = false,
    )

    private lateinit var app: Context
    // The engine, made on first use with the settings so far (its library is the separation's
    // too, with ONNX Runtime: not loaded at every launch for nothing).
    private var engine = 0L
    private val handle: Long
        get() {
            if (engine == 0L) {
                engine = NativeMetronome.nativeCreate()
                val s = _state.value
                NativeMetronome.nativeSetBpm(engine, s.bpm.toDouble())
                NativeMetronome.nativeSetVolume(engine, s.volume)
                NativeMetronome.nativeSetBeats(engine, s.beats)
                s.levels.forEachIndexed { i, level -> NativeMetronome.nativeSetLevel(engine, i, level) }
                NativeMetronome.nativeSetSubdivision(engine, s.subdivision)
                NativeMetronome.nativeSetSound(engine, s.sound.ordinal)
            }
            return engine
        }

    /** [change] on the engine, if it's made (else it gets the state when it is). */
    private inline fun engine(change: (Long) -> Unit) {
        if (engine != 0L) change(engine)
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state
    private val taps = ArrayDeque<Long>()
    private var tapFlash: Job? = null

    /** Once, with any context: the saved settings. */
    fun init(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        val prefs = prefs()
        val beats = prefs.getInt("beats", 4).takeIf { it in BEATS } ?: 4
        val levels = prefs.getString("levels", null)?.split(',')?.mapNotNull { it.toIntOrNull()?.coerceIn(SILENT, ACCENT) }
            ?.takeIf { it.size == beats } ?: defaultLevels(beats)
        _state.value = State(
            bpm = prefs.getInt("bpm", 120).coerceIn(MIN_BPM, MAX_BPM),
            volume = prefs.getFloat("volume", 0.5f).coerceIn(0f, 1f),
            beats = beats,
            levels = levels,
            subdivision = prefs.getInt("subdivision", 1).takeIf { it in SUBDIVISIONS } ?: 1,
            sound = Sound.entries.getOrElse(prefs.getInt("sound", 0)) { Sound.CLASSIC },
        )
    }

    fun toggle() = if (_state.value.running) stop() else start()

    fun start() {
        if (_state.value.running) return
        if (!NativeMetronome.nativeStart(handle)) {
            _state.update { it.copy(failed = true) }
            return
        }
        _state.update { it.copy(running = true, failed = false) }
        ContextCompat.startForegroundService(app, Intent(app, MetronomeService::class.java))
    }

    fun stop() {
        if (!_state.value.running) return
        engine { NativeMetronome.nativeStop(it) }
        _state.update { it.copy(running = false) }  // the service follows and goes
    }

    /** The main beat being heard (0-based), -1 when stopped. */
    fun heardBeat(): Int = if (_state.value.running && engine != 0L) NativeMetronome.nativeHeardBeat(engine) else -1

    fun setBpm(bpm: Int) {
        val b = bpm.coerceIn(MIN_BPM, MAX_BPM)
        if (b == _state.value.bpm) return
        _state.update { it.copy(bpm = b) }
        engine { NativeMetronome.nativeSetBpm(it, b.toDouble()) }
        save()
    }

    fun nudge(delta: Int) = setBpm(_state.value.bpm + delta)

    /** The song's tempo as played (its BPM at the current speed), rounded as the desktop's BPM is. */
    fun setFromSong(songBpm: Double) = setBpm(songBpm.roundToInt())

    fun setVolume(volume: Float) {
        _state.update { it.copy(volume = volume.coerceIn(0f, 1f)) }
        engine { NativeMetronome.nativeSetVolume(it, _state.value.volume) }
        save()
    }

    /** A new bar length: its accents start over (as the desktop). */
    fun setBeats(beats: Int) {
        val levels = defaultLevels(beats)
        _state.update { it.copy(beats = beats, levels = levels) }
        engine { h -> levels.forEachIndexed { i, level -> NativeMetronome.nativeSetLevel(h, i, level) } }
        engine { NativeMetronome.nativeSetBeats(it, beats) }
        save()
    }

    /** Normal → accent → silent → normal. */
    fun cycleLevel(beat: Int) {
        val levels = _state.value.levels.toMutableList()
        if (beat !in levels.indices) return
        levels[beat] = when (levels[beat]) {
            NORMAL -> ACCENT
            ACCENT -> SILENT
            else -> NORMAL
        }
        _state.update { it.copy(levels = levels) }
        engine { NativeMetronome.nativeSetLevel(it, beat, levels[beat]) }
        save()
    }

    fun setSubdivision(subdivision: Int) {
        _state.update { it.copy(subdivision = subdivision) }
        engine { NativeMetronome.nativeSetSubdivision(it, subdivision) }
        save()
    }

    fun setSound(sound: Sound) {
        _state.update { it.copy(sound = sound) }
        engine { NativeMetronome.nativeSetSound(it, sound.ordinal) }
        save()
    }

    /** Tap tempo, as the desktop: the average of the last 8 taps; a pause over 2 s starts over. */
    fun tap() {
        val now = SystemClock.elapsedRealtime()
        if (taps.isNotEmpty() && now - taps.last() > TAP_RESET_MS) taps.clear()
        taps.addLast(now)
        if (taps.size > MAX_TAPS) taps.removeFirst()
        if (taps.size >= 2) {
            val average = (taps.last() - taps.first()).toDouble() / (taps.size - 1)
            setBpm((60_000 / average).roundToInt())
        }
        _state.update { it.copy(tapped = true) }
        tapFlash?.cancel()
        tapFlash = scope.launch {
            delay(150)
            _state.update { it.copy(tapped = false) }
        }
    }

    private fun prefs() = app.getSharedPreferences("metronome", Context.MODE_PRIVATE)

    private fun save() {
        val s = _state.value
        prefs().edit {
            putInt("bpm", s.bpm)
            putFloat("volume", s.volume)
            putInt("beats", s.beats)
            putString("levels", s.levels.joinToString(","))
            putInt("subdivision", s.subdivision)
            putInt("sound", s.sound.ordinal)
        }
    }

    fun defaultLevels(beats: Int) = List(beats) { if (it == 0) ACCENT else NORMAL }

    private const val TAP_RESET_MS = 2000L
    private const val MAX_TAPS = 8
}
