package tn.onedropmusic.app.music.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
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
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import tn.onedropmusic.app.R
import tn.onedropmusic.app.music.AlbumRef
import tn.onedropmusic.app.music.ArtistRef
import tn.onedropmusic.app.music.Catalog
import tn.onedropmusic.app.music.MusicDb
import tn.onedropmusic.app.music.Origin
import tn.onedropmusic.app.music.PlaylistRef
import tn.onedropmusic.app.music.player.Music
import tn.onedropmusic.app.music.recs.HomeFeed
import tn.onedropmusic.app.music.recs.Recommender
import tn.onedropmusic.app.music.sized
import tn.onedropmusic.app.ui.AppIcons
import tn.onedropmusic.app.ui.Mosaic
import tn.onedropmusic.app.ui.Thumbnail
import java.util.Calendar

@Composable
fun HomeScreen(modifier: Modifier = Modifier) {
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    val home by HomeFeed.state.collectAsStateWithLifecycle()
    val changes by MusicDb.changes.collectAsStateWithLifecycle()
    var recent by remember { mutableStateOf<List<Origin>>(emptyList()) }
    LaunchedEffect(changes) { recent = MusicDb.recentlyPlayed(6) }
    LaunchedEffect(Unit) { HomeFeed.refresh() }
    val shelves = load(Unit) { Catalog.home() }
    var picking by rememberSaveable { mutableStateOf(false) }
    if (picking) {
        ArtistPicker(modifier, onDone = {
            picking = false
            scope.launch { HomeFeed.refresh(force = true) }
        })
        return
    }
    val feed = home.feed
    LazyColumn(modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item { Greeting() }
        if (recent.isNotEmpty()) item { RecentGrid(recent, feed, scope) }
        if (home.coldStart) item { ColdStartCard { picking = true } }
        if (feed != null) {
            val made = listOfNotNull(feed.discover) + feed.mixes
            if (made.isNotEmpty()) {
                item {
                    Shelf(stringResource(R.string.made_for_you)) {
                        items(made, key = { it.id }) { mix ->
                            Card(mix.title, mix.subtitle, onClick = { nav.open(Route.MixPage(mix)) }) { m ->
                                Mosaic(mix.covers.mapNotNull { sized(it, 160) }, m, seed = mix.title)
                            }
                        }
                    }
                }
            }
            if (feed.topArtists.isNotEmpty()) item { ItemShelf(stringResource(R.string.your_top_artists), feed.topArtists) }
            if (feed.suggestedArtists.isNotEmpty()) item { ItemShelf(stringResource(R.string.artists_you_might_like), feed.suggestedArtists) }
        } else if (home.building) {
            item {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 20.dp)) {
                    Text(stringResource(R.string.making_mixes), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(8.dp))
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            }
        }
        shelves.value?.let { list ->
            items(list, key = { "yt-" + it.title }) { shelf ->
                ItemShelf(shelf.title, shelf.items, onPlaySong = { Music.play(listOf(it), origin = Origin(Origin.Kind.SONG, it.id, it.title, it.thumbnail)) })
            }
        }
        if (shelves.failed && feed == null && recent.isEmpty()) item { LoadError(shelves.retry) }
    }
}

