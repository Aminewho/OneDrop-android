package tn.onedropmusic.app.music.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import tn.onedropmusic.app.R
import tn.onedropmusic.app.music.AlbumRef
import tn.onedropmusic.app.music.ArtistRef
import tn.onedropmusic.app.music.Catalog
import tn.onedropmusic.app.music.Mood
import tn.onedropmusic.app.music.MusicDb
import tn.onedropmusic.app.music.Origin
import tn.onedropmusic.app.music.PlaylistRef
import tn.onedropmusic.app.music.Song
import tn.onedropmusic.app.music.ArtistPage
import tn.onedropmusic.app.music.download.Downloads
import tn.onedropmusic.app.music.player.Music
import tn.onedropmusic.app.music.recs.Mix
import tn.onedropmusic.app.music.sized
import tn.onedropmusic.app.ui.AppIcons
import tn.onedropmusic.app.ui.Mosaic
import tn.onedropmusic.app.ui.Thumbnail
import tn.onedropmusic.app.ui.deepColor
import tn.onedropmusic.app.ui.rememberBitmap

/** A page's data: loading (null, not failed), loaded, or failed (with [retry]). */
class Loaded<T>(val value: T?, val failed: Boolean, val retry: () -> Unit)

@Composable
fun <T> load(key: Any?, block: suspend () -> T): Loaded<T> {
    var attempt by remember { mutableIntStateOf(0) }
    val state by produceState<Pair<T?, Boolean>>(null to false, key, attempt) {
        value = null to false
        value = runCatching { block() }.fold({ it to false }, { null to true })
    }
    return Loaded(state.first, state.second) { attempt++ }
}

/** A page's play button: pauses when its songs play, resumes them, else plays them from the start. */
fun playOrPause(songs: List<Song>, origin: Origin, playing: Boolean) {
    val s = Music.state.value
    when {
        playing -> Music.pause()
        s.origin == origin && s.song != null && songs.any { it.id == s.song.id } -> Music.resume()
        else -> Music.play(songs, 0, origin)
    }
}

/** The colour of a cover, for the page's top (the default while it loads). */
@Composable
internal fun coverTint(url: String?): Color {
    val bitmap = rememberBitmap(sized(url, 120))
    return remember(bitmap) { bitmap?.let(::deepColor) } ?: MaterialTheme.colorScheme.surfaceContainerHigh
}

// ---- artist -------------------------------------------------------------------------------------

@Composable
fun ArtistScreen(ref: ArtistRef, modifier: Modifier = Modifier) {
    val nav = LocalNav.current
    val data = load(ref.id) { Catalog.artist(ref.id) }
    val followed by MusicDb.followed.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val page = data.value
    LazyColumn(modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item { ArtistHeader(ref, page) }
        when {
            data.failed -> item { LoadError(data.retry) }
            page == null -> item { Loading() }
            else -> {
                val origin = Origin(Origin.Kind.ARTIST, page.id, page.name, page.thumbnail)
                item {
                    val playing = playingOneOf(page.songs) && Music.state.value.origin == origin
                    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        val isFollowed = page.id in followed
                        OutlinedButton(onClick = { MusicDb.setFollowed(page.ref, !isFollowed) }) {
                            Text(stringResource(if (isFollowed) R.string.following else R.string.follow))
                        }
                        page.radioId?.let { radio ->
                            ActionIcon(AppIcons.Radio, stringResource(R.string.artist_radio), { Music.startArtistRadio(page.ref, radio) })
                        }
                        Spacer(Modifier.weight(1f))
                        ActionIcon(AppIcons.Shuffle, stringResource(R.string.shuffle), {
                            scope.launch { Music.play(artistSongs(page), origin = origin, shuffle = true) }
                        })
                        Spacer(Modifier.width(8.dp))
                        BigPlayButton(playing, {
                            if (playing) Music.pause() else scope.launch { Music.play(artistSongs(page), origin = origin) }
                        })
                    }
                }
                if (page.songs.isNotEmpty()) {
                    item {
                        val popular = stringResource(R.string.popular)
                        SectionTitle(
                            popular,
                            action = if (page.songsPlaylistId != null) stringResource(R.string.see_all) else null,
                            onAction = {
                                page.songsPlaylistId?.let { nav.open(Route.Playlist(PlaylistRef(it, "${page.name} · $popular", page.name, page.thumbnail))) }
                            },
                        )
                    }
                    itemsIndexed(page.songs, key = { _, s -> "song-" + s.id }) { i, song ->
                        SongRow(song, onClick = { Music.play(page.songs, i, origin) }, number = i + 1)
                    }
                }
                if (page.albums.isNotEmpty()) item {
                    DiscographyShelf(page, stringResource(R.string.albums), page.albums, page.moreAlbums)
                }
                if (page.singles.isNotEmpty()) item {
                    DiscographyShelf(page, stringResource(R.string.singles), page.singles, page.moreSingles)
                }
                if (page.related.isNotEmpty()) item { ItemShelf(stringResource(R.string.fans_also_like), page.related) }
                page.description?.takeIf { it.isNotBlank() }?.let { about ->
                    item {
                        var open by remember { mutableStateOf(false) }
                        SectionTitle(stringResource(R.string.about))
                        Text(
                            about, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = if (open) Int.MAX_VALUE else 4, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.clickable { open = !open }.padding(horizontal = 16.dp),
                        )
                    }
                }
            }
        }
    }
}

