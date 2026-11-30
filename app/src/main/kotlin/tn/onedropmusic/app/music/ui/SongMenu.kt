package tn.onedropmusic.app.music.ui

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import tn.onedropmusic.app.R
import tn.onedropmusic.app.music.AlbumRef
import tn.onedropmusic.app.music.ArtistRef
import tn.onedropmusic.app.music.MusicDb
import tn.onedropmusic.app.music.Playlist
import tn.onedropmusic.app.music.Song
import tn.onedropmusic.app.music.download.Downloads
import tn.onedropmusic.app.music.player.Music
import tn.onedropmusic.app.music.sized
import tn.onedropmusic.app.separate.Jobs
import tn.onedropmusic.app.ui.AppIcons
import tn.onedropmusic.app.ui.Mosaic
import tn.onedropmusic.app.ui.Thumbnail

/**
 * A song's menu (its ⋮, or a long press): like, playlists, queue, download, separate into stems,
 * its artist and album, radio, hide. [isSeparated] tells whether the stems are in the library;
 * [onOpenStems] opens them in the stem player.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SongMenu(request: SongMenuRequest, isSeparated: (String) -> Boolean, onOpenStems: (String) -> Unit) {
    val nav = LocalNav.current
    val context = LocalContext.current
    val song = request.song
    val liked by MusicDb.liked.collectAsStateWithLifecycle()
    val downloaded by MusicDb.downloaded.collectAsStateWithLifecycle()
    val hidden by MusicDb.hidden.collectAsStateWithLifecycle()
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    fun done(action: () -> Unit) {
        action()
        scope.launch { sheet.hide() }.invokeOnCompletion { if (nav.menu == request) nav.menu = null }
    }
    ModalBottomSheet(onDismissRequest = { nav.menu = null }, sheetState = sheet, containerColor = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.navigationBarsPadding()) {
            Row(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Thumbnail(sized(song.thumbnail, 160), Modifier.size(52.dp).clip(RoundedCornerShape(6.dp)), seed = song.title)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(song.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                    Text(song.artistLine, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            HorizontalDivider(Modifier.padding(vertical = 4.dp), color = MaterialTheme.colorScheme.outlineVariant)
            val isLiked = song.id in liked
            MenuItem(if (isLiked) AppIcons.HeartFilled else AppIcons.Heart, stringResource(if (isLiked) R.string.remove_from_liked else R.string.add_to_liked), on = isLiked) {
                done { MusicDb.setLiked(song, !isLiked) }
            }
            MenuItem(AppIcons.PlaylistAdd, stringResource(R.string.add_to_playlist)) { done { nav.addToPlaylist = listOf(song) } }
            when (val c = request.context) {
                is SongMenuRequest.Context.InMyPlaylist -> MenuItem(AppIcons.Close, stringResource(R.string.remove_from_playlist)) {
                    done { MusicDb.removeFromPlaylist(c.playlistId, song.id) }
                }
                is SongMenuRequest.Context.InQueue -> MenuItem(AppIcons.Close, stringResource(R.string.remove_from_queue)) {
                    done { Music.removeFromQueue(c.index) }
                }
                SongMenuRequest.Context.None -> Unit
            }
            MenuItem(AppIcons.PlayNext, stringResource(R.string.play_next)) { done { Music.playNext(listOf(song)) } }
            MenuItem(AppIcons.Queue, stringResource(R.string.add_to_queue)) {
                done {
                    Music.addToQueue(listOf(song))
                    Toast.makeText(context, R.string.added_to_queue, Toast.LENGTH_SHORT).show()
                }
            }
            val isDownloaded = song.id in downloaded
            MenuItem(if (isDownloaded) AppIcons.Downloaded else AppIcons.Download, stringResource(if (isDownloaded) R.string.remove_download else R.string.download), on = isDownloaded) {
                done { if (isDownloaded) Downloads.remove(listOf(song)) else Downloads.add(listOf(song)) }
            }
            if (isSeparated(song.id)) {
                MenuItem(AppIcons.Split, stringResource(R.string.open_stems)) { done { onOpenStems(song.id) } }
            } else {
                MenuItem(AppIcons.Split, stringResource(R.string.separate_stems)) {
                    done {
                        separate(context, song)
                        Toast.makeText(context, R.string.separating_toast, Toast.LENGTH_LONG).show()
                    }
                }
            }
            song.artists.firstOrNull { it.id != null }?.let { a ->
                MenuItem(AppIcons.Person, stringResource(R.string.go_to_artist)) { done { nav.open(Route.Artist(ArtistRef(a.id!!, a.name))) } }
            }
            song.album?.takeIf { it.id != null }?.let { a ->
                MenuItem(AppIcons.Album, stringResource(R.string.go_to_album)) {
                    done { nav.open(Route.Album(AlbumRef(a.id!!, a.name, song.artists, thumbnail = song.thumbnail))) }
                }
            }
            MenuItem(AppIcons.Radio, stringResource(R.string.start_radio)) { done { Music.startRadio(song) } }
            val isHidden = song.id in hidden
            MenuItem(AppIcons.Hide, stringResource(if (isHidden) R.string.show_again else R.string.not_interested)) {
                done { MusicDb.setHidden(song.id, "song", !isHidden) }
            }
            Spacer(Modifier.size(8.dp))
        }
    }
}

/** Queues [song]'s separation: from its file if it's downloaded, else from YouTube. */
fun separate(context: android.content.Context, song: Song) {
    val file = MusicDb.downloaded.value[song.id]?.takeIf { java.io.File(it).isFile }
    val title = if (song.artists.isEmpty()) song.title else "${song.artistLine} - ${song.title}"
    Jobs.add(
        context,
        Jobs.Job(
            id = song.id,
            title = title,
            source = if (file != null) Jobs.Source.LocalFile(file, keep = true) else Jobs.Source.YouTube(song.id),
            thumbnail = sized(song.thumbnail, 544),
        ),
    )
}

