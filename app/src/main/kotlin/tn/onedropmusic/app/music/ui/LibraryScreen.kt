package tn.onedropmusic.app.music.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import tn.onedropmusic.app.R
import tn.onedropmusic.app.music.AlbumRef
import tn.onedropmusic.app.music.ArtistRef
import tn.onedropmusic.app.music.Item
import tn.onedropmusic.app.music.MusicDb
import tn.onedropmusic.app.music.Origin
import tn.onedropmusic.app.music.Playlist
import tn.onedropmusic.app.music.PlaylistRef
import tn.onedropmusic.app.music.Song
import tn.onedropmusic.app.music.player.Music
import tn.onedropmusic.app.music.sized
import tn.onedropmusic.app.ui.AppIcons
import tn.onedropmusic.app.ui.Mosaic
import tn.onedropmusic.app.ui.ScreenTitle
import tn.onedropmusic.app.video.VideosList

/**
 * The user's music: Liked Songs, their playlists, saved albums and playlists, followed artists,
 * downloads, the separated songs (Stems, drawn by [stems]) and the Instagram and YouTube videos.
 * Filter chips as Spotify's.
 */
@Composable
fun LibraryScreen(stems: @Composable (Modifier) -> Unit, modifier: Modifier = Modifier) {
    val nav = LocalNav.current
    var filter by rememberSaveable { mutableStateOf<LibraryFilter?>(null) }
    val chips = rememberLazyListState()
    LaunchedEffect(nav.libraryFilter) {
        nav.libraryFilter?.let {
            filter = it
            chips.scrollToItem(LibraryFilter.entries.indexOf(it))  // the chip that's on, in sight (Videos is last)
            nav.libraryFilter = null
        }
    }
    val changes by MusicDb.changes.collectAsStateWithLifecycle()
    var playlists by remember { mutableStateOf<List<Playlist>>(emptyList()) }
    var saved by remember { mutableStateOf<List<Item>>(emptyList()) }
    var artists by remember { mutableStateOf<List<ArtistRef>>(emptyList()) }
    var liked by remember { mutableStateOf(0) }
    var downloaded by remember { mutableStateOf<List<Song>>(emptyList()) }
    LaunchedEffect(changes) {
        playlists = MusicDb.playlists()
        saved = MusicDb.savedItems()
        artists = MusicDb.followedArtists()
        liked = MusicDb.liked.value.size
        downloaded = MusicDb.downloadedSongs()
    }
    var naming by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    Column(modifier.fillMaxSize()) {
        ScreenTitle(stringResource(R.string.your_library), logo = true) {
            IconButton(onClick = { naming = true }) { Icon(AppIcons.Plus, contentDescription = stringResource(R.string.new_playlist)) }
        }
        LazyRow(state = chips, contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(LibraryFilter.entries) { f ->
                FilterChip(
                    selected = filter == f,
                    onClick = { filter = if (filter == f) null else f },
                    label = { Text(stringResource(f.label)) },
                    shape = RoundedCornerShape(50),
                    colors = FilterChipDefaults.filterChipColors(selectedContainerColor = MaterialTheme.colorScheme.primary, selectedLabelColor = Color.White),
                )
            }
        }
        Box(Modifier.weight(1f)) {
            when (filter) {
                LibraryFilter.STEMS -> stems(Modifier)
                LibraryFilter.VIDEOS -> VideosList()
                LibraryFilter.DOWNLOADED -> DownloadedList(downloaded)
                else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 8.dp, bottom = 16.dp)) {
                    val showPlaylists = filter == null || filter == LibraryFilter.PLAYLISTS
                    if (showPlaylists) {
                        item {
                            LibraryRow(
                                title = stringResource(R.string.liked_songs),
                                subtitle = stringResource(R.string.kind_playlist) + " • " + songCount(liked),
                                onClick = { nav.open(Route.Liked) },
                            ) { m -> IconCover(AppIcons.HeartFilled, m) }
                        }
                        if (filter == null && downloaded.isNotEmpty()) {
                            item {
                                LibraryRow(stringResource(R.string.downloaded), songCount(downloaded.size), onClick = { nav.open(Route.Downloaded) }) { m ->
                                    IconCover(AppIcons.Downloaded, m)
                                }
                            }
                        }
                        items(playlists, key = { "my-" + it.id }) { p ->
                            LibraryRow(p.name, stringResource(R.string.kind_playlist) + " • " + songCount(p.count), onClick = { nav.open(Route.MyPlaylist(p.id)) }) { m ->
                                Mosaic(p.covers.mapNotNull { sized(it, 160) }, m, seed = p.name)
                            }
                        }
                    }
                    val items = saved.filter {
                        when (filter) {
                            null -> true
                            LibraryFilter.PLAYLISTS -> it is PlaylistRef
                            LibraryFilter.ALBUMS -> it is AlbumRef
                            else -> false
                        }
                    }
                    items(items, key = { "saved-" + it.id }) { item -> ItemRow(item, onClick = { nav.open(item) }) }
                    if (filter == null || filter == LibraryFilter.ARTISTS) {
                        items(artists, key = { "artist-" + it.id }) { a -> ItemRow(a, onClick = { nav.open(a) }) }
                    }
                    val empty = when (filter) {
                        LibraryFilter.ARTISTS -> artists.isEmpty()
                        LibraryFilter.ALBUMS -> items.isEmpty()
                        else -> false
                    }
                    if (empty) {
                        item {
                            Text(
                                stringResource(if (filter == LibraryFilter.ARTISTS) R.string.no_artists else R.string.no_albums),
                                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(24.dp),
                            )
                        }
                    }
                }
            }
        }
    }
    if (naming) {
        NameDialog(
            stringResource(R.string.new_playlist), "",
            onDone = { name ->
                naming = false
                scope.launch { nav.open(Route.MyPlaylist(MusicDb.createPlaylist(name))) }
            },
            onDismiss = { naming = false },
        )
    }
}

@Composable
private fun DownloadedList(songs: List<Song>) {
    val title = stringResource(R.string.downloaded)
    val origin = Origin(Origin.Kind.DOWNLOADS, "downloads", title)
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 8.dp, bottom = 16.dp)) {
        if (songs.isEmpty()) {
            item { Text(stringResource(R.string.downloaded_empty), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(24.dp)) }
        }
        itemsIndexed(songs, key = { _, s -> s.id }) { i, song -> SongRow(song, onClick = { Music.play(songs, i, origin) }) }
    }
}

@Composable
private fun LibraryRow(title: String, subtitle: String, onClick: () -> Unit, circle: Boolean = false, cover: @Composable (Modifier) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        cover(Modifier.size(56.dp).clip(if (circle) CircleShape else RoundedCornerShape(6.dp)))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