/** All of an artist's popular songs (their "Songs" list), else the five on the page. */
private suspend fun artistSongs(page: ArtistPage): List<Song> =
    page.songsPlaylistId?.let { id -> runCatching { Catalog.playlist(id).tracks }.getOrNull() }?.takeIf { it.isNotEmpty() } ?: page.songs

@Composable
private fun ArtistHeader(ref: ArtistRef, page: ArtistPage?) {
    val nav = LocalNav.current
    val banner = page?.banner ?: page?.thumbnail ?: ref.thumbnail
    Box(Modifier.fillMaxWidth().aspectRatio(1.25f)) {
        Thumbnail(banner, Modifier.fillMaxSize(), seed = ref.name, icon = AppIcons.Person)
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.4f to Color.Transparent, 1f to MaterialTheme.colorScheme.background)))
        IconButton(onClick = { nav.back() }, modifier = Modifier.statusBarsPadding().padding(start = 4.dp)) {
            Icon(AppIcons.Back, contentDescription = stringResource(R.string.back), tint = Color.White)
        }
        Column(Modifier.align(Alignment.BottomStart).padding(horizontal = 16.dp)) {
            Text(page?.name ?: ref.name, style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold, color = Color.White)
            page?.monthlyListeners?.let {
                Text(stringResource(R.string.monthly_listeners, it), style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.8f))
            }
        }
    }
}

@Composable
private fun DiscographyShelf(page: ArtistPage, title: String, albums: List<AlbumRef>, more: ArtistPage.More?) {
    val nav = LocalNav.current
    Column {
        SectionTitle(title, action = stringResource(R.string.see_all), onAction = { nav.open(Route.Discography(page.ref, title, albums, more)) })
        androidx.compose.foundation.lazy.LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            items(albums, key = { it.id }) { ItemCard(it) }
        }
    }
}

@Composable
fun DiscographyScreen(route: Route.Discography, modifier: Modifier = Modifier) {
    val nav = LocalNav.current
    val data = load(route.more) { route.more?.let { Catalog.artistAlbums(it, route.artist) } ?: route.albums }
    LazyColumn(modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item { BackTitle(route.title, route.artist.name) }
        val albums = data.value ?: route.albums
        items(albums, key = { it.id }) { album ->
            ItemRow(album, onClick = { nav.open(Route.Album(album)) }, subtitle = listOfNotNull(album.kind, album.year).joinToString(" • "))
        }
        if (data.value == null && !data.failed) item { Loading() }
    }
}