@Composable
private fun MenuItem(icon: ImageVector, label: String, on: Boolean = false, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(18.dp))
        Text(label, style = MaterialTheme.typography.bodyLarge)
    }
}

/** Picks the playlist [songs] go into, or makes a new one. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddToPlaylistSheet(songs: List<Song>) {
    val nav = LocalNav.current
    val context = LocalContext.current
    val changes by MusicDb.changes.collectAsStateWithLifecycle()
    var playlists by remember { mutableStateOf<List<Playlist>>(emptyList()) }
    LaunchedEffect(changes) { playlists = MusicDb.playlists() }
    var naming by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun added(name: String) {
        Toast.makeText(context, context.getString(R.string.added_to, name), Toast.LENGTH_SHORT).show()
        nav.addToPlaylist = null
    }
    ModalBottomSheet(onDismissRequest = { nav.addToPlaylist = null }, containerColor = MaterialTheme.colorScheme.surfaceContainer) {
        Text(stringResource(R.string.add_to_playlist), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
        LazyColumn(Modifier.navigationBarsPadding()) {
            item {
                MenuItem(AppIcons.Plus, stringResource(R.string.new_playlist)) { naming = true }
            }
            items(playlists, key = { it.id }) { p ->
                Row(
                    Modifier.fillMaxWidth().clickable {
                        MusicDb.addToPlaylist(p.id, songs)
                        if (p.download) Downloads.add(songs)
                        added(p.name)
                    }.padding(horizontal = 20.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Mosaic(p.covers.map { sized(it, 120)!! }, Modifier.size(48.dp).clip(RoundedCornerShape(6.dp)), seed = p.name)
                    Spacer(Modifier.width(14.dp))
                    Column {
                        Text(p.name, style = MaterialTheme.typography.bodyLarge)
                        Text(songCount(p.count), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
    if (naming) {
        NameDialog(
            title = stringResource(R.string.new_playlist),
            initial = "",
            onDone = { name ->
                naming = false
                scope.launch {
                    MusicDb.createPlaylist(name, songs)
                    added(name)
                }
            },
            onDismiss = { naming = false },
        )
    }
}

/** A name to type (a new playlist, a rename). */
@Composable
fun NameDialog(title: String, initial: String, onDone: (String) -> Unit, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true, placeholder = { Text(stringResource(R.string.playlist_name)) }) },
        confirmButton = { TextButton(enabled = name.isNotBlank(), onClick = { onDone(name.trim()) }) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
    )
}

@Composable
fun songCount(n: Int): String = if (n == 1) stringResource(R.string.one_song) else stringResource(R.string.n_songs, n)
