package tn.onedropmusic.app.music.ui

import android.content.Intent
import android.media.audiofx.AudioEffect
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.Player
import kotlinx.coroutines.delay
import tn.onedropmusic.app.R
import tn.onedropmusic.app.music.ArtistRef
import tn.onedropmusic.app.music.MusicDb
import tn.onedropmusic.app.music.Origin
import tn.onedropmusic.app.music.Song
import tn.onedropmusic.app.music.download.Downloads
import tn.onedropmusic.app.music.player.Music
import tn.onedropmusic.app.music.player.MusicService
import tn.onedropmusic.app.music.sized
import tn.onedropmusic.app.player.formatTime
import tn.onedropmusic.app.separate.Jobs
import tn.onedropmusic.app.ui.AppIcons
import tn.onedropmusic.app.ui.Thumbnail

/** Where the song is, kept fresh while it plays. */
@Composable
private fun rememberPosition(s: Music.State): Long {
    var position by remember { mutableLongStateOf(Music.position()) }
    LaunchedEffect(s.song?.id, s.playing) {
        do {
            position = Music.position()
            delay(250)
        } while (s.playing)
    }
    return position
}

/** The song playing, full screen: cover, ♥, seek, controls, queue, download, and its stems. */
@Composable
fun NowPlaying(isSeparated: (String) -> Boolean, onOpenStems: (String) -> Unit) {
    val nav = LocalNav.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val s by Music.state.collectAsStateWithLifecycle()
    val liked by MusicDb.liked.collectAsStateWithLifecycle()
    val downloaded by MusicDb.downloaded.collectAsStateWithLifecycle()
    val song = s.song ?: return
    val tint = coverTint(song.thumbnail)
    var queueOpen by remember { mutableStateOf(false) }
    val position = rememberPosition(s)
    var dragging by remember { mutableStateOf(false) }
    var dragValue by remember { mutableFloatStateOf(0f) }

    Box(
        Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(tint, MaterialTheme.colorScheme.background)))
            .clickable(enabled = false) {},
    ) {
        // Over the app, outside its Scaffold: white text and icons, as on the rest of the app.
        CompositionLocalProvider(LocalContentColor provides Color.White) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(horizontal = 20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
                IconButton(onClick = { nav.nowPlaying = false }) { Icon(AppIcons.Down, contentDescription = stringResource(R.string.close), modifier = Modifier.size(30.dp)) }
                Column(
                    Modifier.weight(1f).clip(RoundedCornerShape(8.dp)).clickable(enabled = s.origin != null) {
                        s.origin?.takeIf { it.kind != Origin.Kind.SONG && it.kind != Origin.Kind.RADIO }?.let { openOrigin(nav, it, scope) }
                    },
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        stringResource(R.string.playing_from).uppercase(), style = MaterialTheme.typography.labelSmall,
                        color = Color.White.copy(alpha = 0.7f), letterSpacing = MaterialTheme.typography.labelSmall.letterSpacing,
                    )
                    Text(
                        s.origin?.title ?: song.title, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
                    )
                }
                IconButton(onClick = { nav.showMenu(song) }) { Icon(AppIcons.More, contentDescription = stringResource(R.string.more)) }
            }
            Spacer(Modifier.weight(1f))
            Thumbnail(
                sized(song.thumbnail, 800),
                Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(10.dp)),
                seed = song.title,
            )
            Spacer(Modifier.weight(1f))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        song.title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold,
                        maxLines = 1, modifier = Modifier.basicMarquee(),
                    )
                    val artist = song.artists.firstOrNull { it.id != null }
                    Text(
                        song.artistLine, style = MaterialTheme.typography.bodyLarge, color = Color.White.copy(alpha = 0.75f),
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.clickable(enabled = artist != null) { artist?.let { nav.open(Route.Artist(ArtistRef(it.id!!, it.name))) } },
                    )
                }
                val isLiked = song.id in liked
                IconButton(onClick = { Music.toggleLike(song) }) {
                    Icon(
                        if (isLiked) AppIcons.HeartFilled else AppIcons.Heart,
                        contentDescription = stringResource(if (isLiked) R.string.remove_from_liked else R.string.add_to_liked),
                        tint = if (isLiked) MaterialTheme.colorScheme.primary else Color.White, modifier = Modifier.size(28.dp),
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            val duration = s.duration.coerceAtLeast(1)
            val shown = if (dragging) dragValue else position.toFloat()
            Slider(
                value = shown.coerceIn(0f, duration.toFloat()),
                onValueChange = { dragging = true; dragValue = it },
                onValueChangeFinished = { Music.seek(dragValue.toLong()); dragging = false },
                valueRange = 0f..duration.toFloat(),
                colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = Color.White, inactiveTrackColor = Color.White.copy(alpha = 0.25f)),
                modifier = Modifier.height(24.dp),
            )
            Row {
                Text(formatTime(shown / 1000.0), style = MaterialTheme.typography.labelSmall, color = Color.White.copy(alpha = 0.7f))
                Spacer(Modifier.weight(1f))
                Text(if (s.duration > 0) formatTime(s.duration / 1000.0) else "", style = MaterialTheme.typography.labelSmall, color = Color.White.copy(alpha = 0.7f))
            }
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { Music.setShuffle(!s.shuffle) }) {
                    Icon(AppIcons.Shuffle, contentDescription = stringResource(R.string.shuffle), tint = if (s.shuffle) MaterialTheme.colorScheme.primary else Color.White)
                }
                IconButton(onClick = Music::previous, modifier = Modifier.size(56.dp)) {
                    Icon(AppIcons.SkipPrevious, contentDescription = stringResource(R.string.previous), modifier = Modifier.size(38.dp))
                }
                Box(
                    Modifier.size(70.dp).clip(CircleShape).background(Color.White).clickable { Music.toggle() },
                    contentAlignment = Alignment.Center,
                ) {
                    if (s.loading) {
                        CircularProgressIndicator(Modifier.size(30.dp), color = Color.Black, strokeWidth = 3.dp)
                    } else {
                        Icon(
                            if (s.playing) AppIcons.Pause else AppIcons.Play,
                            contentDescription = stringResource(if (s.playing) R.string.pause else R.string.play),
                            tint = Color.Black, modifier = Modifier.size(36.dp),
                        )
                    }
                }
                IconButton(onClick = Music::next, enabled = s.hasNext, modifier = Modifier.size(56.dp)) {
                    Icon(AppIcons.SkipNext, contentDescription = stringResource(R.string.next), modifier = Modifier.size(38.dp))
                }
                IconButton(onClick = Music::cycleRepeat) {
                    Icon(
                        if (s.repeat == Player.REPEAT_MODE_ONE) AppIcons.RepeatOne else AppIcons.Repeat,
                        contentDescription = stringResource(R.string.repeat),
                        tint = if (s.repeat != Player.REPEAT_MODE_OFF) MaterialTheme.colorScheme.primary else Color.White,
                    )
                }
            }
            s.error?.let {
                Text(
                    stringResource(R.string.play_failed), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
                    textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth().padding(bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                val isDownloaded = song.id in downloaded
                val queue by Downloads.state.collectAsStateWithLifecycle()
                if (queue.current == song.id || queue.queue.any { it.id == song.id }) {
                    Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp) }
                } else {
                    ActionIcon(
                        if (isDownloaded) AppIcons.Downloaded else AppIcons.Download,
                        stringResource(if (isDownloaded) R.string.remove_download else R.string.download),
                        { if (isDownloaded) Downloads.remove(listOf(song)) else Downloads.add(listOf(song)) },
                        on = isDownloaded, size = 24.dp,
                    )
                }
                Spacer(Modifier.weight(1f))
                // OneDrop's own: this song's stems (vocals, drums, bass, guitar, piano…), chords, key, tempo.
                val separated = isSeparated(song.id)
                val jobs by Jobs.jobs.collectAsStateWithLifecycle()
                val separating = jobs.any { it.id == song.id && it.active }
                TextButton(enabled = !separating, onClick = {
                    if (separated) {
                        onOpenStems(song.id)
                    } else {
                        separate(context, song)
                        Toast.makeText(context, R.string.separating_toast, Toast.LENGTH_LONG).show()
                    }
                }) {
                    Icon(AppIcons.Split, contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        stringResource(
                            when {
                                separating -> R.string.separating_short
                                separated -> R.string.open_stems_short
                                else -> R.string.separate_short
                            },
                        ),
                        color = Color.White.copy(alpha = if (separating) 0.6f else 1f),
                    )
                }
                Spacer(Modifier.weight(1f))
                EqualizerButton()
                ActionIcon(AppIcons.Queue, stringResource(R.string.queue), { queueOpen = true }, size = 24.dp)
            }
        }
        }
    }
    if (queueOpen) QueueSheet(onDismiss = { queueOpen = false })
}

