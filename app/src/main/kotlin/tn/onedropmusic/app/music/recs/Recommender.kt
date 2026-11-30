package tn.onedropmusic.app.music.recs

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import tn.onedropmusic.app.music.ArtistPage
import tn.onedropmusic.app.music.ArtistRef
import tn.onedropmusic.app.music.MusicDb
import tn.onedropmusic.app.music.Radio
import tn.onedropmusic.app.music.Related
import tn.onedropmusic.app.music.Song

/**
 * What to propose, as Spotify does with its listeners' data: here the crowd's part comes from
 * YouTube Music (its radios and "related" lists are made from what its listeners play), and the
 * user's part from [Taste] (what they play, like, skip, keep), on the phone only.
 *
 * - Mixes (as Daily Mixes): the favourite artists in groups of artists that go together (each
 *   one's "fans also like"), and for each group its favourite songs with new ones from their radios.
 * - Discover (weekly): songs never played, from the radios and related songs of the favourites and
 *   the top songs of artists the user doesn't know yet; at most 2 per artist.
 * - Artists you might like: the ones the favourites' fans also like, not followed nor played.
 */
object Recommender {
    /** Where the catalog's lists come from (YouTube Music; fakes in the tests). */
    interface Sources {
        suspend fun radio(songId: String): Radio?
        suspend fun related(browseId: String): Related?
        suspend fun artist(id: String): ArtistPage?
    }

    data class Feed(
        val mixes: List<Mix>,
        val discover: Mix?,
        val suggestedArtists: List<ArtistRef>,
        val topArtists: List<ArtistRef>,
    )

    const val MIX_SIZE = 50
    const val DISCOVER_SIZE = 30
    private const val MAX_MIXES = 4
    private const val TOP_ARTISTS = 12

    /** A radio's songs to add to the queue: none already in it, none the user hid (song or artist). */
    fun forAutoplay(tracks: List<Song>, inQueue: Set<String>): List<Song> {
        val hidden = MusicDb.hidden.value
        return tracks.filter { s -> s.id !in inQueue && s.id !in hidden && s.artists.none { it.id in hidden } }.distinctBy { it.id }
    }

    /** Everything Home proposes, from [taste]; [discover] false keeps the week's Discover (not rebuilt). */
    suspend fun feed(taste: Taste, src: Sources, discover: Boolean = true): Feed = coroutineScope {
        val limit = Semaphore(4)
        val topIds = taste.topArtists(TOP_ARTISTS)
        val pages = topIds.map { id -> async { limit.withPermit { runCatching { src.artist(id) }.getOrNull() } } }.awaitAll()
            .filterNotNull().associateBy { it.id }
        val related = pages.mapValues { (_, p) -> p.related }
        val mixes = mixes(taste, topIds, related, src, limit)
        val disc = if (discover) discover(taste, related, src, limit) else null
        Feed(
            mixes = mixes,
            discover = disc,
            suggestedArtists = suggestedArtists(taste, topIds, related),
            topArtists = topIds.take(8).mapNotNull { pages[it]?.ref },
        )
    }

    // ---- mixes ---------------------------------------------------------------------------------

    /** The top artists in groups: two are together when one is in the other's "fans also like". */
    fun groups(top: List<String>, related: Map<String, List<ArtistRef>>): List<List<String>> {
        val parent = top.associateWith { it }.toMutableMap()
        fun find(x: String): String {
            var r = x
            while (parent[r] != r) r = parent.getValue(r)
            return r
        }
        val inTop = top.toSet()
        for (a in top) {
            for (b in related[a].orEmpty()) {
                if (b.id in inTop) {
                    val ra = find(a)
                    val rb = find(b.id)
                    if (ra != rb) parent[rb] = ra
                }
            }
        }
        // In the order of the top: the group of the favourite artist first.
        return top.groupBy(::find).values.toList()
    }

    private suspend fun mixes(
        taste: Taste,
        top: List<String>,
        related: Map<String, List<ArtistRef>>,
        src: Sources,
        limit: Semaphore,
    ): List<Mix> = coroutineScope {
        val favourites = taste.topSongs(400)
        groups(top, related)
            .map { group -> group to favourites.filter { s -> s.artists.any { it.id in group } } }
            .filter { (_, songs) -> songs.isNotEmpty() }
            .take(MAX_MIXES)
            .map { (group, songs) -> async { mix(taste, group, songs, src, limit) } }
            .awaitAll()
            .filterNotNull()
    }

    private suspend fun mix(taste: Taste, group: List<String>, favourites: List<Song>, src: Sources, limit: Semaphore): Mix? = coroutineScope {
        val seeds = favourites.take(3)
        val radios = seeds.map { seed ->
            async { (taste.songScore[seed.id] ?: 1.0) to limit.withPermit { runCatching { src.radio(seed.id)?.tracks }.getOrNull().orEmpty() } }
        }.awaitAll()
        val knownIds = favourites.map { it.id }.toSet()
        val fresh = rank(radios, taste) { it.id in knownIds }.map { it.first }
        val known = favourites.filter(taste::allowed).take((MIX_SIZE * 0.4).toInt())
        val songs = spreadArtists(blend(known, fresh, MIX_SIZE))
        if (songs.isEmpty()) return@coroutineScope null
        val names = group.mapNotNull { taste.artistNames[it] }
        Mix(
            id = "mix-" + group.first(),
            title = (names.firstOrNull() ?: songs.first().artistLine) + " Mix",
            subtitle = when {
                names.size <= 1 -> names.joinToString()
                names.size <= 3 -> names.joinToString(", ")
                else -> names.take(3).joinToString(", ") + " and more"
            },
            songs = songs,
            covers = covers(songs),
        )
    }

