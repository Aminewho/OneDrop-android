package tn.onedropmusic.app.music

import org.json.JSONArray
import org.json.JSONObject

/*
 * What the catalog (YouTube Music, python/onedrop_music.py) gives: songs, artists, albums,
 * playlists, in the JSON shapes that file documents. Songs are YouTube videos: [Song.id] is the
 * video id yt-dlp streams and downloads.
 */

data class Name(val id: String?, val name: String)

/** Anything a shelf, a search or the library lists. */
sealed interface Item {
    val id: String
    val title: String
    val thumbnail: String?
}

data class Song(
    override val id: String,
    override val title: String,
    val artists: List<Name>,
    val album: Name? = null,
    /** Seconds, when known. */
    val duration: Int? = null,
    override val thumbnail: String? = null,
    val explicit: Boolean = false,
    /** A music video rather than the official audio. */
    val isVideo: Boolean = false,
) : Item {
    val artistLine: String get() = artists.joinToString(", ") { it.name }
}

data class ArtistRef(
    override val id: String,
    val name: String,
    override val thumbnail: String? = null,
    val subtitle: String? = null,
) : Item {
    override val title: String get() = name
}

data class AlbumRef(
    override val id: String,
    override val title: String,
    val artists: List<Name> = emptyList(),
    val year: String? = null,
    val kind: String = "Album",
    override val thumbnail: String? = null,
    val playlistId: String? = null,
    val explicit: Boolean = false,
) : Item {
    val artistLine: String get() = artists.joinToString(", ") { it.name }
}

data class PlaylistRef(
    override val id: String,
    override val title: String,
    val subtitle: String? = null,
    override val thumbnail: String? = null,
) : Item

data class ArtistPage(
    val id: String,
    val name: String,
    val banner: String?,
    val thumbnail: String?,
    val subscribers: String?,
    val monthlyListeners: String?,
    val description: String?,
    val radioId: String?,
    val shuffleId: String?,
    val songsPlaylistId: String?,
    val songs: List<Song>,
    val albums: List<AlbumRef>,
    val singles: List<AlbumRef>,
    val related: List<ArtistRef>,
    val moreAlbums: More?,
    val moreSingles: More?,
) {
    /** Where the full list of albums (or singles) is. */
    data class More(val browseId: String, val params: String)

    val ref: ArtistRef get() = ArtistRef(id, name, thumbnail, subscribers)
}

data class AlbumPage(
    val id: String,
    val title: String,
    val kind: String,
    val year: String?,
    val artists: List<Name>,
    val thumbnail: String?,
    val playlistId: String?,
    val duration: Int?,
    val explicit: Boolean,
    val tracks: List<Song>,
    val related: List<AlbumRef>,
) {
    val ref: AlbumRef get() = AlbumRef(id, title, artists, year, kind, thumbnail, playlistId, explicit)
    val artistLine: String get() = artists.joinToString(", ") { it.name }
}

data class PlaylistPage(
    val id: String,
    val title: String,
    val author: String?,
    val description: String?,
    val thumbnail: String?,
    val count: Int?,
    val tracks: List<Song>,
) {
    val ref: PlaylistRef get() = PlaylistRef(id, title, author, thumbnail)
}

data class Shelf(val title: String, val items: List<Item>)

data class Mood(val group: String, val title: String, val params: String)

data class SearchAll(val top: Item?, val items: List<Item>)

data class Radio(val tracks: List<Song>, val related: String?)

data class Related(val songs: List<Song>, val playlists: List<PlaylistRef>, val artists: List<ArtistRef>)

/** Google's image servers take the size in the address ("…=w544-h544-l90-rj"): asks for [px]. */
fun sized(url: String?, px: Int): String? =
    url?.replace(Regex("=w(\\d+)-h(\\d+)")) { m ->
        if (m.groupValues[1] == m.groupValues[2]) "=w$px-h$px" else m.value
    }

// ---- JSON ----------------------------------------------------------------------------------------

internal object ItemJson {
    private fun JSONObject.str(key: String): String? =
        if (isNull(key)) null else optString(key).takeIf { it.isNotEmpty() && it != "null" }

    private fun JSONObject.int(key: String): Int? = if (isNull(key) || !has(key)) null else optDouble(key).takeIf { !it.isNaN() }?.toInt()

    private inline fun <T> JSONArray?.list(read: (JSONObject) -> T?): List<T> =
        if (this == null) emptyList() else (0 until length()).mapNotNull { i -> optJSONObject(i)?.let(read) }

    private fun names(a: JSONArray?): List<Name> = a.list { o -> o.str("name")?.let { Name(o.str("id"), it) } }

    fun song(o: JSONObject): Song? {
        val id = o.str("id") ?: return null
        return Song(
            id = id,
            title = o.str("title") ?: id,
            artists = names(o.optJSONArray("artists")),
            album = o.optJSONObject("album")?.let { a -> a.str("name")?.let { Name(a.str("id"), it) } },
            duration = o.int("duration"),
            thumbnail = o.str("thumbnail"),
            explicit = o.optBoolean("explicit"),
            isVideo = o.str("type") == "video",
        )
    }

    fun artist(o: JSONObject): ArtistRef? {
        val id = o.str("id") ?: return null
        return ArtistRef(id, o.str("name") ?: return null, o.str("thumbnail"), o.str("subtitle"))
    }

    fun album(o: JSONObject): AlbumRef? {
        val id = o.str("id") ?: return null
        return AlbumRef(
            id = id,
            title = o.str("title") ?: "",
            artists = names(o.optJSONArray("artists")),
            year = o.str("year"),
            kind = o.str("kind") ?: "Album",
            thumbnail = o.str("thumbnail"),
            playlistId = o.str("playlistId"),
            explicit = o.optBoolean("explicit"),
        )
    }

