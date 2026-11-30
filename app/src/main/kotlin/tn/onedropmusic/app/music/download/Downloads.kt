package tn.onedropmusic.app.music.download

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tn.onedropmusic.app.music.MusicDb
import tn.onedropmusic.app.music.Song
import java.io.File

/**
 * Whole songs on the phone, to play them offline (not separated): the best audio YouTube has,
 * kept as it comes (Opus or AAC), in the app's own folder (`music/`, removed with the app, not
 * seen by other apps), with its cover. Downloaded one after the other by [DownloadService].
 * Liked Songs and playlists can be kept downloaded: songs added to them later are downloaded too.
 */
object Downloads {
    data class State(
        val queue: List<Song> = emptyList(),
        val current: String? = null,
        /** Of the current song, 0..1. */
        val progress: Float = 0f,
        val failed: Set<String> = emptySet(),
        /** Songs done since the queue was last empty (the notification's "3 of 12"). */
        val done: Int = 0,
    )

    private lateinit var app: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state
    private val _likedDownloaded = MutableStateFlow(false)
    /** Liked Songs kept downloaded. */
    val likedDownloaded: StateFlow<Boolean> = _likedDownloaded

    @OptIn(FlowPreview::class)
    fun init(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        _likedDownloaded.value = prefs().getBoolean(KEY_LIKED, false)
        // A like, a song added to a kept playlist: downloaded too.
        scope.launch { MusicDb.changes.drop(1).debounce(1_500).collect { sync() } }
    }

    private fun prefs() = app.getSharedPreferences("downloads", Context.MODE_PRIVATE)

    fun dir(context: Context): File = File(context.getExternalFilesDir(null), "music").apply { mkdirs() }

    fun isQueued(id: String): Boolean = _state.value.let { s -> s.current == id || s.queue.any { it.id == id } }

    /** Queues the songs not downloaded yet. */
    fun add(songs: List<Song>) {
        val have = MusicDb.downloaded.value
        var added = false
        _state.update { s ->
            val queued = s.queue.map { it.id }.toSet() + listOfNotNull(s.current)
            val new = songs.distinctBy { it.id }.filter { it.id !in have && it.id !in queued }
            if (new.isEmpty()) s else s.copy(queue = s.queue + new, failed = s.failed - new.map { it.id }.toSet()).also { added = true }
        }
        if (added) start()
    }

    private fun start() {
        // From the background (a like in the notification), Android may refuse: the next sync does it.
        runCatching { ContextCompat.startForegroundService(app, Intent(app, DownloadService::class.java)) }
            .onFailure { Log.w(TAG, "download service not started", it) }
    }

    /** Deletes the downloaded files of [songs] (and takes them out of the queue). */
    fun remove(songs: List<Song>) {
        val ids = songs.map { it.id }.toSet()
        _state.update { s -> s.copy(queue = s.queue.filter { it.id !in ids }) }
        val files = MusicDb.downloaded.value.filterKeys { it in ids }
        files.keys.forEach(MusicDb::removeDownload)
        scope.launch(Dispatchers.IO) {
            files.values.forEach { path ->
                val f = File(path)
                f.delete()
                File(f.parentFile, f.nameWithoutExtension + ".jpg").delete()
            }
        }
    }

    fun cancelAll() {
        _state.update { it.copy(queue = emptyList()) }
    }

    fun setLikedDownloaded(on: Boolean) {
        _likedDownloaded.value = on
        prefs().edit().putBoolean(KEY_LIKED, on).apply()
        scope.launch {
            if (on) sync() else remove(MusicDb.likedSongs() - kept(includeLiked = false))
        }
    }

    fun setPlaylistDownloaded(id: Long, on: Boolean) {
        MusicDb.setPlaylistDownload(id, on)
        scope.launch {
            if (on) {
                add(MusicDb.playlistSongs(id))
            } else {
                val others = kept(includeLiked = _likedDownloaded.value, exceptPlaylist = id)
                remove(MusicDb.playlistSongs(id).filter { it !in others })
            }
        }
    }

    /** The songs that must stay downloaded (Liked Songs if kept, the kept playlists). */
    private suspend fun kept(includeLiked: Boolean, exceptPlaylist: Long? = null): Set<Song> = withContext(Dispatchers.IO) {
        val playlists = MusicDb.playlists().filter { it.download && it.id != exceptPlaylist }
        buildSet {
            if (includeLiked) addAll(MusicDb.likedSongs())
            playlists.forEach { addAll(MusicDb.playlistSongs(it.id)) }
        }
    }

    /** Downloads what Liked Songs and the kept playlists have and the phone doesn't. */
    suspend fun sync() {
        val wanted = kept(includeLiked = _likedDownloaded.value)
        if (wanted.isNotEmpty()) add(wanted.toList())
    }

    // ---- for the service -------------------------------------------------------------------------

    internal fun next(): Song? {
        var next: Song? = null
        _state.update { s ->
            next = s.queue.firstOrNull()
            if (next == null) s.copy(current = null, progress = 0f, done = 0) else s.copy(queue = s.queue.drop(1), current = next!!.id, progress = 0f)
        }
        return next
    }

    internal fun progress(p: Float) = _state.update { it.copy(progress = p) }

    internal fun finished(id: String, ok: Boolean) = _state.update { s ->
        s.copy(current = null, progress = 0f, done = s.done + 1, failed = if (ok) s.failed - id else s.failed + id)
    }

    internal fun cancelled(id: String): Boolean = _state.value.current != id

    /** Stops the song being downloaded (the service sees it). */
    fun cancel(id: String) = _state.update { s ->
        if (s.current == id) s.copy(current = null) else s.copy(queue = s.queue.filter { it.id != id })
    }

    private const val TAG = "OneDropDownloads"
    private const val KEY_LIKED = "liked"
}