/** A plain page title with a back arrow. */
@Composable
fun BackTitle(title: String, subtitle: String? = null) {
    val nav = LocalNav.current
    Row(Modifier.fillMaxWidth().statusBarsPadding().padding(end = 16.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { nav.back() }, modifier = Modifier.padding(start = 4.dp)) {
            Icon(AppIcons.Back, contentDescription = stringResource(R.string.back))
        }
        Column {
            Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

// ---- album --------------------------------------------------------------------------------------

@Composable
fun AlbumScreen(ref: AlbumRef, modifier: Modifier = Modifier) {
    val nav = LocalNav.current
    val data = load(ref.id) { Catalog.album(ref.id) }
    val saved by MusicDb.saved.collectAsStateWithLifecycle()
    val page = data.value
    val tint = coverTint(page?.thumbnail ?: ref.thumbnail)
    LazyColumn(modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            PageHeader(
                title = page?.title ?: ref.title,
                subtitle = (page?.artistLine ?: ref.artistLine).ifEmpty { null },
                details = page?.let { p ->
                    listOfNotNull(p.kind, p.year, songCount(p.tracks.size), p.duration?.let { totalDuration(it) }).joinToString(" • ")
                },
                cover = { m -> Thumbnail(sized(page?.thumbnail ?: ref.thumbnail, 544), m, seed = ref.title, icon = AppIcons.Album) },
                tint = tint,
            )
        }
        when {
            data.failed -> item { LoadError(data.retry) }
            page == null -> item { Loading() }
            else -> {
                val origin = Origin(Origin.Kind.ALBUM, page.id, page.title, page.thumbnail)
                item {
                    val playing = playingOneOf(page.tracks) && Music.state.value.origin == origin
                    PageActions(playing, onPlay = { playOrPause(page.tracks, origin, playing) }, onShuffle = { Music.play(page.tracks, origin = origin, shuffle = true) }) {
                        val isSaved = page.id in saved
                        ActionIcon(if (isSaved) AppIcons.HeartFilled else AppIcons.Heart, stringResource(if (isSaved) R.string.remove_from_library else R.string.save_to_library), {
                            MusicDb.setSaved(page.ref, !isSaved)
                        }, on = isSaved)
                        DownloadToggle(page.tracks, on = false) { on -> if (on) Downloads.add(page.tracks) else Downloads.remove(page.tracks) }
                        page.artists.firstOrNull { it.id != null }?.let { a ->
                            ActionIcon(AppIcons.Person, stringResource(R.string.go_to_artist), { nav.open(Route.Artist(ArtistRef(a.id!!, a.name))) })
                        }
                    }
                }
                itemsIndexed(page.tracks, key = { i, s -> "$i-${s.id}" }) { i, song ->
                    SongRow(song, onClick = { Music.play(page.tracks, i, origin) }, number = i + 1)
                }
                if (page.related.isNotEmpty()) item { ItemShelf(stringResource(R.string.you_might_also_like), page.related) }
            }
        }
    }
}

// ---- playlists (YouTube Music's, the user's, Liked Songs, Downloaded, mixes) --------------------------

@Composable
fun PlaylistScreen(ref: PlaylistRef, modifier: Modifier = Modifier) {
    val data = load(ref.id) { Catalog.playlist(ref.id) }
    val saved by MusicDb.saved.collectAsStateWithLifecycle()
    val page = data.value
    val tint = coverTint(page?.thumbnail ?: ref.thumbnail)
    LazyColumn(modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            PageHeader(
                title = page?.title ?: ref.title,
                subtitle = page?.author ?: ref.subtitle?.takeIf { it.length < 40 },
                details = page?.let { p -> listOfNotNull(songCount(p.tracks.size), p.tracks.sumOf { it.duration ?: 0 }.takeIf { it > 0 }?.let { totalDuration(it) }).joinToString(" • ") },
                cover = { m -> Thumbnail(sized(page?.thumbnail ?: ref.thumbnail, 544), m, seed = ref.title) },
                tint = tint,
            )
        }
        when {
            data.failed -> item { LoadError(data.retry) }
            page == null -> item { Loading() }
            else -> {
                val origin = Origin(Origin.Kind.PLAYLIST, page.id, page.title, page.thumbnail)
                item {
                    val playing = playingOneOf(page.tracks) && Music.state.value.origin == origin
                    PageActions(playing, onPlay = { playOrPause(page.tracks, origin, playing) }, onShuffle = { Music.play(page.tracks, origin = origin, shuffle = true) }) {
                        val isSaved = page.id in saved
                        ActionIcon(if (isSaved) AppIcons.HeartFilled else AppIcons.Heart, stringResource(if (isSaved) R.string.remove_from_library else R.string.save_to_library), {
                            MusicDb.setSaved(page.ref.copy(thumbnail = page.thumbnail ?: ref.thumbnail), !isSaved)
                        }, on = isSaved)
                        DownloadToggle(page.tracks, on = false) { on -> if (on) Downloads.add(page.tracks) else Downloads.remove(page.tracks) }
                    }
                }
                itemsIndexed(page.tracks, key = { i, s -> "$i-${s.id}" }) { i, song ->
                    SongRow(song, onClick = { Music.play(page.tracks, i, origin) })
                }
            }
        }
    }
}

@Composable
fun MyPlaylistScreen(id: Long, modifier: Modifier = Modifier) {
    val nav = LocalNav.current
    val changes by MusicDb.changes.collectAsStateWithLifecycle()
    var playlist by remember { mutableStateOf<tn.onedropmusic.app.music.Playlist?>(null) }
    var songs by remember { mutableStateOf<List<Song>>(emptyList()) }
    LaunchedEffect(id, changes) {
        playlist = MusicDb.playlist(id)
        songs = MusicDb.playlistSongs(id)
    }
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    val p = playlist
    val reorder = rememberReorder { from, to ->
        songs = songs.toMutableList().apply { add(to, removeAt(from)) }
        MusicDb.movePlaylistSong(id, from, to)
    }
    LazyColumn(modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            PageHeader(
                title = p?.name ?: "",
                subtitle = null,
                details = listOfNotNull(songCount(songs.size), songs.sumOf { it.duration ?: 0 }.takeIf { it > 0 }?.let { totalDuration(it) }).joinToString(" • "),
                cover = { m -> Mosaic(songs.mapNotNull { sized(it.thumbnail, 272) }.distinct().take(4), m, seed = p?.name ?: "") },
            )
        }
        if (p != null) {
            val origin = Origin(Origin.Kind.MY_PLAYLIST, p.id.toString(), p.name, songs.firstOrNull()?.thumbnail)
            item {
                val playing = playingOneOf(songs) && Music.state.value.origin?.id == origin.id
                PageActions(playing, onPlay = { playOrPause(songs, origin, playing) }, onShuffle = { Music.play(songs, origin = origin, shuffle = true) }) {
                    DownloadToggle(songs, on = p.download) { on -> Downloads.setPlaylistDownloaded(p.id, on) }
                    ActionIcon(AppIcons.Edit, stringResource(R.string.rename), { renaming = true })
                    ActionIcon(AppIcons.Delete, stringResource(R.string.delete_playlist), { deleting = true })
                }
            }
            if (songs.isEmpty()) {
                item {
                    Text(
                        stringResource(R.string.playlist_empty), style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(24.dp),
                    )
                }
            }
            itemsIndexed(songs, key = { _, s -> s.id }) { i, song ->
                SongRow(
                    song, onClick = { Music.play(songs, i, origin) }, modifier = reorder.row(song.id),
                    menu = SongMenuRequest.Context.InMyPlaylist(p.id),
                ) { DragHandle(reorder, song.id, i, songs.size) }
            }
        }
    }
    if (renaming && p != null) {
        NameDialog(stringResource(R.string.rename), p.name, onDone = { MusicDb.renamePlaylist(p.id, it); renaming = false }, onDismiss = { renaming = false })
    }
    if (deleting && p != null) {
        AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text(stringResource(R.string.delete_playlist_title)) },
            text = { Text(stringResource(R.string.delete_playlist_text, p.name)) },
            confirmButton = {
                TextButton(onClick = {
                    deleting = false
                    if (p.download) Downloads.setPlaylistDownloaded(p.id, false)
                    MusicDb.deletePlaylist(p.id)
                    nav.back()
                }) { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { deleting = false }) { Text(stringResource(R.string.cancel)) } },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        )
    }
}

