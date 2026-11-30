package tn.onedropmusic.app.music

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** A playlist the user made. */
data class Playlist(val id: Long, val name: String, val count: Int, val covers: List<String>, val download: Boolean, val updated: Long)

/** One listen: [listenedMs] of [durationMs]; [skipped] when left within the first 30 s. */
data class Play(val songId: String, val at: Long, val listenedMs: Long, val durationMs: Long, val skipped: Boolean)

/**
 * Where a queue came from (an album, an artist, a playlist, Liked Songs, a mix…): what Home's
 * "Recently played" shows, and what Now Playing names.
 */
data class Origin(val kind: Kind, val id: String, val title: String, val thumbnail: String? = null) {
    enum class Kind { ALBUM, ARTIST, PLAYLIST, MY_PLAYLIST, LIKED, MIX, RADIO, SONG, DOWNLOADS, SEARCH }

    fun toJson(): JSONObject = JSONObject().put("kind", kind.name).put("id", id).put("title", title).put("thumbnail", thumbnail ?: JSONObject.NULL)

    companion object {
        fun fromJson(o: JSONObject): Origin? = runCatching {
            Origin(Kind.valueOf(o.getString("kind")), o.getString("id"), o.getString("title"), o.optString("thumbnail").takeIf { !o.isNull("thumbnail") && it.isNotEmpty() })
        }.getOrNull()
    }
}

/**
 * The user's music, on the phone only (SQLite, no account): liked songs, playlists, followed
 * artists, saved albums and playlists, downloads, what was played (for the recommendations), hidden songs and
 * artists, recent searches. The sets the screens show everywhere (♥, followed, saved, downloaded)
 * are kept in memory as flows; writes happen on one background thread, in order.
 */