/**
 * The phone's equalizer on the music (Samsung's, or an equalizer app), as Spotify's Equalizer
 * opens it; not shown when the phone has none.
 */
@Composable
private fun EqualizerButton() {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { }
    val session = MusicService.audioSessionId
    if (session == androidx.media3.common.C.AUDIO_SESSION_ID_UNSET) return
    val intent = remember(session) {
        Intent(AudioEffect.ACTION_DISPLAY_AUDIO_EFFECT_CONTROL_PANEL)
            .putExtra(AudioEffect.EXTRA_AUDIO_SESSION, session)
            .putExtra(AudioEffect.EXTRA_PACKAGE_NAME, context.packageName)
            .putExtra(AudioEffect.EXTRA_CONTENT_TYPE, AudioEffect.CONTENT_TYPE_MUSIC)
    }
    val available = remember(intent) { context.packageManager.resolveActivity(intent, 0) != null }
    if (available) {
        ActionIcon(AppIcons.Equalizer, stringResource(R.string.equalizer), { runCatching { launcher.launch(intent) } }, size = 24.dp)
    }
}

/** The queue: the song playing, then the songs added, then the rest of where it plays from. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun QueueSheet(onDismiss: () -> Unit) {
    val s by Music.state.collectAsStateWithLifecycle()
    val reorder = rememberReorder { from, to -> Music.moveInQueue(s.upNext[from], s.upNext[to]) }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = MaterialTheme.colorScheme.surfaceContainer) {
        LazyColumn(Modifier.navigationBarsPadding(), contentPadding = PaddingValues(bottom = 16.dp)) {
            s.song?.let { current ->
                item { QueueTitle(stringResource(R.string.now_playing)) }
                item { SongRow(current, onClick = {}) }
            }
            // Keys that follow a song when it moves: its id, and which time it comes in the queue.
            val seen = HashMap<String, Int>()
            val keys = s.upNext.associateWith { i ->
                val id = s.queue.getOrNull(i)?.id ?: "?"
                val n = seen.merge(id, 1, Int::plus)!!
                "$id#$n"
            }
            val queued = s.upNext.filter { s.queued.getOrElse(it) { false } }
            val rest = s.upNext.filter { !s.queued.getOrElse(it) { false } }
            // Dragging moves songs in the queue's own order: only without shuffle.
            val canDrag = !s.shuffle
            if (queued.isNotEmpty()) item { QueueTitle(stringResource(R.string.next_in_queue)) }
            items(queued, key = { keys.getValue(it) }) { index ->
                QueueRow(s, index, keys.getValue(index), reorder, canDrag)
            }
            if (rest.isNotEmpty()) item { QueueTitle(s.origin?.let { stringResource(R.string.next_from, it.title) } ?: stringResource(R.string.next_up)) }
            items(rest, key = { keys.getValue(it) }) { index ->
                QueueRow(s, index, keys.getValue(index), reorder, canDrag)
            }
        }
    }
}

@Composable
private fun QueueRow(s: Music.State, index: Int, key: String, reorder: Reorder, canDrag: Boolean) {
    val song = s.queue.getOrNull(index) ?: return
    SongRow(
        song, onClick = { Music.skipTo(index) }, modifier = reorder.row(key),
        menu = SongMenuRequest.Context.InQueue(index),
    ) {
        if (canDrag) DragHandle(reorder, key, s.upNext.indexOf(index), s.upNext.size)
    }
}

@Composable
private fun QueueTitle(text: String) {
    Text(
        text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp),
    )
}

/** Above the tabs while there's music: the song, ♥, play / pause; tap opens Now Playing. */
@Composable
fun MusicMiniPlayer(s: Music.State, modifier: Modifier = Modifier) {
    val nav = LocalNav.current
    val song: Song = s.song ?: return
    val liked by MusicDb.liked.collectAsStateWithLifecycle()
    val tint = coverTint(song.thumbnail)
    val position = rememberPosition(s)
    Surface(
        shape = RoundedCornerShape(8.dp), color = tint,
        modifier = modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
    ) {
        Column(Modifier.clickable { nav.nowPlaying = true }) {
            Row(Modifier.padding(start = 8.dp, top = 8.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Thumbnail(sized(song.thumbnail, 120), Modifier.size(40.dp).clip(RoundedCornerShape(4.dp)), seed = song.title)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(song.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(song.artistLine, style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.7f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                val isLiked = song.id in liked
                IconButton(onClick = { Music.toggleLike(song) }) {
                    Icon(
                        if (isLiked) AppIcons.HeartFilled else AppIcons.Heart,
                        contentDescription = stringResource(if (isLiked) R.string.remove_from_liked else R.string.add_to_liked),
                        tint = if (isLiked) MaterialTheme.colorScheme.primary else Color.White,
                    )
                }
                if (s.loading) {
                    Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(20.dp), color = Color.White, strokeWidth = 2.dp) }
                } else {
                    IconButton(onClick = Music::toggle) {
                        Icon(
                            if (s.playing) AppIcons.Pause else AppIcons.Play,
                            contentDescription = stringResource(if (s.playing) R.string.pause else R.string.play), modifier = Modifier.size(28.dp),
                        )
                    }
                }
            }
            LinearProgressIndicator(
                progress = { if (s.duration > 0) (position.toFloat() / s.duration).coerceIn(0f, 1f) else 0f },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp).height(2.dp),
                color = Color.White, trackColor = Color.White.copy(alpha = 0.2f), strokeCap = StrokeCap.Butt, gapSize = 0.dp, drawStopIndicator = {},
            )
        }
    }
}