    /** Known and new songs together: about 2 new ones for each known one, up to [size]. */
    fun blend(known: List<Song>, fresh: List<Song>, size: Int): List<Song> {
        val out = ArrayList<Song>(size)
        val seen = HashSet<String>()
        var k = 0
        var f = 0
        while (out.size < size && (k < known.size || f < fresh.size)) {
            val takeKnown = k < known.size && (f >= fresh.size || out.size % 3 == 0)
            val s = if (takeKnown) known[k++] else fresh[f++]
            if (seen.add(s.id)) out += s
        }
        return out
    }

    /** The same order, but never the same artist twice in a row when it can be helped. */
    fun spreadArtists(songs: List<Song>): List<Song> {
        val rest = songs.toMutableList()
        val out = ArrayList<Song>(songs.size)
        while (rest.isNotEmpty()) {
            val last = out.lastOrNull()?.artists?.firstOrNull()?.name
            val i = rest.indexOfFirst { it.artists.firstOrNull()?.name != last }.takeIf { it >= 0 } ?: 0
            out += rest.removeAt(i)
        }
        return out
    }

    /**
     * Songs from several lists, each with a weight (its seed's score): a song gets weight / (1 +
     * rank / 10) from each list it's in, so the ones high in several lists come first. Songs the
     * user can't be proposed, or [exclude]d, are left out; songs heard in the last 2 hours go down.
     */
    fun rank(lists: List<Pair<Double, List<Song>>>, taste: Taste, exclude: (Song) -> Boolean = { false }): List<Pair<Song, Double>> {
        val score = HashMap<String, Double>()
        val byId = HashMap<String, Song>()
        for ((weight, list) in lists) {
            list.forEachIndexed { rank, s ->
                if (!taste.allowed(s) || exclude(s)) return@forEachIndexed
                byId.putIfAbsent(s.id, s)
                score.merge(s.id, weight / (1 + rank / 10.0), Double::plus)
            }
        }
        return score.entries
            .map { (id, v) -> byId.getValue(id) to (if (id in taste.recent) v * 0.3 else v) }
            .sortedByDescending { it.second }
    }

    // ---- Discover --------------------------------------------------------------------------------

    private suspend fun discover(taste: Taste, related: Map<String, List<ArtistRef>>, src: Sources, limit: Semaphore): Mix? = coroutineScope {
        val seeds = taste.topSongs(5)
        if (seeds.isEmpty()) return@coroutineScope null
        val fromSeeds = seeds.map { seed ->
            async {
                val w = taste.songScore[seed.id] ?: 1.0
                val radio = limit.withPermit { runCatching { src.radio(seed.id) }.getOrNull() }
                val rel = radio?.related?.let { id -> limit.withPermit { runCatching { src.related(id) }.getOrNull() } }
                listOf(w to radio?.tracks.orEmpty(), w * 0.8 to rel?.songs.orEmpty())
            }
        }
        val newArtists = suggestedArtists(taste, taste.topArtists(TOP_ARTISTS), related).take(4)
        val fromNewArtists = newArtists.map { a ->
            async { 1.0 to limit.withPermit { runCatching { src.artist(a.id)?.songs }.getOrNull().orEmpty() } }
        }
        val lists = fromSeeds.awaitAll().flatten() + fromNewArtists.awaitAll()
        val ranked = rank(lists, taste) { it.id in taste.played || it.id in taste.songs }
            .map { (s, v) -> s to if (s.artists.none { (taste.artistScore[it.id] ?: 0.0) > 0 }) v * 1.5 else v }
            .sortedByDescending { it.second }
            .map { it.first }
        val songs = spreadArtists(perArtist(ranked, 2).take(DISCOVER_SIZE))
        if (songs.isEmpty()) return@coroutineScope null
        Mix("discover", "Discover Weekly", "New songs for you, every Monday", songs, covers(songs))
    }

    /** At most [n] songs of each (first) artist. */
    fun perArtist(songs: List<Song>, n: Int): List<Song> {
        val count = HashMap<String, Int>()
        return songs.filter { s ->
            val a = s.artists.firstOrNull()?.let { it.id ?: it.name } ?: return@filter true
            count.merge(a, 1, Int::plus)!! <= n
        }
    }

    // ---- artists ---------------------------------------------------------------------------------

    /** The artists the top artists' fans also like, the most cited first; none the user knows or hid. */
    fun suggestedArtists(taste: Taste, top: List<String>, related: Map<String, List<ArtistRef>>): List<ArtistRef> {
        val count = HashMap<String, Int>()
        val byId = HashMap<String, ArtistRef>()
        for (a in top.take(8)) {
            for (r in related[a].orEmpty()) {
                if (r.id in taste.followed || r.id in taste.hidden || (taste.artistScore[r.id] ?: 0.0) > 0) continue
                byId.putIfAbsent(r.id, r)
                count.merge(r.id, 1, Int::plus)
            }
        }
        return count.entries.sortedByDescending { it.value }.mapNotNull { byId[it.key] }.take(12)
    }

    /** Up to 4 covers of different artists (a mosaic). */
    fun covers(songs: List<Song>): List<String> =
        songs.distinctBy { it.artists.firstOrNull()?.name }.mapNotNull { it.thumbnail }.distinct().take(4)
}
