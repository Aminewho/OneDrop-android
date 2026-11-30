package tn.onedropmusic.app.music.player

import android.content.ComponentName
import android.content.Context
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONObject
import tn.onedropmusic.app.music.ArtistRef
import tn.onedropmusic.app.music.Catalog
import tn.onedropmusic.app.music.MusicDb
import tn.onedropmusic.app.music.Origin
import tn.onedropmusic.app.music.Song
import tn.onedropmusic.app.music.recs.Recommender
import tn.onedropmusic.app.player.Playback

/**
 * The screens' side of the music player ([MusicService]): what plays, the queue, and the actions
 * (play an album from a song, shuffle, play next, add to queue, radio…). Everything goes through
 * a Media3 controller, connected once when the app starts.
 */
object Music {
    data class State(
        val connected: Boolean = false,
        val song: Song? = null,
        val index: Int = -1,
        val queue: List<Song> = emptyList(),
        val playing: Boolean = false,
        /** Waiting for the audio (YouTube's address, the network). */
        val loading: Boolean = false,
        /** Milliseconds, 0 until known. */
        val duration: Long = 0,
        val shuffle: Boolean = false,
        val repeat: Int = Player.REPEAT_MODE_OFF,
        val origin: Origin? = null,
        val error: String? = null,
        val hasNext: Boolean = false,
        /** The queue's indices that play after the current one, in order (shuffled when shuffle is on). */
        val upNext: List<Int> = emptyList(),
        /** For each index: put there with "Add to queue" / "Play next". */
        val queued: List<Boolean> = emptyList(),
    )

    private lateinit var app: Context
    private var controller: MediaController? = null
    private val pending = mutableListOf<(MediaController) -> Unit>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state
    /** Songs by id, so the queue isn't read again from each item at every change. */
    private val songs = HashMap<String, Song>()

    fun connect(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        scope.launch {
            MusicDb.value(KEY_ORIGIN)?.let { o -> _state.update { it.copy(origin = runCatching { Origin.fromJson(JSONObject(o)) }.getOrNull()) } }
        }
        val future = MediaController.Builder(app, SessionToken(app, ComponentName(app, MusicService::class.java))).buildAsync()
        future.addListener({
            val c = runCatching { future.get() }.getOrNull() ?: return@addListener
            controller = c
            c.addListener(object : Player.Listener {
                override fun onEvents(player: Player, events: Player.Events) = refresh()
            })
            refresh()
            pending.forEach { it(c) }
            pending.clear()
        }, ContextCompat.getMainExecutor(app))
    }

    private fun withController(block: (MediaController) -> Unit) {
        controller?.let(block) ?: pending.add(block)
    }

    private fun MediaItem.cachedSong(): Song? = songs[mediaId] ?: song()?.also { songs[mediaId] = it }

