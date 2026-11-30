package tn.onedropmusic.app.music

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tn.onedropmusic.app.music.recs.Recommender
import tn.onedropmusic.app.music.recs.Taste

class RecommenderTest {
    private val day = 86_400_000L
    private val now = 1_800_000_000_000L

    private fun song(id: String, artist: String) = Song(id, "Song $id", listOf(Name(artist, "Artist $artist")))

    private fun taste(
        plays: List<Play> = emptyList(),
        liked: List<Song> = emptyList(),
        known: List<Song> = emptyList(),
        followed: Set<String> = emptySet(),
        hidden: Set<String> = emptySet(),
    ) = Taste.build(
        now = now, plays = plays, playedSongs = known, liked = liked, inPlaylists = emptyList(), downloaded = emptyList(),
        followed = followed, savedAlbumArtists = emptyList(), hidden = hidden,
    )

    @Test
    fun playsFadeWithAgeAndSkipsCountAgainst() {
        val a = song("a", "A")
        val b = song("b", "B")
        val t = taste(
            plays = listOf(
                Play("a", now - 1 * day, 200_000, 200_000, false),
                Play("b", now - 60 * day, 200_000, 200_000, false),  // two half-lives: a quarter
                Play("b", now - 1 * day, 5_000, 200_000, true),
            ),
            known = listOf(a, b),
        )
        val sa = t.songScore.getValue("a")
        val sb = t.songScore.getValue("b")
        assertEquals(0.98, sa, 0.01)
        assertEquals(0.25 - 0.7 * 0.98, sb, 0.01)
        assertEquals(listOf(a), t.topSongs(5))
        assertTrue((t.artistScore["A"] ?: 0.0) > 0)
        assertFalse("a skipped song gives its artist nothing", (t.artistScore["B"] ?: 0.0) > 0)
    }

    @Test
    fun likesFollowsAndHidden() {
        val a = song("a", "A")
        val t = taste(liked = listOf(a), followed = setOf("F"), hidden = setOf("H"))
        assertEquals(3.0, t.songScore.getValue("a"), 1e-9)
        assertEquals(listOf("A", "F"), t.topArtists(5).sorted())
        assertFalse(t.allowed(song("x", "H")))
        assertTrue(t.allowed(song("x", "Z")))
        assertFalse(t.isEmpty)
        assertTrue(taste().isEmpty)
    }

    @Test
    fun twoSkipsAndTheSongIsNeverProposed() {
        val s = song("s", "S")
        val t = taste(plays = List(2) { Play("s", now - it * day, 3_000, 200_000, true) }, known = listOf(s))
        assertFalse(t.allowed(s))
    }

    @Test
    fun artistsGroupByFansAlsoLike() {
        val related = mapOf(
            "A" to listOf(ArtistRef("B", "B"), ArtistRef("X", "X")),
            "C" to listOf(ArtistRef("D", "D")),
            "D" to emptyList(),
            "E" to listOf(ArtistRef("A", "A")),
        )
        val groups = Recommender.groups(listOf("A", "C", "B", "D", "E"), related)
        assertEquals(listOf(listOf("A", "B", "E"), listOf("C", "D")), groups)
    }

    @Test
    fun rankFavoursSongsHighInSeveralLists() {
        val t = taste()
        val x = song("x", "X")
        val y = song("y", "Y")
        val z = song("z", "Z")
        val ranked = Recommender.rank(listOf(1.0 to listOf(y, x), 1.0 to listOf(z, x)), t).map { it.first.id }
        assertEquals("x", ranked.first())
    }

    @Test
    fun rankPushesDownWhatWasJustHeard() {
        val x = song("x", "X")
        val y = song("y", "Y")
        val t = taste(plays = listOf(Play("x", now - 60_000, 200_000, 200_000, false)), known = listOf(x))
        assertEquals(listOf("y", "x"), Recommender.rank(listOf(1.0 to listOf(x, y)), t).map { it.first.id })
    }

    @Test
    fun spreadBlendAndLimits() {
        val songs = listOf(song("1", "A"), song("2", "A"), song("3", "B"), song("4", "A"), song("5", "C"))
        val spread = Recommender.spreadArtists(songs)
        spread.zipWithNext().forEach { (p, q) -> assertTrue(p.artists[0] != q.artists[0]) }
        assertEquals(songs.toSet(), spread.toSet())
        assertEquals(listOf("1", "2", "3", "5"), Recommender.perArtist(songs, 2).map { it.id })
        val blend = Recommender.blend(listOf(song("k1", "A"), song("k2", "A")), listOf(song("f1", "B"), song("f2", "B"), song("f3", "B")), 4)
        assertEquals(listOf("k1", "f1", "f2", "k2"), blend.map { it.id })
    }

    @Test
    fun suggestedArtistsAreNewToTheUser() {
        val t = taste(liked = listOf(song("a", "A")), followed = setOf("F"))
        val related = mapOf(
            "A" to listOf(ArtistRef("N", "N"), ArtistRef("F", "F"), ArtistRef("M", "M")),
            "F" to listOf(ArtistRef("M", "M")),
        )
        assertEquals(listOf("M", "N"), Recommender.suggestedArtists(t, listOf("A", "F"), related).map { it.id })
    }

    @Test
    fun feedFromTheRecordedCatalog() = runBlocking {
        // Liked: a song of the artist on record (test/resources/music); radio and pages from the fixtures.
        val radio = ItemJson.radio(org.json.JSONObject(javaClass.getResource("/music/radio.json")!!.readText()))
        val page = ItemJson.artistPage(org.json.JSONObject(javaClass.getResource("/music/artist.json")!!.readText()))
        val related = ItemJson.related(org.json.JSONObject(javaClass.getResource("/music/related.json")!!.readText()))
        val seed = radio.tracks.first()
        val t = taste(liked = listOf(seed), followed = setOf(page.id))
        val src = object : Recommender.Sources {
            override suspend fun radio(songId: String) = radio
            override suspend fun related(browseId: String) = related
            override suspend fun artist(id: String) = page.copy(id = id)
        }
        val feed = Recommender.feed(t, src)
        assertTrue(feed.mixes.isNotEmpty())
        val mix = feed.mixes.first()
        assertTrue(mix.songs.size in 20..Recommender.MIX_SIZE)
        assertTrue(mix.songs.any { it.id == seed.id })
        assertEquals(mix.songs.size, mix.songs.map { it.id }.toSet().size)
        val discover = feed.discover
        assertNotNull(discover)
        assertTrue(discover!!.songs.none { it.id == seed.id })
        assertTrue(discover.songs.size <= Recommender.DISCOVER_SIZE)
        val perArtist = discover.songs.groupingBy { it.artists.firstOrNull()?.id ?: it.artists.firstOrNull()?.name }.eachCount()
        assertTrue(perArtist.values.all { it <= 2 })
        assertTrue(feed.suggestedArtists.none { it.id == page.id })
    }
}