/** A cover made of an icon on a gradient (Liked Songs, Downloaded). */
@Composable
fun IconCover(icon: androidx.compose.ui.graphics.vector.ImageVector, modifier: Modifier, from: Color = MaterialTheme.colorScheme.primary) {
    Box(modifier.background(Brush.linearGradient(listOf(from, Color(0xFF2A1013)))), contentAlignment = Alignment.Center) {
        Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.fillMaxSize(0.4f))
    }
}

@Composable
fun LikedScreen(modifier: Modifier = Modifier) {
    val changes by MusicDb.changes.collectAsStateWithLifecycle()
    var songs by remember { mutableStateOf<List<Song>?>(null) }
    LaunchedEffect(changes) { songs = MusicDb.likedSongs() }
    val kept by Downloads.likedDownloaded.collectAsStateWithLifecycle()
    val list = songs.orEmpty()
    val title = stringResource(R.string.liked_songs)
    val origin = Origin(Origin.Kind.LIKED, "liked", title)
    LazyColumn(modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            PageHeader(title, null, songCount(list.size), cover = { m -> IconCover(AppIcons.HeartFilled, m) }, tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.5f))
        }
        item {
            val playing = playingOneOf(list) && Music.state.value.origin?.kind == Origin.Kind.LIKED
            PageActions(playing, onPlay = { playOrPause(list, origin, playing) }, onShuffle = { Music.play(list, origin = origin, shuffle = true) }) {
                DownloadToggle(list, on = kept) { on -> Downloads.setLikedDownloaded(on) }
            }
        }
        if (songs != null && list.isEmpty()) {
            item { Text(stringResource(R.string.liked_empty), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(24.dp)) }
        }
        itemsIndexed(list, key = { _, s -> s.id }) { i, song -> SongRow(song, onClick = { Music.play(list, i, origin) }) }
    }
}