object MusicDb {
    private lateinit var helper: Helper
    private val db: SQLiteDatabase get() = helper.writableDatabase
    @OptIn(ExperimentalCoroutinesApi::class)
    private val io = Dispatchers.IO.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + io)

    private val _liked = MutableStateFlow<Set<String>>(emptySet())
    val liked: StateFlow<Set<String>> = _liked
    private val _followed = MutableStateFlow<Set<String>>(emptySet())
    val followed: StateFlow<Set<String>> = _followed
    /** Saved albums and YouTube Music playlists (their ids). */
    private val _saved = MutableStateFlow<Set<String>>(emptySet())
    val saved: StateFlow<Set<String>> = _saved
    private val _hidden = MutableStateFlow<Set<String>>(emptySet())
    val hidden: StateFlow<Set<String>> = _hidden
    /** Downloaded songs: id → file. */
    private val _downloaded = MutableStateFlow<Map<String, String>>(emptyMap())
    val downloaded: StateFlow<Map<String, String>> = _downloaded
    /** Bumped by every write: lists (playlists, library) read again. */
    private val _changes = MutableStateFlow(0)
    val changes: StateFlow<Int> = _changes

    fun init(context: Context) {
        if (::helper.isInitialized) return
        helper = Helper(context.applicationContext)
        scope.launch {
            _liked.value = ids("SELECT song_id FROM likes")
            _followed.value = ids("SELECT id FROM artists")
            _saved.value = ids("SELECT id FROM saved")
            _hidden.value = ids("SELECT id FROM hidden")
            _downloaded.value = db.rawQuery("SELECT song_id, path FROM downloads", null).use { c ->
                buildMap { while (c.moveToNext()) put(c.getString(0), c.getString(1)) }
            }
            changed()
        }
    }

    private fun ids(sql: String): Set<String> = db.rawQuery(sql, null).use { c -> buildSet { while (c.moveToNext()) add(c.getString(0)) } }

    private fun changed() = _changes.update { it + 1 }

    private fun write(block: SQLiteDatabase.() -> Unit) {
        scope.launch {
            db.beginTransaction()
            try {
                db.block()
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
            changed()
        }
    }

    private suspend fun <T> read(block: SQLiteDatabase.() -> T): T = withContext(io) { db.block() }

    // ---- songs ---------------------------------------------------------------------------------

    private fun SQLiteDatabase.putSong(song: Song) {
        insertWithOnConflict("songs", null, ContentValues().apply {
            put("id", song.id)
            put("title", song.title)
            put("artists", ItemJson.namesJson(song.artists))
            put("album_id", song.album?.id)
            put("album", song.album?.name)
            put("duration", song.duration)
            put("thumbnail", song.thumbnail)
            put("explicit", if (song.explicit) 1 else 0)
            put("video", if (song.isVideo) 1 else 0)
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    private const val SONG_COLUMNS = "s.id, s.title, s.artists, s.album_id, s.album, s.duration, s.thumbnail, s.explicit, s.video"

    private fun Cursor.song(from: Int = 0) = Song(
        id = getString(from),
        title = getString(from + 1),
        artists = ItemJson.names(getString(from + 2)),
        album = if (isNull(from + 4)) null else Name(getString(from + 3), getString(from + 4)),
        duration = if (isNull(from + 5)) null else getInt(from + 5),
        thumbnail = getString(from + 6),
        explicit = getInt(from + 7) != 0,
        isVideo = getInt(from + 8) != 0,
    )

    private fun SQLiteDatabase.songs(sql: String, vararg args: String): List<Song> =
        rawQuery(sql, args).use { c -> buildList { while (c.moveToNext()) add(c.song()) } }

    /** Songs by id, in that order, for those known (played, liked, in a playlist, downloaded). */
    suspend fun songs(ids: List<String>): List<Song> = read {
        if (ids.isEmpty()) return@read emptyList()
        val byId = ids.distinct().chunked(500).flatMap { chunk ->
            songs("SELECT $SONG_COLUMNS FROM songs s WHERE s.id IN (${chunk.joinToString(",") { "?" }})", *chunk.toTypedArray())
        }.associateBy { it.id }
        ids.mapNotNull { byId[it] }
    }

    fun remember(songs: List<Song>) = write { songs.forEach { putSong(it) } }

    // ---- liked songs ---------------------------------------------------------------------------

    fun setLiked(song: Song, liked: Boolean) {
        _liked.update { if (liked) it + song.id else it - song.id }
        write {
            if (liked) {
                putSong(song)
                insertWithOnConflict("likes", null, ContentValues().apply {
                    put("song_id", song.id)
                    put("at", System.currentTimeMillis())
                }, SQLiteDatabase.CONFLICT_IGNORE)
            } else {
                delete("likes", "song_id = ?", arrayOf(song.id))
            }
        }
    }

    /** Newest first. */
    suspend fun likedSongs(): List<Song> = read {
        songs("SELECT $SONG_COLUMNS FROM likes l JOIN songs s ON s.id = l.song_id ORDER BY l.at DESC")
    }

    // ---- playlists -----------------------------------------------------------------------------

    suspend fun playlists(): List<Playlist> = read {
        rawQuery("SELECT id, name, download, updated FROM playlists ORDER BY updated DESC", null).use { c ->
            buildList {
                while (c.moveToNext()) {
                    val id = c.getLong(0)
                    val count = rawQuery("SELECT COUNT(*) FROM playlist_songs WHERE playlist_id = ?", arrayOf(id.toString())).use { it.moveToFirst(); it.getInt(0) }
                    val covers = rawQuery(
                        "SELECT DISTINCT s.thumbnail FROM playlist_songs p JOIN songs s ON s.id = p.song_id " +
                            "WHERE p.playlist_id = ? AND s.thumbnail IS NOT NULL ORDER BY p.position LIMIT 4",
                        arrayOf(id.toString()),
                    ).use { t -> buildList { while (t.moveToNext()) add(t.getString(0)) } }
                    add(Playlist(id, c.getString(1), count, covers, c.getInt(2) != 0, c.getLong(3)))
                }
            }
        }
    }

    suspend fun playlist(id: Long): Playlist? = playlists().firstOrNull { it.id == id }

    suspend fun playlistSongs(id: Long): List<Song> = read {
        songs("SELECT $SONG_COLUMNS FROM playlist_songs p JOIN songs s ON s.id = p.song_id WHERE p.playlist_id = ? ORDER BY p.position", id.toString())
    }

    /** A new playlist, with [songs] in it if given; its id. */
    suspend fun createPlaylist(name: String, songs: List<Song> = emptyList()): Long = withContext(io) {
        val now = System.currentTimeMillis()
        val id = db.insert("playlists", null, ContentValues().apply {
            put("name", name)
            put("created", now)
            put("updated", now)
        })
        if (songs.isNotEmpty()) addToPlaylistNow(id, songs)
        changed()
        id
    }

    fun renamePlaylist(id: Long, name: String) = write {
        update("playlists", ContentValues().apply {
            put("name", name)
            put("updated", System.currentTimeMillis())
        }, "id = ?", arrayOf(id.toString()))
    }

    fun deletePlaylist(id: Long) = write {
        delete("playlist_songs", "playlist_id = ?", arrayOf(id.toString()))
        delete("playlists", "id = ?", arrayOf(id.toString()))
    }

    fun setPlaylistDownload(id: Long, on: Boolean) = write {
        update("playlists", ContentValues().apply { put("download", if (on) 1 else 0) }, "id = ?", arrayOf(id.toString()))
    }

    /** Adds [songs] at the end (those already in it are left where they are). */
    fun addToPlaylist(id: Long, songs: List<Song>) {
        scope.launch {
            addToPlaylistNow(id, songs)
            changed()
        }
    }

    private fun addToPlaylistNow(id: Long, songs: List<Song>) {
        db.beginTransaction()
        try {
            val present = db.rawQuery("SELECT song_id FROM playlist_songs WHERE playlist_id = ?", arrayOf(id.toString())).use { c ->
                buildSet { while (c.moveToNext()) add(c.getString(0)) }
            }
            var position = db.rawQuery("SELECT COALESCE(MAX(position), -1) FROM playlist_songs WHERE playlist_id = ?", arrayOf(id.toString()))
                .use { it.moveToFirst(); it.getInt(0) }
            val now = System.currentTimeMillis()
            songs.distinctBy { it.id }.filter { it.id !in present }.forEach { song ->
                db.putSong(song)
                db.insert("playlist_songs", null, ContentValues().apply {
                    put("playlist_id", id)
                    put("position", ++position)
                    put("song_id", song.id)
                    put("added", now)
                })
            }
            db.update("playlists", ContentValues().apply { put("updated", now) }, "id = ?", arrayOf(id.toString()))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun removeFromPlaylist(id: Long, songId: String) = write {
        delete("playlist_songs", "playlist_id = ? AND song_id = ?", arrayOf(id.toString(), songId))
        renumber(id, null)
    }

    /** Moves the song at [from] to [to] (positions in the list as shown). */
    fun movePlaylistSong(id: Long, from: Int, to: Int) = write {
        val order = rawQuery("SELECT song_id FROM playlist_songs WHERE playlist_id = ? ORDER BY position", arrayOf(id.toString()))
            .use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }.toMutableList()
        if (from !in order.indices || to !in order.indices) return@write
        order.add(to, order.removeAt(from))
        renumber(id, order)
    }

    private fun SQLiteDatabase.renumber(id: Long, order: List<String>?) {
        val ids = order ?: rawQuery("SELECT song_id FROM playlist_songs WHERE playlist_id = ? ORDER BY position", arrayOf(id.toString()))
            .use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
        ids.forEachIndexed { i, songId ->
            update("playlist_songs", ContentValues().apply { put("position", i) }, "playlist_id = ? AND song_id = ?", arrayOf(id.toString(), songId))
        }
        update("playlists", ContentValues().apply { put("updated", System.currentTimeMillis()) }, "id = ?", arrayOf(id.toString()))
    }

    /** The songs of all the user's playlists (a song in two is there twice). */
    suspend fun allPlaylistSongs(): List<Song> = read {
        songs("SELECT $SONG_COLUMNS FROM playlist_songs p JOIN songs s ON s.id = p.song_id")
    }

    /** The playlists to keep downloaded, with their songs (Downloads checks them after each change). */
    suspend fun downloadedPlaylistSongs(): List<Song> = read {
        songs("SELECT $SONG_COLUMNS FROM playlist_songs p JOIN playlists l ON l.id = p.playlist_id JOIN songs s ON s.id = p.song_id WHERE l.download = 1")
    }

    // ---- followed artists, saved albums -------------------------------------------------------------

    fun setFollowed(artist: ArtistRef, on: Boolean) {
        _followed.update { if (on) it + artist.id else it - artist.id }
        write {
            if (on) {
                insertWithOnConflict("artists", null, ContentValues().apply {
                    put("id", artist.id)
                    put("json", ItemJson.toJson(artist).toString())
                    put("at", System.currentTimeMillis())
                }, SQLiteDatabase.CONFLICT_REPLACE)
            } else {
                delete("artists", "id = ?", arrayOf(artist.id))
            }
        }
    }

    suspend fun followedArtists(): List<ArtistRef> = read {
        rawQuery("SELECT json FROM artists ORDER BY at DESC", null).use { c ->
            buildList { while (c.moveToNext()) ItemJson.artist(JSONObject(c.getString(0)))?.let(::add) }
        }
    }

    /** Saves an album or a YouTube Music playlist into the library (or takes it out). */
    fun setSaved(item: Item, on: Boolean) {
        _saved.update { if (on) it + item.id else it - item.id }
        write {
            if (on) {
                insertWithOnConflict("saved", null, ContentValues().apply {
                    put("id", item.id)
                    put("json", ItemJson.toJson(item).toString())
                    put("at", System.currentTimeMillis())
                }, SQLiteDatabase.CONFLICT_REPLACE)
            } else {
                delete("saved", "id = ?", arrayOf(item.id))
            }
        }
    }

    /** Albums and playlists saved, newest first. */
    suspend fun savedItems(): List<Item> = read {
        rawQuery("SELECT json FROM saved ORDER BY at DESC", null).use { c ->
            buildList { while (c.moveToNext()) ItemJson.item(JSONObject(c.getString(0)))?.let(::add) }
        }
    }

    suspend fun savedAlbums(): List<AlbumRef> = savedItems().filterIsInstance<AlbumRef>()

    // ---- plays (for the recommendations) -------------------------------------------------------------

    fun logPlay(song: Song, listenedMs: Long, durationMs: Long, skipped: Boolean) = write {
        putSong(song)
        insert("plays", null, ContentValues().apply {
            put("song_id", song.id)
            put("at", System.currentTimeMillis())
            put("listened", listenedMs)
            put("duration", durationMs)
            put("skipped", if (skipped) 1 else 0)
        })
    }

    suspend fun plays(sinceMs: Long): List<Play> = read {
        rawQuery("SELECT song_id, at, listened, duration, skipped FROM plays WHERE at >= ? ORDER BY at DESC", arrayOf(sinceMs.toString())).use { c ->
            buildList { while (c.moveToNext()) add(Play(c.getString(0), c.getLong(1), c.getLong(2), c.getLong(3), c.getInt(4) != 0)) }
        }
    }

    // ---- hidden ("Not interested") -----------------------------------------------------------------

    fun setHidden(id: String, kind: String, on: Boolean) {
        _hidden.update { if (on) it + id else it - id }
        write {
            if (on) {
                insertWithOnConflict("hidden", null, ContentValues().apply {
                    put("id", id)
                    put("kind", kind)
                    put("at", System.currentTimeMillis())
                }, SQLiteDatabase.CONFLICT_REPLACE)
            } else {
                delete("hidden", "id = ?", arrayOf(id))
            }
        }
    }

    // ---- downloads -----------------------------------------------------------------------------

    fun addDownload(song: Song, path: String, bytes: Long) {
        _downloaded.update { it + (song.id to path) }
        write {
            putSong(song)
            insertWithOnConflict("downloads", null, ContentValues().apply {
                put("song_id", song.id)
                put("path", path)
                put("bytes", bytes)
                put("at", System.currentTimeMillis())
            }, SQLiteDatabase.CONFLICT_REPLACE)
        }
    }

    fun removeDownload(songId: String) {
        _downloaded.update { it - songId }
        write { delete("downloads", "song_id = ?", arrayOf(songId)) }
    }

    /** Newest first. */
    suspend fun downloadedSongs(): List<Song> = read {
        songs("SELECT $SONG_COLUMNS FROM downloads d JOIN songs s ON s.id = d.song_id ORDER BY d.at DESC")
    }

    suspend fun downloadedBytes(): Long = read {
        rawQuery("SELECT COALESCE(SUM(bytes), 0) FROM downloads", null).use { it.moveToFirst(); it.getLong(0) }
    }

    // ---- recently played (Home) and recent searches (Search) --------------------------------------------

    fun addRecentlyPlayed(origin: Origin) = putRecent("played", "${origin.kind}:${origin.id}", origin.toJson().toString(), keep = 30)

    suspend fun recentlyPlayed(limit: Int = 20): List<Origin> =
        recent("played", limit).mapNotNull { Origin.fromJson(JSONObject(it)) }

    fun addRecentSearch(item: Item) = putRecent("search", "${item.javaClass.simpleName}:${item.id}", ItemJson.toJson(item).toString(), keep = 20)

    fun removeRecentSearch(item: Item) = write { delete("recent", "key = ?", arrayOf("search:${item.javaClass.simpleName}:${item.id}")) }

    fun clearRecentSearches() = write { delete("recent", "kind = ?", arrayOf("search")) }

    suspend fun recentSearches(limit: Int = 20): List<Item> =
        recent("search", limit).mapNotNull { ItemJson.item(JSONObject(it)) }

    private fun putRecent(kind: String, key: String, json: String, keep: Int) = write {
        insertWithOnConflict("recent", null, ContentValues().apply {
            put("key", "$kind:$key")
            put("kind", kind)
            put("json", json)
            put("at", System.currentTimeMillis())
        }, SQLiteDatabase.CONFLICT_REPLACE)
        execSQL("DELETE FROM recent WHERE kind = ? AND key NOT IN (SELECT key FROM recent WHERE kind = ? ORDER BY at DESC LIMIT $keep)", arrayOf(kind, kind))
    }

    private suspend fun recent(kind: String, limit: Int): List<String> = read {
        rawQuery("SELECT json FROM recent WHERE kind = ? ORDER BY at DESC LIMIT $limit", arrayOf(kind)).use { c ->
            buildList { while (c.moveToNext()) add(c.getString(0)) }
        }
    }

    // ---- small saved values (the home's cache, the queue) ---------------------------------------------

    suspend fun value(key: String): String? = read {
        rawQuery("SELECT value FROM kv WHERE key = ?", arrayOf(key)).use { c -> if (c.moveToFirst()) c.getString(0) else null }
    }

    fun putValue(key: String, value: String) {
        scope.launch {
            db.insertWithOnConflict("kv", null, ContentValues().apply {
                put("key", key)
                put("value", value)
            }, SQLiteDatabase.CONFLICT_REPLACE)
        }
    }

    private class Helper(context: Context) : SQLiteOpenHelper(context, "music.db", null, 1) {
        override fun onCreate(db: SQLiteDatabase) {
            listOf(
                "CREATE TABLE songs(id TEXT PRIMARY KEY, title TEXT NOT NULL, artists TEXT NOT NULL, album_id TEXT, album TEXT, " +
                    "duration INTEGER, thumbnail TEXT, explicit INTEGER NOT NULL DEFAULT 0, video INTEGER NOT NULL DEFAULT 0)",
                "CREATE TABLE likes(song_id TEXT PRIMARY KEY, at INTEGER NOT NULL)",
                "CREATE TABLE playlists(id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL, created INTEGER NOT NULL, " +
                    "updated INTEGER NOT NULL, download INTEGER NOT NULL DEFAULT 0)",
                "CREATE TABLE playlist_songs(playlist_id INTEGER NOT NULL, position INTEGER NOT NULL, song_id TEXT NOT NULL, added INTEGER NOT NULL)",
                "CREATE INDEX playlist_songs_order ON playlist_songs(playlist_id, position)",
                "CREATE TABLE artists(id TEXT PRIMARY KEY, json TEXT NOT NULL, at INTEGER NOT NULL)",
                "CREATE TABLE saved(id TEXT PRIMARY KEY, json TEXT NOT NULL, at INTEGER NOT NULL)",
                "CREATE TABLE plays(id INTEGER PRIMARY KEY AUTOINCREMENT, song_id TEXT NOT NULL, at INTEGER NOT NULL, " +
                    "listened INTEGER NOT NULL, duration INTEGER NOT NULL, skipped INTEGER NOT NULL)",
                "CREATE INDEX plays_at ON plays(at)",
                "CREATE TABLE hidden(id TEXT PRIMARY KEY, kind TEXT NOT NULL, at INTEGER NOT NULL)",
                "CREATE TABLE downloads(song_id TEXT PRIMARY KEY, path TEXT NOT NULL, bytes INTEGER NOT NULL, at INTEGER NOT NULL)",
                "CREATE TABLE recent(key TEXT PRIMARY KEY, kind TEXT NOT NULL, json TEXT NOT NULL, at INTEGER NOT NULL)",
                "CREATE TABLE kv(key TEXT PRIMARY KEY, value TEXT NOT NULL)",
            ).forEach(db::execSQL)
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
    }
}