@Composable
private fun Greeting() {
    val hour = remember { Calendar.getInstance().get(Calendar.HOUR_OF_DAY) }
    val text = stringResource(
        when (hour) {
            in 5..11 -> R.string.good_morning
            in 12..17 -> R.string.good_afternoon
            else -> R.string.good_evening
        },
    )
    Row(Modifier.fillMaxWidth().statusBarsPadding().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        androidx.compose.foundation.Image(painterResource(R.drawable.logo_drop), contentDescription = null, modifier = Modifier.size(width = 22.dp, height = 31.dp))
        Spacer(Modifier.width(10.dp))
        Text(text, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
    }
}

/** The last places music was played from, as tiles (2 per row). */
@Composable
private fun RecentGrid(recent: List<Origin>, feed: Recommender.Feed?, scope: CoroutineScope) {
    val nav = LocalNav.current
    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        recent.chunked(2).forEach { pair ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                pair.forEach { o ->
                    Surface(
                        shape = RoundedCornerShape(6.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.weight(1f).height(56.dp).clip(RoundedCornerShape(6.dp)).clickable { openOrigin(nav, o, scope, feed) },
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            OriginCover(o, Modifier.size(56.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(o.title, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun OriginCover(o: Origin, modifier: Modifier) {
    when (o.kind) {
        Origin.Kind.LIKED -> IconCover(AppIcons.HeartFilled, modifier)
        Origin.Kind.DOWNLOADS -> IconCover(AppIcons.Downloaded, modifier)
        Origin.Kind.ARTIST -> Thumbnail(sized(o.thumbnail, 120), modifier.clip(CircleShape), seed = o.title, icon = AppIcons.Person)
        else -> Thumbnail(sized(o.thumbnail, 120), modifier, seed = o.title)
    }
}

/** Opens (or plays) where music was played from: its page, or the song / radio / mix again. */
fun openOrigin(nav: Navigator, origin: Origin, scope: CoroutineScope, feed: Recommender.Feed? = HomeFeed.state.value.feed) {
    when (origin.kind) {
        Origin.Kind.ALBUM -> nav.open(Route.Album(AlbumRef(origin.id, origin.title, thumbnail = origin.thumbnail)))
        Origin.Kind.ARTIST -> nav.open(Route.Artist(ArtistRef(origin.id, origin.title, origin.thumbnail)))
        Origin.Kind.PLAYLIST -> nav.open(Route.Playlist(PlaylistRef(origin.id, origin.title, null, origin.thumbnail)))
        Origin.Kind.MY_PLAYLIST -> origin.id.toLongOrNull()?.let { nav.open(Route.MyPlaylist(it)) }
        Origin.Kind.LIKED -> nav.open(Route.Liked)
        Origin.Kind.DOWNLOADS -> nav.open(Route.Downloaded)
        Origin.Kind.MIX -> (listOfNotNull(feed?.discover) + feed?.mixes.orEmpty()).firstOrNull { it.id == origin.id }?.let { nav.open(Route.MixPage(it)) }
        Origin.Kind.SONG, Origin.Kind.RADIO -> scope.launch {
            val song = MusicDb.songs(listOf(origin.id)).firstOrNull() ?: return@launch
            if (origin.kind == Origin.Kind.RADIO) Music.startRadio(song) else Music.play(listOf(song), origin = origin)
        }
        Origin.Kind.SEARCH -> Unit
    }
}

@Composable
private fun ColdStartCard(onPick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth().padding(16.dp),
    ) {
        Column(Modifier.padding(20.dp)) {
            Text(stringResource(R.string.cold_start_title), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(6.dp))
            Text(stringResource(R.string.cold_start_text), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(16.dp))
            Button(onClick = onPick) { Text(stringResource(R.string.pick_artists)) }
        }
    }
}

/** First launch: artists the user likes (followed), to start the mixes from. */
@Composable
private fun ArtistPicker(modifier: Modifier, onDone: () -> Unit) {
    val followed by MusicDb.followed.collectAsStateWithLifecycle()
    var query by rememberSaveable { mutableStateOf("") }
    var searched by rememberSaveable { mutableStateOf("") }
    var country by rememberSaveable { mutableStateOf("EG") }
    val focus = LocalFocusManager.current
    val artists = load(searched to country) {
        if (searched.isNotBlank()) Catalog.search(searched, "artists").filterIsInstance<ArtistRef>() else Catalog.chartArtists(country)
    }
    val countries = listOf("EG" to R.string.chart_egypt, "FR" to R.string.chart_france, "US" to R.string.chart_us, "ZZ" to R.string.chart_world)
    BackHandler(onBack = onDone)  // back to Home, not out of the app
    Column(modifier.fillMaxSize().statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.pick_artists_title), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text(stringResource(R.string.pick_artists_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Button(onClick = onDone, enabled = followed.isNotEmpty()) { Text(stringResource(R.string.done)) }
        }
        TextField(
            value = query, onValueChange = { query = it },
            placeholder = { Text(stringResource(R.string.search_artists)) },
            leadingIcon = { Icon(AppIcons.Search, contentDescription = null) },
            singleLine = true, shape = RoundedCornerShape(28.dp),
            colors = TextFieldDefaults.colors(
                focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh, unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
            ),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { focus.clearFocus(); searched = query.trim() }),
            modifier = Modifier.fillMaxWidth().padding(16.dp),
        )
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(countries) { (code, label) ->
                FilterChip(
                    selected = searched.isBlank() && country == code,
                    onClick = { country = code; searched = ""; query = "" },
                    label = { Text(stringResource(label)) }, shape = RoundedCornerShape(50),
                    colors = FilterChipDefaults.filterChipColors(selectedContainerColor = MaterialTheme.colorScheme.primary, selectedLabelColor = Color.White),
                )
            }
        }
        when {
            artists.failed -> LoadError(artists.retry)
            artists.value == null -> Loading()
            else -> LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                contentPadding = PaddingValues(16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                items(artists.value, key = { it.id }) { a ->
                    val on = a.id in followed
                    Column(Modifier.clip(RoundedCornerShape(8.dp)).clickable { MusicDb.setFollowed(a, !on) }, horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(contentAlignment = Alignment.Center) {
                            Thumbnail(
                                sized(a.thumbnail, 226),
                                Modifier.fillMaxWidth().aspectRatio(1f).clip(CircleShape)
                                    .then(if (on) Modifier.border(3.dp, MaterialTheme.colorScheme.primary, CircleShape) else Modifier),
                                seed = a.name, icon = AppIcons.Person,
                            )
                            if (on) {
                                Box(Modifier.size(34.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary), contentAlignment = Alignment.Center) {
                                    Icon(AppIcons.Check, contentDescription = null, tint = Color.White)
                                }
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(a.name, style = MaterialTheme.typography.labelLarge, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                    }
                }
            }
        }
    }
}