@Composable
fun DownloadedScreen(modifier: Modifier = Modifier) {
    val changes by MusicDb.changes.collectAsStateWithLifecycle()
    var songs by remember { mutableStateOf<List<Song>?>(null) }
    var bytes by remember { mutableStateOf(0L) }
    LaunchedEffect(changes) {
        songs = MusicDb.downloadedSongs()
        bytes = MusicDb.downloadedBytes()
    }
    val queue by Downloads.state.collectAsStateWithLifecycle()
    val list = songs.orEmpty()
    val title = stringResource(R.string.downloaded)
    val origin = Origin(Origin.Kind.DOWNLOADS, "downloads", title)
    LazyColumn(modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            PageHeader(
                title, null, listOf(songCount(list.size), stringResource(R.string.megabytes, bytes / (1024 * 1024))).joinToString(" • "),
                cover = { m -> IconCover(AppIcons.Downloaded, m) },
            )
        }
        item {
            val playing = playingOneOf(list) && Music.state.value.origin?.kind == Origin.Kind.DOWNLOADS
            PageActions(playing, onPlay = { playOrPause(list, origin, playing) }, onShuffle = { Music.play(list, origin = origin, shuffle = true) })
        }
        val waiting = queue.queue.size + (if (queue.current != null) 1 else 0)
        if (waiting > 0) {
            item {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.downloading_count, waiting), style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { Downloads.cancelAll(); queue.current?.let(Downloads::cancel) }) { Text(stringResource(R.string.cancel)) }
                }
            }
        }
        if (songs != null && list.isEmpty() && waiting == 0) {
            item { Text(stringResource(R.string.downloaded_empty), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(24.dp)) }
        }
        itemsIndexed(list, key = { _, s -> s.id }) { i, song -> SongRow(song, onClick = { Music.play(list, i, origin) }) }
    }
}

@Composable
fun MixScreen(mix: Mix, modifier: Modifier = Modifier) {
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current
    val origin = Origin(Origin.Kind.MIX, mix.id, mix.title, mix.covers.firstOrNull())
    LazyColumn(modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            PageHeader(mix.title, null, mix.subtitle, cover = { m -> Mosaic(mix.covers.mapNotNull { sized(it, 272) }, m, seed = mix.title) })
        }
        item {
            val playing = playingOneOf(mix.songs) && Music.state.value.origin?.id == mix.id
            PageActions(playing, onPlay = { playOrPause(mix.songs, origin, playing) }, onShuffle = { Music.play(mix.songs, origin = origin, shuffle = true) }) {
                ActionIcon(AppIcons.PlaylistAdd, stringResource(R.string.save_as_playlist), {
                    scope.launch {
                        MusicDb.createPlaylist(mix.title, mix.songs)
                        android.widget.Toast.makeText(context, context.getString(R.string.added_to, mix.title), android.widget.Toast.LENGTH_SHORT).show()
                    }
                })
                DownloadToggle(mix.songs, on = false) { on -> if (on) Downloads.add(mix.songs) else Downloads.remove(mix.songs) }
            }
        }
        itemsIndexed(mix.songs, key = { i, s -> "$i-${s.id}" }) { i, song -> SongRow(song, onClick = { Music.play(mix.songs, i, origin) }) }
    }
}

@Composable
fun MoodScreen(mood: Mood, modifier: Modifier = Modifier) {
    val nav = LocalNav.current
    val data = load(mood.params) { Catalog.moodPlaylists(mood.params) }
    Column(modifier.fillMaxSize()) {
        BackTitle(mood.title)
        when {
            data.failed -> LoadError(data.retry)
            data.value == null -> Loading()
            else -> LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                contentPadding = PaddingValues(16.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                items(data.value, key = { it.id }) { item ->
                    Column(Modifier.clip(RoundedCornerShape(8.dp)).clickable { nav.open(item) }) {
                        Thumbnail(sized(item.thumbnail, 320), Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(8.dp)), seed = item.title)
                        Spacer(Modifier.height(6.dp))
                        Text(item.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

/** The page a route shows. */
@Composable
fun RouteScreen(route: Route, modifier: Modifier = Modifier) {
    when (route) {
        is Route.Artist -> ArtistScreen(route.ref, modifier)
        is Route.Album -> AlbumScreen(route.ref, modifier)
        is Route.Playlist -> PlaylistScreen(route.ref, modifier)
        is Route.MyPlaylist -> MyPlaylistScreen(route.id, modifier)
        Route.Liked -> LikedScreen(modifier)
        Route.Downloaded -> DownloadedScreen(modifier)
        is Route.MixPage -> MixScreen(route.mix, modifier)
        is Route.MoodPage -> MoodScreen(route.mood, modifier)
        is Route.Discography -> DiscographyScreen(route, modifier)
    }
}
