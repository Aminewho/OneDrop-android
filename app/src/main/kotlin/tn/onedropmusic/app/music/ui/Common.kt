package tn.onedropmusic.app.music.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import tn.onedropmusic.app.R
import tn.onedropmusic.app.music.AlbumRef
import tn.onedropmusic.app.music.ArtistRef
import tn.onedropmusic.app.music.Item
import tn.onedropmusic.app.music.MusicDb
import tn.onedropmusic.app.music.PlaylistRef
import tn.onedropmusic.app.music.Song
import tn.onedropmusic.app.music.download.Downloads
import tn.onedropmusic.app.music.player.Music
import tn.onedropmusic.app.music.sized
import tn.onedropmusic.app.ui.AppIcons
import tn.onedropmusic.app.ui.Thumbnail

/** A song in a list: cover (or its number in an album), title, artists; tap plays, ⋮ opens its menu. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SongRow(
    song: Song,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    number: Int? = null,
    menu: SongMenuRequest.Context = SongMenuRequest.Context.None,
    subtitle: String? = null,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    val nav = LocalNav.current
    val colors = MaterialTheme.colorScheme
    val current by Music.state.collectAsStateWithLifecycle()
    val downloaded by MusicDb.downloaded.collectAsStateWithLifecycle()
    val playing = current.song?.id == song.id
    Row(
        modifier.fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = { nav.showMenu(song, menu) })
            .padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (number != null) {
            Text(
                number.toString(), style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center,
                color = if (playing) colors.primary else colors.onSurfaceVariant, modifier = Modifier.width(32.dp),
            )
        } else {
            Thumbnail(sized(song.thumbnail, 120), Modifier.size(48.dp).clip(RoundedCornerShape(6.dp)), seed = song.title)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                song.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge,
                color = if (playing) colors.primary else colors.onSurface,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (song.id in downloaded) {
                    Icon(AppIcons.Downloaded, contentDescription = stringResource(R.string.downloaded), tint = colors.primary, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                }
                if (song.explicit) {
                    ExplicitBadge()
                    Spacer(Modifier.width(4.dp))
                }
                Text(
                    subtitle ?: song.artistLine, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                )
            }
        }
        trailing()
        IconButton(onClick = { nav.showMenu(song, menu) }) {
            Icon(AppIcons.More, contentDescription = stringResource(R.string.more), tint = colors.onSurfaceVariant)
        }
    }
}

@Composable
fun ExplicitBadge() {
    Box(
        Modifier.clip(RoundedCornerShape(2.dp)).background(MaterialTheme.colorScheme.onSurfaceVariant).padding(horizontal = 3.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text("E", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.surface, fontWeight = FontWeight.Bold)
    }
}

/** An artist, album or playlist in a list (search results, the library). */
@Composable
fun ItemRow(item: Item, onClick: () -> Unit, subtitle: String? = null, trailing: @Composable RowScope.() -> Unit = {}) {
    val colors = MaterialTheme.colorScheme
    val circle = item is ArtistRef
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Thumbnail(
            sized(item.thumbnail, 160), Modifier.size(56.dp).clip(if (circle) CircleShape else RoundedCornerShape(6.dp)),
            seed = item.title, icon = iconFor(item),
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(item.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
            Text(
                subtitle ?: itemSubtitle(item), maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
            )
        }
        trailing()
    }
}

fun iconFor(item: Item): ImageVector = when (item) {
    is ArtistRef -> AppIcons.Person
    is AlbumRef -> AppIcons.Album
    else -> AppIcons.Note
}

@Composable
fun itemSubtitle(item: Item): String = when (item) {
    is Song -> listOf(stringResource(if (item.isVideo) R.string.kind_video else R.string.kind_song), item.artistLine).filter { it.isNotEmpty() }.joinToString(" • ")
    is ArtistRef -> stringResource(R.string.kind_artist)
    is AlbumRef -> listOfNotNull(item.kind, item.artistLine.ifEmpty { null }, item.year).joinToString(" • ")
    is PlaylistRef -> listOfNotNull(stringResource(R.string.kind_playlist), item.subtitle?.takeIf { it.length < 40 }).joinToString(" • ")
}

/** A square card in a shelf (an album, a playlist, a mix), or a round one (an artist). */
@Composable
fun Card(
    title: String,
    subtitle: String?,
    onClick: () -> Unit,
    width: Dp = 148.dp,
    circle: Boolean = false,
    cover: @Composable (Modifier) -> Unit,
) {
    Column(Modifier.width(width).clip(RoundedCornerShape(8.dp)).clickable(onClick = onClick).padding(bottom = 4.dp)) {
        cover(Modifier.fillMaxWidth().aspectRatio(1f).clip(if (circle) CircleShape else RoundedCornerShape(8.dp)))
        Spacer(Modifier.height(8.dp))
        Text(
            title, maxLines = if (subtitle == null) 2 else 1, overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.titleSmall, textAlign = if (circle) TextAlign.Center else TextAlign.Start,
            modifier = Modifier.fillMaxWidth(),
        )
        if (subtitle != null) {
            Text(
                subtitle, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = if (circle) TextAlign.Center else TextAlign.Start,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/** A catalog item as a card: opens its page (a song plays). */
@Composable
fun ItemCard(item: Item, onPlaySong: (Song) -> Unit = {}) {
    val nav = LocalNav.current
    Card(
        title = item.title,
        subtitle = when (item) {
            is AlbumRef -> listOfNotNull(item.year, item.artistLine.ifEmpty { null }).joinToString(" • ").ifEmpty { null }
            is Song -> item.artistLine
            is PlaylistRef -> item.subtitle
            is ArtistRef -> stringResource(R.string.kind_artist)
        },
        onClick = { if (item is Song) onPlaySong(item) else nav.open(item) },
        circle = item is ArtistRef,
    ) { m -> Thumbnail(sized(item.thumbnail, 320), m, seed = item.title, icon = iconFor(item)) }
}

/** A titled row of cards. */
@Composable
fun Shelf(title: String, modifier: Modifier = Modifier, subtitle: String? = null, content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit) {
    Column(modifier.padding(top = 20.dp)) {
        if (subtitle != null) {
            Text(subtitle, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp))
        }
        Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 16.dp))
        Spacer(Modifier.height(12.dp))
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), content = content)
    }
}

