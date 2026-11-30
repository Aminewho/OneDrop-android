package tn.onedropmusic.app.music

import android.content.Context
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import tn.onedropmusic.app.youtube.YouTube

/**
 * YouTube Music's catalog, without an account (python/onedrop_music.py, ytmusicapi): search,
 * artists, albums, playlists, radio, related songs, moods. Each call suspends on the IO threads;
 * its answer is kept 10 minutes, so going back to a page is instant.
 */
object Catalog {
    private lateinit var app: Context
    private const val TTL_MS = 10 * 60_000L
    private val cache = LruCache<String, Pair<Long, Any>>(64)

    fun init(context: Context) {
        app = context.applicationContext
    }

    /** The app, for the calls that need it (yt-dlp's). */
    val appContext: Context get() = app

    private suspend fun <T : Any> call(key: String, parse: (String) -> T, vararg args: Any?): T {
        val now = System.currentTimeMillis()
        synchronized(cache) {
            cache.get(key)?.let { (at, value) ->
                @Suppress("UNCHECKED_CAST")
                if (now - at < TTL_MS) return value as T
            }
        }
        return withContext(Dispatchers.IO) {
            val function = key.substringBefore('|')
            val text = YouTube.python(app, "onedrop_music").callAttr(function, *args).toString()
            parse(text).also { synchronized(cache) { cache.put(key, System.currentTimeMillis() to it) } }
        }
    }

    suspend fun searchAll(query: String): SearchAll =
        call("search|all|$query", { ItemJson.searchAll(JSONObject(it)) }, query, "all", 20)

    /** [kind]: songs, videos, artists, albums or playlists. */
    suspend fun search(query: String, kind: String): List<Item> =
        call("search|$kind|$query", { ItemJson.items(JSONArray(it)) }, query, kind, 20)

    suspend fun suggestions(query: String): List<String> = call("suggestions|$query", { text ->
        val a = JSONArray(text)
        (0 until a.length()).map { a.getString(it) }
    }, query)

    suspend fun artist(id: String): ArtistPage = call("artist_page|$id", { ItemJson.artistPage(JSONObject(it)) }, id)

    suspend fun artistAlbums(more: ArtistPage.More, artist: ArtistRef): List<AlbumRef> =
        call("artist_albums|${more.browseId}|${more.params}", { ItemJson.albums(JSONArray(it)) }, more.browseId, more.params, artist.id, artist.name)

    suspend fun album(id: String): AlbumPage = call("album_page|$id", { ItemJson.albumPage(JSONObject(it)) }, id)

    suspend fun playlist(id: String): PlaylistPage = call("playlist_page|$id", { ItemJson.playlistPage(JSONObject(it)) }, id, 300)

    /** YouTube Music's radio from a song (songs like it). */
    suspend fun radio(songId: String): Radio = call("radio|$songId", { ItemJson.radio(JSONObject(it)) }, songId, null, 50)

    /** A radio playlist (an artist's radioId). */
    suspend fun radioPlaylist(playlistId: String): Radio = call("radio|-|$playlistId", { ItemJson.radio(JSONObject(it)) }, null, playlistId, 100)

    /** A song's "related" lists (its id from [Radio.related]). */
    suspend fun related(browseId: String): Related = call("related|$browseId", { ItemJson.related(JSONObject(it)) }, browseId)

    suspend fun home(): List<Shelf> = call("home|", { ItemJson.shelves(JSONArray(it)) }, 8)

    suspend fun moods(): List<Mood> = call("moods|", { ItemJson.moods(JSONArray(it)) })

    suspend fun moodPlaylists(params: String): List<Item> = call("mood_playlists|$params", { ItemJson.items(JSONArray(it)) }, params, 60)

    /** A country's most played artists ("ZZ": the world). */
    suspend fun chartArtists(country: String): List<ArtistRef> =
        call("chart_artists|$country", { ItemJson.items(JSONArray(it)).filterIsInstance<ArtistRef>() }, country)
}