    private fun refresh() {
        val c = controller ?: return
        val items = (0 until c.mediaItemCount).map { c.getMediaItemAt(it) }
        val queue = items.map { it.cachedSong() ?: Song(it.mediaId, it.mediaId, emptyList()) }
        val song = c.currentMediaItem?.cachedSong()
        val upNext = buildList {
            val timeline = c.currentTimeline
            var i = c.currentMediaItemIndex
            while (size < 300 && !timeline.isEmpty) {
                i = timeline.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, c.shuffleModeEnabled)
                if (i == C.INDEX_UNSET) break
                add(i)
            }
        }
        _state.update {
            it.copy(
                connected = true,
                song = song,
                index = c.currentMediaItemIndex,
                queue = queue,
                playing = c.isPlaying,
                loading = c.playWhenReady && c.playbackState == Player.STATE_BUFFERING,
                duration = c.duration.takeIf { d -> d > 0 } ?: (song?.duration?.times(1000L) ?: 0L),
                shuffle = c.shuffleModeEnabled,
                repeat = c.repeatMode,
                error = c.playerError?.let { e -> e.message ?: e.errorCodeName },
                hasNext = c.hasNextMediaItem(),
                upNext = upNext,
                queued = items.map { item -> item.queued },
            )
        }
    }

    /** Milliseconds into the song. */
    fun position(): Long = controller?.currentPosition?.coerceAtLeast(0) ?: 0

    /** Plays [list] from [start] (the song tapped in an album, a playlist…); [origin] names where it's from. */
    fun play(list: List<Song>, start: Int = 0, origin: Origin? = null, shuffle: Boolean = false) {
        if (list.isEmpty()) return
        list.forEach { songs[it.id] = it }
        Playback.pause()
        setOrigin(origin)
        withController { c ->
            c.shuffleModeEnabled = shuffle
            val first = if (shuffle && start == 0) list.indices.random() else start.coerceIn(list.indices)
            c.setMediaItems(list.map { it.toMediaItem() }, first, 0)
            c.prepare()
            c.play()
        }
    }

    private fun setOrigin(origin: Origin?) {
        _state.update { it.copy(origin = origin) }
        if (origin != null) {
            MusicDb.putValue(KEY_ORIGIN, origin.toJson().toString())
            MusicDb.addRecentlyPlayed(origin)
        }
    }

    fun resume() = withController { c ->
        Playback.pause()
        if (c.playbackState == Player.STATE_IDLE) c.prepare()
        if (c.playbackState == Player.STATE_ENDED) c.seekToDefaultPosition(0)
        c.play()
    }

    fun pause() {
        controller?.pause()
    }

    fun toggle() {
        if (_state.value.playing) pause() else resume()
    }

    fun next() = withController { c ->
        c.seekToNextMediaItem()
        if (c.playbackState == Player.STATE_IDLE) c.prepare()
    }

    /** As in every music app: back to the start of the song, or the previous one in its first seconds. */
    fun previous() = withController { c ->
        c.seekToPrevious()
        if (c.playbackState == Player.STATE_IDLE) c.prepare()
    }

    fun seek(ms: Long) = withController { it.seekTo(ms.coerceAtLeast(0)) }

    fun skipTo(index: Int) = withController { c ->
        if (index in 0 until c.mediaItemCount) {
            c.seekToDefaultPosition(index)
            if (c.playbackState == Player.STATE_IDLE) c.prepare()
            c.play()
        }
    }

    fun setShuffle(on: Boolean) = withController { it.shuffleModeEnabled = on }

    /** Off → all → one → off. */
    fun cycleRepeat() = withController { c ->
        c.repeatMode = when (c.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
    }

    /** Right after the song playing. Nothing plays yet: these songs, now. */
    fun playNext(list: List<Song>) {
        if (list.isEmpty()) return
        list.forEach { songs[it.id] = it }
        withController { c ->
            if (c.mediaItemCount == 0) return@withController play(list)
            c.addMediaItems(c.currentMediaItemIndex + 1, list.map { it.toMediaItem(queued = true) })
        }
    }

    /** After the songs already added to the queue, before the rest of the album or playlist. */
    fun addToQueue(list: List<Song>) {
        if (list.isEmpty()) return
        list.forEach { songs[it.id] = it }
        withController { c ->
            if (c.mediaItemCount == 0) return@withController play(list)
            var at = c.currentMediaItemIndex + 1
            while (at < c.mediaItemCount && c.getMediaItemAt(at).queued) at++
            c.addMediaItems(at, list.map { it.toMediaItem(queued = true) })
        }
    }

    fun removeFromQueue(index: Int) = withController { c -> if (index in 0 until c.mediaItemCount && index != c.currentMediaItemIndex) c.removeMediaItem(index) }

    fun moveInQueue(from: Int, to: Int) = withController { c ->
        if (from in 0 until c.mediaItemCount && to in 0 until c.mediaItemCount) c.moveMediaItem(from, to)
    }

    /** Songs like [song], from YouTube Music's radio, starting with it. */
    fun startRadio(song: Song) {
        play(listOf(song), origin = Origin(Origin.Kind.RADIO, song.id, song.title, song.thumbnail))
        scope.launch {
            val radio = runCatching { Catalog.radio(song.id) }.getOrNull() ?: return@launch
            val rest = Recommender.forAutoplay(radio.tracks, setOf(song.id))
            rest.forEach { songs[it.id] = it }
            withController { c -> c.addMediaItems(rest.map { it.toMediaItem() }) }
        }
    }

    /** The artist's radio: their songs and songs like them. */
    fun startArtistRadio(artist: ArtistRef, radioId: String) {
        scope.launch {
            val radio = runCatching { Catalog.radioPlaylist(radioId) }.getOrNull() ?: return@launch
            play(Recommender.forAutoplay(radio.tracks, emptySet()), origin = Origin(Origin.Kind.ARTIST, artist.id, artist.name, artist.thumbnail))
        }
    }

    fun toggleLike(song: Song) = MusicDb.setLiked(song, song.id !in MusicDb.liked.value)

    private const val KEY_ORIGIN = "origin"
}
