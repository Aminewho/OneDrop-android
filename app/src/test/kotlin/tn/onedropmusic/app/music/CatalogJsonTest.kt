package tn.onedropmusic.app.music

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The catalog's answers as python/onedrop_music.py gave them on 2026-11-30 (recorded from the
 * PC, test/resources/music), read by [ItemJson].
 */
class CatalogJsonTest {
    private fun text(name: String) = javaClass.getResource("/music/$name.json")!!.readText()
    private fun obj(name: String) = JSONObject(text(name))
    private fun arr(name: String) = JSONArray(text(name))

    @Test
    fun searchAllHasATopResultAndEveryKind() {
        val all = ItemJson.searchAll(obj("search_all"))
        assertTrue(all.top is ArtistRef)
        assertEquals("Cairokee", (all.top as ArtistRef).name)
        val kinds = all.items.map { it::class }.toSet()
        assertTrue(Song::class in kinds && AlbumRef::class in kinds && ArtistRef::class in kinds)
    }

    @Test
    fun songsHaveArtistsAlbumDurationAndSquareCover() {
        val songs = ItemJson.items(arr("search_songs")).filterIsInstance<Song>()
        assertTrue(songs.size >= 10)
        val first = songs.first()
        assertEquals(11, first.id.length)
        assertTrue(first.artists.isNotEmpty())
        assertNotNull(first.album)
        assertNotNull(first.duration)
        assertTrue(first.thumbnail!!.contains("=w544-h544"))
        assertTrue(songs.none { it.isVideo })
        assertTrue(ItemJson.items(arr("search_videos")).filterIsInstance<Song>().all { it.isVideo })
    }

    @Test
    fun artistPage() {
        val a = ItemJson.artistPage(obj("artist"))
        assertEquals("Cairokee", a.name)
        assertEquals(5, a.songs.size)
        assertTrue(a.albums.isNotEmpty() && a.singles.isNotEmpty() && a.related.isNotEmpty())
        assertNotNull(a.radioId)
        assertNotNull(a.moreAlbums)
        assertNotNull(a.banner)
        // Albums from an artist's page name the artist (YouTube Music leaves it out there).
        assertEquals("Cairokee", a.albums.first().artistLine)
        assertTrue(ItemJson.albums(JSONArray(text("artist_albums"))).size > a.albums.size)
    }

    @Test
    fun albumTracksCarryTheAlbumAndItsCover() {
        val album = ItemJson.albumPage(obj("album"))
        assertEquals(10, album.tracks.size)
        album.tracks.forEach {
            assertEquals(album.id, it.album?.id)
            assertNotNull(it.thumbnail)
            assertTrue(it.artists.isNotEmpty())
        }
    }

    @Test
    fun playlistRadioRelated() {
        val playlist = ItemJson.playlistPage(obj("playlist"))
        assertTrue(playlist.tracks.size >= 40)  // the deleted videos are left out
        val radio = ItemJson.radio(obj("radio"))
        assertEquals(50, radio.tracks.size)
        assertNotNull(radio.related)
        val related = ItemJson.related(obj("related"))
        assertTrue(related.songs.isNotEmpty() && related.artists.isNotEmpty() && related.playlists.isNotEmpty())
    }

    @Test
    fun homeAndMoods() {
        val shelves = ItemJson.shelves(arr("home"))
        assertTrue(shelves.size >= 4)
        assertTrue(shelves.all { it.title.isNotEmpty() && it.items.isNotEmpty() })
        val moods = ItemJson.moods(arr("moods"))
        assertTrue(moods.map { it.group }.toSet().size >= 2)
        assertTrue(ItemJson.items(arr("mood_playlists")).all { it is PlaylistRef })
    }

    @Test
    fun itemsGoBackAndForthThroughJson() {
        val items = ItemJson.items(obj("search_all").getJSONArray("items"))
        val again = ItemJson.items(ItemJson.toJson(items))
        assertEquals(items, again)
    }

    @Test
    fun sizedAsksForSquareSizesOnly() {
        assertEquals("https://x/a=w120-h120-l90-rj", sized("https://x/a=w544-h544-l90-rj", 120))
        assertEquals("https://x/b=w1440-h600-p", sized("https://x/b=w1440-h600-p", 120))
    }
}