/** Shelf of catalog items. */
@Composable
fun ItemShelf(title: String, items: List<Item>, onPlaySong: (Song) -> Unit = {}) {
    if (items.isEmpty()) return
    Shelf(title) { items(items, key = { it.javaClass.simpleName + it.id }) { ItemCard(it, onPlaySong) } }
}

/** A section's title in a page. */
@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier, action: String? = null, onAction: () -> Unit = {}) {
    Row(modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 24.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
        if (action != null) {
            Text(
                action, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.clip(RoundedCornerShape(50)).clickable(onClick = onAction).padding(horizontal = 10.dp, vertical = 6.dp),
            )
        }
    }
}

/** The big round red play button of a page (pause while that page's songs play). */
@Composable
fun BigPlayButton(playing: Boolean, onClick: () -> Unit, size: Dp = 56.dp) {
    Box(
        Modifier.size(size).clip(CircleShape).background(MaterialTheme.colorScheme.primary).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            if (playing) AppIcons.Pause else AppIcons.Play,
            contentDescription = stringResource(if (playing) R.string.pause else R.string.play),
            tint = Color.White, modifier = Modifier.size(size * 0.5f),
        )
    }
}

/** An icon button of a page's action row (shuffle, ♥, download…), [on] in red. */
@Composable
fun ActionIcon(icon: ImageVector, description: String, onClick: () -> Unit, on: Boolean = false, size: Dp = 28.dp) {
    IconButton(onClick = onClick) {
        Icon(icon, contentDescription = description, tint = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(size))
    }
}

/** A page's download toggle: all downloaded (red), being downloaded (a spinner), or not. */
@Composable
fun DownloadToggle(songs: List<Song>, on: Boolean, onToggle: (Boolean) -> Unit) {
    val downloaded by MusicDb.downloaded.collectAsStateWithLifecycle()
    val queue by Downloads.state.collectAsStateWithLifecycle()
    val busy = songs.any { s -> queue.current == s.id || queue.queue.any { it.id == s.id } }
    val all = songs.isNotEmpty() && songs.all { it.id in downloaded }
    if (busy) {
        Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp) }
    } else {
        ActionIcon(
            if (all || on) AppIcons.Downloaded else AppIcons.Download,
            stringResource(if (all || on) R.string.remove_download else R.string.download),
            onClick = { onToggle(!(all || on)) }, on = all || on,
        )
    }
}

/** A page's top: back, then (scrolling with the page) its picture, title and details. */
@Composable
fun PageHeader(
    title: String,
    subtitle: String?,
    details: String?,
    cover: @Composable (Modifier) -> Unit,
    circle: Boolean = false,
    tint: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
) {
    val nav = LocalNav.current
    Column(
        Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(tint, MaterialTheme.colorScheme.background))).statusBarsPadding(),
    ) {
        IconButton(onClick = { nav.back() }, modifier = Modifier.padding(start = 4.dp)) {
            Icon(AppIcons.Back, contentDescription = stringResource(R.string.back))
        }
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            cover(Modifier.size(220.dp).clip(if (circle) CircleShape else RoundedCornerShape(8.dp)))
        }
        Spacer(Modifier.height(20.dp))
        Text(title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 16.dp))
        if (subtitle != null) {
            Text(subtitle, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
        }
        if (details != null) {
            Text(details, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp))
        }
    }
}

/** A page's action row: [left] (♥, download…), then shuffle and the big play button. */
@Composable
fun PageActions(
    playing: Boolean,
    onPlay: () -> Unit,
    onShuffle: () -> Unit,
    left: @Composable RowScope.() -> Unit = {},
) {
    Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 16.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        left()
        Spacer(Modifier.weight(1f))
        ActionIcon(AppIcons.Shuffle, stringResource(R.string.shuffle), onShuffle)
        Spacer(Modifier.width(8.dp))
        BigPlayButton(playing, onPlay)
    }
}

@Composable
fun Loading() {
    Box(Modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
}

/** Something couldn't load (often: no connection), with Try again. */
@Composable
fun LoadError(onRetry: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            stringResource(R.string.load_failed), style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(16.dp))
        Button(onClick = onRetry) { Text(stringResource(R.string.try_again)) }
    }
}

/** "1 h 12 min" or "43 min" for a list's total. */
@Composable
fun totalDuration(seconds: Int): String {
    val minutes = (seconds + 30) / 60
    return if (minutes >= 60) stringResource(R.string.hours_minutes, minutes / 60, minutes % 60) else stringResource(R.string.minutes, minutes)
}

/** True while one of [songs] is the one playing (a page's play button shows pause). */
@Composable
fun playingOneOf(songs: List<Song>): Boolean {
    val s by Music.state.collectAsStateWithLifecycle()
    return s.playing && s.song != null && songs.any { it.id == s.song?.id }
}
