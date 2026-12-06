package tn.onedropmusic.app.music.ui

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.vector.ImageVector
import tn.onedropmusic.app.R
import tn.onedropmusic.app.music.AlbumRef
import tn.onedropmusic.app.music.ArtistPage
import tn.onedropmusic.app.music.ArtistRef
import tn.onedropmusic.app.music.Item
import tn.onedropmusic.app.music.Mood
import tn.onedropmusic.app.music.PlaylistRef
import tn.onedropmusic.app.music.Song
import tn.onedropmusic.app.music.recs.Mix
import tn.onedropmusic.app.ui.AppIcons

enum class Tab(val label: Int, val icon: ImageVector) {
    HOME(R.string.home, AppIcons.Home),
    SEARCH(R.string.search, AppIcons.Search),
    LIBRARY(R.string.library, AppIcons.Library),
    METRONOME(R.string.metronome, AppIcons.Metronome),
}

/** A page opened over a tab (each tab keeps its own pages, as Spotify does). */
sealed interface Route {
    data class Artist(val ref: ArtistRef) : Route
    data class Album(val ref: AlbumRef) : Route
    /** A YouTube Music playlist. */
    data class Playlist(val ref: PlaylistRef) : Route
    /** One of the user's playlists. */
    data class MyPlaylist(val id: Long) : Route
    data object Liked : Route
    data object Downloaded : Route
    data class MixPage(val mix: Mix) : Route
    /** A genre or a mood: its playlists. */
    data class MoodPage(val mood: Mood) : Route
    /** All of an artist's albums, or singles ([more]: where the full list is). */
    data class Discography(val artist: ArtistRef, val title: String, val albums: List<AlbumRef>, val more: ArtistPage.More?) : Route
}

/** Where the app is: the tab, the pages opened in each, Now Playing, the song menu. */
@Stable
class Navigator {
    var tab by mutableStateOf(Tab.HOME)
    private val stacks = Tab.entries.associateWith { mutableStateListOf<Route>() }
    var nowPlaying by mutableStateOf(false)
    /** The stem player (a separated song) is open. */
    var stemPlayer by mutableStateOf(false)
    /** The video player (an Instagram or YouTube video) is open. */
    var videoPlayer by mutableStateOf(false)
    /** The song (or songs) a menu is open for. */
    var menu by mutableStateOf<SongMenuRequest?>(null)
    /** Songs to add to a playlist (the picker is open). */
    var addToPlaylist by mutableStateOf<List<Song>?>(null)
    /** Library's filter, set from outside (the separation's notification opens Stems). */
    var libraryFilter by mutableStateOf<LibraryFilter?>(null)

    fun stack(tab: Tab): List<Route> = stacks.getValue(tab)

    val top: Route? get() = stacks.getValue(tab).lastOrNull()

    fun open(route: Route) {
        nowPlaying = false
        stemPlayer = false
        videoPlayer = false
        stacks.getValue(tab).add(route)
    }

    fun open(item: Item) {
        when (item) {
            is ArtistRef -> open(Route.Artist(item))
            is AlbumRef -> open(Route.Album(item))
            is PlaylistRef -> open(Route.Playlist(item))
            is Song -> Unit
        }
    }

    /** Back: the video player, Now Playing, the stem player, then the tab's last page, then Home. False when there's nothing to go back to. */
    fun back(): Boolean {
        when {
            menu != null -> menu = null
            addToPlaylist != null -> addToPlaylist = null
            videoPlayer -> videoPlayer = false
            nowPlaying -> nowPlaying = false
            stemPlayer -> stemPlayer = false
            stacks.getValue(tab).isNotEmpty() -> stacks.getValue(tab).removeAt(stacks.getValue(tab).lastIndex)
            tab != Tab.HOME -> tab = Tab.HOME
            else -> return false
        }
        return true
    }

    /** The tab tapped: shown; tapped again while shown, back to its first page. */
    fun select(t: Tab) {
        nowPlaying = false
        stemPlayer = false
        videoPlayer = false
        if (t == tab) stacks.getValue(t).clear() else tab = t
    }

    /** The video open in [tn.onedropmusic.app.video.VideoPlayer]: its player shown, over everything. */
    fun showVideoPlayer() {
        nowPlaying = false
        stemPlayer = false
        videoPlayer = true
    }

    /** Library › Videos (where a video being downloaded shows its progress). */
    fun showVideos() {
        nowPlaying = false
        stemPlayer = false
        videoPlayer = false
        tab = Tab.LIBRARY
        stacks.getValue(Tab.LIBRARY).clear()
        libraryFilter = LibraryFilter.VIDEOS
    }

    fun showMenu(song: Song, context: SongMenuRequest.Context = SongMenuRequest.Context.None) {
        menu = SongMenuRequest(song, context)
    }
}

/** A song's ⋮: [context] adds what that list allows (remove from this playlist, from the queue). */
data class SongMenuRequest(val song: Song, val context: Context = Context.None) {
    sealed interface Context {
        data object None : Context
        data class InMyPlaylist(val playlistId: Long) : Context
        data class InQueue(val index: Int) : Context
    }
}

enum class LibraryFilter(val label: Int) {
    PLAYLISTS(R.string.filter_playlists),
    ARTISTS(R.string.filter_artists),
    ALBUMS(R.string.filter_albums),
    DOWNLOADED(R.string.filter_downloaded),
    STEMS(R.string.filter_stems),
    VIDEOS(R.string.filter_videos),
}

val LocalNav = staticCompositionLocalOf<Navigator> { error("no navigator") }