    fun playlist(o: JSONObject): PlaylistRef? {
        val id = o.str("id") ?: return null
        return PlaylistRef(id, o.str("title") ?: "", o.str("subtitle"), o.str("thumbnail"))
    }

    fun item(o: JSONObject): Item? = when (o.str("type")) {
        "song", "video" -> song(o)
        "artist" -> artist(o)
        "album" -> album(o)
        "playlist" -> playlist(o)
        else -> null
    }

    fun songs(a: JSONArray?): List<Song> = a.list(::song)
    fun items(a: JSONArray?): List<Item> = a.list(::item)

    fun searchAll(o: JSONObject) = SearchAll(o.optJSONObject("top")?.let(::item), items(o.optJSONArray("items")))

    fun artistPage(o: JSONObject): ArtistPage {
        fun more(key: String) = o.optJSONObject(key)?.let { m ->
            val b = m.str("browseId")
            val p = m.str("params")
            if (b != null && p != null) ArtistPage.More(b, p) else null
        }
        return ArtistPage(
            id = o.getString("id"),
            name = o.str("name") ?: "",
            banner = o.str("banner"),
            thumbnail = o.str("thumbnail"),
            subscribers = o.str("subscribers"),
            monthlyListeners = o.str("monthlyListeners"),
            description = o.str("description"),
            radioId = o.str("radioId"),
            shuffleId = o.str("shuffleId"),
            songsPlaylistId = o.str("songsPlaylistId"),
            songs = songs(o.optJSONArray("songs")),
            albums = o.optJSONArray("albums").list(::album),
            singles = o.optJSONArray("singles").list(::album),
            related = o.optJSONArray("related").list(::artist),
            moreAlbums = more("moreAlbums"),
            moreSingles = more("moreSingles"),
        )
    }

    fun albums(a: JSONArray?): List<AlbumRef> = a.list(::album)

    fun albumPage(o: JSONObject) = AlbumPage(
        id = o.getString("id"),
        title = o.str("title") ?: "",
        kind = o.str("kind") ?: "Album",
        year = o.str("year"),
        artists = names(o.optJSONArray("artists")),
        thumbnail = o.str("thumbnail"),
        playlistId = o.str("playlistId"),
        duration = o.int("duration"),
        explicit = o.optBoolean("explicit"),
        tracks = songs(o.optJSONArray("tracks")),
        related = albums(o.optJSONArray("related")),
    )

    fun playlistPage(o: JSONObject) = PlaylistPage(
        id = o.getString("id"),
        title = o.str("title") ?: "",
        author = o.str("author"),
        description = o.str("description"),
        thumbnail = o.str("thumbnail"),
        count = o.int("count"),
        tracks = songs(o.optJSONArray("tracks")),
    )

    fun radio(o: JSONObject) = Radio(songs(o.optJSONArray("tracks")), o.str("related"))

    fun related(o: JSONObject) = Related(
        songs(o.optJSONArray("songs")),
        o.optJSONArray("playlists").list(::playlist),
        o.optJSONArray("artists").list(::artist),
    )

    fun shelves(a: JSONArray): List<Shelf> = a.list { o -> Shelf(o.str("title") ?: "", items(o.optJSONArray("items"))) }

    fun moods(a: JSONArray): List<Mood> = a.list { o ->
        val title = o.str("title") ?: return@list null
        Mood(o.str("group") ?: "", title, o.str("params") ?: return@list null)
    }

    // The other way, to store items (the database, the home's cache, the player's queue).

    private fun names(list: List<Name>) = JSONArray().apply { list.forEach { put(JSONObject().put("id", it.id ?: JSONObject.NULL).put("name", it.name)) } }

    fun toJson(item: Item): JSONObject = when (item) {
        is Song -> JSONObject()
            .put("type", if (item.isVideo) "video" else "song")
            .put("id", item.id).put("title", item.title)
            .put("artists", names(item.artists))
            .put("album", item.album?.let { JSONObject().put("id", it.id ?: JSONObject.NULL).put("name", it.name) } ?: JSONObject.NULL)
            .put("duration", item.duration ?: JSONObject.NULL)
            .put("thumbnail", item.thumbnail ?: JSONObject.NULL)
            .put("explicit", item.explicit)
        is ArtistRef -> JSONObject()
            .put("type", "artist").put("id", item.id).put("name", item.name)
            .put("thumbnail", item.thumbnail ?: JSONObject.NULL).put("subtitle", item.subtitle ?: JSONObject.NULL)
        is AlbumRef -> JSONObject()
            .put("type", "album").put("id", item.id).put("title", item.title)
            .put("artists", names(item.artists)).put("year", item.year ?: JSONObject.NULL).put("kind", item.kind)
            .put("thumbnail", item.thumbnail ?: JSONObject.NULL).put("playlistId", item.playlistId ?: JSONObject.NULL)
            .put("explicit", item.explicit)
        is PlaylistRef -> JSONObject()
            .put("type", "playlist").put("id", item.id).put("title", item.title)
            .put("subtitle", item.subtitle ?: JSONObject.NULL).put("thumbnail", item.thumbnail ?: JSONObject.NULL)
    }

    fun toJson(items: List<Item>): JSONArray = JSONArray().apply { items.forEach { put(toJson(it)) } }

    fun names(json: String?): List<Name> = runCatching { names(JSONArray(json ?: "[]")) }.getOrDefault(emptyList())
    fun namesJson(list: List<Name>): String = names(list).toString()
}
