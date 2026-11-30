package tn.onedropmusic.app.music.recs

import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import tn.onedropmusic.app.music.ArtistPage
import tn.onedropmusic.app.music.Catalog
import tn.onedropmusic.app.music.ItemJson
import tn.onedropmusic.app.music.MusicDb
import tn.onedropmusic.app.music.Radio
import tn.onedropmusic.app.music.Related
import java.util.Calendar

/**
 * Home's personal shelves ([Recommender.Feed]), kept in the database: shown at once, made again
 * in the background when older than 12 hours or after 10 new likes, plays or follows; Discover
 * once a week (Mondays).
 */
object HomeFeed {
    data class State(
        val feed: Recommender.Feed? = null,
        val building: Boolean = false,
        /** Nothing to go on yet (no plays, likes or followed artists): Home asks for artists. */
        val coldStart: Boolean = false,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state
    private val mutex = Mutex()

    private const val KEY = "home_feed"
    private const val MAX_AGE_MS = 12 * 3_600_000L
    private const val ACTIVITY_STEP = 10

    private val sources = object : Recommender.Sources {
        override suspend fun radio(songId: String): Radio? = Catalog.radio(songId)
        override suspend fun related(browseId: String): Related? = Catalog.related(browseId)
        override suspend fun artist(id: String): ArtistPage? = Catalog.artist(id)
    }

    /** Reads what the user did (the database), as a [Taste]. */
    suspend fun taste(): Taste {
        val now = System.currentTimeMillis()
        val plays = MusicDb.plays(now - 180L * 86_400_000L)
        val followed = MusicDb.followedArtists()
        return Taste.build(
            now = now,
            plays = plays,
            playedSongs = MusicDb.songs(plays.map { it.songId }.distinct()),
            liked = MusicDb.likedSongs(),
            inPlaylists = MusicDb.allPlaylistSongs(),
            downloaded = MusicDb.downloadedSongs(),
            followed = followed.map { it.id }.toSet(),
            followedNames = followed.associate { it.id to it.name },
            savedAlbumArtists = MusicDb.savedAlbums().flatMap { it.artists },
            hidden = MusicDb.hidden.value,
        )
    }

    /** Shows the kept feed, and makes it again if it's old (or [force]). */
    suspend fun refresh(force: Boolean = false) = mutex.withLock {
        if (_state.value.feed == null) load()?.let { _state.value = _state.value.copy(feed = it.feed) }
        val taste = taste()
        val activity = activity(taste)
        _state.value = _state.value.copy(coldStart = taste.isEmpty)
        if (taste.isEmpty) return@withLock
        val now = System.currentTimeMillis()
        val stale = force || savedBuiltAt == 0L || now - savedBuiltAt > MAX_AGE_MS || activity - savedActivity >= ACTIVITY_STEP
        if (!stale) return@withLock
        val week = week(now)
        val keepDiscover = !force && savedWeek == week && _state.value.feed?.discover != null
        _state.value = _state.value.copy(building = true)
        try {
            val feed = Recommender.feed(taste, sources, discover = !keepDiscover)
                .let { if (keepDiscover) it.copy(discover = _state.value.feed?.discover) else it }
            _state.value = _state.value.copy(feed = feed)
            savedBuiltAt = now
            savedActivity = activity
            savedWeek = week
            save(feed, now, activity, week)
        } catch (e: Exception) {
            Log.w("OneDropHome", "feed not made", e)
        } finally {
            _state.value = _state.value.copy(building = false)
        }
    }

    private var savedBuiltAt = 0L
    private var savedActivity = 0
    private var savedWeek = 0L

    private fun activity(t: Taste): Int = t.played.size + t.songScore.size + t.followed.size

    /** Weeks since an epoch Monday: Discover changes when it changes. */
    fun week(now: Long): Long {
        val c = Calendar.getInstance().apply { timeInMillis = now }
        val offset = c.get(Calendar.ZONE_OFFSET) + c.get(Calendar.DST_OFFSET)
        // 1970-01-05 was a Monday.
        return (now + offset - 4 * 86_400_000L) / (7 * 86_400_000L)
    }

    private class Saved(val feed: Recommender.Feed, val builtAt: Long, val activity: Int, val week: Long)

    private suspend fun load(): Saved? = runCatching {
        val o = JSONObject(MusicDb.value(KEY) ?: return null)
        fun mix(m: JSONObject) = Mix(
            m.getString("id"), m.getString("title"), m.getString("subtitle"),
            ItemJson.songs(m.getJSONArray("songs")),
            m.getJSONArray("covers").let { a -> (0 until a.length()).map { a.getString(it) } },
        )
        val feed = Recommender.Feed(
            mixes = o.getJSONArray("mixes").let { a -> (0 until a.length()).map { mix(a.getJSONObject(it)) } },
            discover = o.optJSONObject("discover")?.let(::mix),
            suggestedArtists = ItemJson.items(o.getJSONArray("suggested")).filterIsInstance<tn.onedropmusic.app.music.ArtistRef>(),
            topArtists = ItemJson.items(o.getJSONArray("top")).filterIsInstance<tn.onedropmusic.app.music.ArtistRef>(),
        )
        Saved(feed, o.getLong("builtAt"), o.getInt("activity"), o.getLong("week")).also {
            savedBuiltAt = it.builtAt
            savedActivity = it.activity
            savedWeek = it.week
        }
    }.getOrNull()

    private fun save(feed: Recommender.Feed, builtAt: Long, activity: Int, week: Long) {
        fun mix(m: Mix) = JSONObject().put("id", m.id).put("title", m.title).put("subtitle", m.subtitle)
            .put("songs", ItemJson.toJson(m.songs)).put("covers", JSONArray(m.covers))
        val o = JSONObject()
            .put("mixes", JSONArray().apply { feed.mixes.forEach { put(mix(it)) } })
            .put("discover", feed.discover?.let(::mix) ?: JSONObject.NULL)
            .put("suggested", ItemJson.toJson(feed.suggestedArtists))
            .put("top", ItemJson.toJson(feed.topArtists))
            .put("builtAt", builtAt).put("activity", activity).put("week", week)
        MusicDb.putValue(KEY, o.toString())
    }
}
