package tn.onedropmusic.app.music.ui

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tn.onedropmusic.app.R
import tn.onedropmusic.app.music.ArtistRef
import tn.onedropmusic.app.music.Catalog
import tn.onedropmusic.app.music.Item
import tn.onedropmusic.app.music.Mood
import tn.onedropmusic.app.music.MusicDb
import tn.onedropmusic.app.music.Name
import tn.onedropmusic.app.music.Origin
import tn.onedropmusic.app.music.SearchAll
import tn.onedropmusic.app.music.Song
import tn.onedropmusic.app.music.player.Music
import tn.onedropmusic.app.music.sized
import tn.onedropmusic.app.separate.Jobs
import tn.onedropmusic.app.ui.AppIcons
import tn.onedropmusic.app.ui.ScreenTitle
import tn.onedropmusic.app.ui.Thumbnail
import tn.onedropmusic.app.video.VideoActions
import tn.onedropmusic.app.video.VideoLink
import tn.onedropmusic.app.video.VideoLinkButtons
import tn.onedropmusic.app.youtube.YouTube
import java.io.File
import java.util.UUID

/** What the results show. */
private enum class Kind(val label: Int, val filter: String) {
    ALL(R.string.filter_all, "all"),
    SONGS(R.string.filter_songs, "songs"),
    ARTISTS(R.string.filter_artists, "artists"),
    ALBUMS(R.string.filter_albums, "albums"),
    PLAYLISTS(R.string.filter_playlists, "playlists"),
    VIDEOS(R.string.filter_videos, "videos"),
}

/** The search, kept while the app runs (the tab can be left and come back to). */
private object SearchState {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    var query by mutableStateOf("")
    /** The query the results are for. */
    var submitted by mutableStateOf("")
    var kind by mutableStateOf(Kind.ALL)
    var all by mutableStateOf<SearchAll?>(null)
    var list by mutableStateOf<List<Item>?>(null)
    var searching by mutableStateOf(false)
    var failed by mutableStateOf(false)
    var suggestions by mutableStateOf<List<String>>(emptyList())
    var job: Job? = null

    fun run(text: String, k: Kind = kind) {
        val q = text.trim()
        if (q.isEmpty()) return
        query = q
        submitted = q
        kind = k
        searching = true
        failed = false
        job?.cancel()
        job = scope.launch {
            runCatching {
                if (isLink(q)) {
                    // A pasted YouTube link (or id): that video.
                    val songs = withContext(Dispatchers.IO) { YouTube.lookup(Catalog.appContext, q) }.map { v ->
                        Song(v.id, v.title, listOfNotNull(v.channel?.let { Name(null, it) }), duration = v.durationSeconds, thumbnail = v.thumbnail, isVideo = true)
                    }
                    all = SearchAll(null, songs)
                    list = songs
                } else if (k == Kind.ALL) {
                    all = Catalog.searchAll(q)
                } else {
                    list = Catalog.search(q, k.filter)
                }
            }.onFailure { failed = true }
            searching = false
        }
    }

    private val link = Regex("(?:youtube\\.com/|youtu\\.be/)|^[A-Za-z0-9_-]{11}$")
    fun isLink(q: String) = link.containsMatchIn(q) && !q.contains(' ')
}

@Composable
fun SearchScreen(onImported: () -> Unit, modifier: Modifier = Modifier) {
    val s = SearchState
    val nav = LocalNav.current
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val scope = rememberCoroutineScope()
    var focused by remember { mutableStateOf(false) }
    var importError by remember { mutableStateOf(false) }

    // Suggestions while typing (after a pause), not for a pasted link.
    LaunchedEffect(s.query, focused) {
        if (!focused || s.query.isBlank() || s.query == s.submitted || SearchState.isLink(s.query)) {
            s.suggestions = emptyList()
            return@LaunchedEffect
        }
        delay(250)
        s.suggestions = runCatching { Catalog.suggestions(s.query) }.getOrDefault(emptyList())
    }

    val importFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val job = withContext(Dispatchers.IO) { copyImport(context, uri) }
            if (job != null) {
                Jobs.add(context, job)
                onImported()
            } else {
                importError = true
            }
        }
    }

    fun submit(text: String) {
        keyboard?.hide()
        focus.clearFocus()
        // An Instagram link: that video, to practise with (a YouTube link still finds the song).
        VideoLink.find(text)?.takeIf { it.site == VideoLink.Site.INSTAGRAM }?.let { link ->
            s.query = ""
            VideoActions.add(context, link, nav)
            return
        }
        s.run(text)
    }

    Column(modifier.fillMaxSize()) {
        ScreenTitle(stringResource(R.string.search))
        SearchField(
            s.query,
            onChange = { s.query = it },
            onSearch = { submit(s.query) },
            onClear = {
                s.query = ""
                s.submitted = ""
                s.all = null
                s.list = null
            },
            onFocus = { focused = it },
        )
        val typing = focused && s.query != s.submitted
        when {
            typing && s.query.isBlank() -> RecentSearches(onOpen = { item -> focus.clearFocus(); openResult(nav, item, s.submitted) })
            typing -> Suggestions(s.suggestions, onPick = ::submit)
            s.submitted.isNotEmpty() -> Results(onImport = { importFile.launch(arrayOf("audio/*")) })
            else -> BrowseAll(
                importError = importError,
                onImport = { importFile.launch(arrayOf("audio/*")) },
                onMood = { nav.open(Route.MoodPage(it)) },
            )
        }
    }
}

/** A result tapped: a song plays (then songs like it), anything else opens; remembered in recent searches. */
private fun openResult(nav: Navigator, item: Item, query: String) {
    MusicDb.addRecentSearch(item)
    if (item is Song) {
        Music.play(listOf(item), origin = Origin(Origin.Kind.SONG, item.id, item.title, item.thumbnail))
    } else {
        nav.open(item)
    }
}

@Composable
private fun SearchField(query: String, onChange: (String) -> Unit, onSearch: () -> Unit, onClear: () -> Unit, onFocus: (Boolean) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val requester = remember { FocusRequester() }
    TextField(
        value = query,
        onValueChange = onChange,
        placeholder = { Text(stringResource(R.string.search_hint)) },
        leadingIcon = { Icon(AppIcons.Search, contentDescription = null) },
        trailingIcon = {
            if (query.isNotEmpty()) {
                IconButton(onClick = onClear) { Icon(AppIcons.Close, contentDescription = stringResource(R.string.clear)) }
            }
        },
        singleLine = true,
        shape = RoundedCornerShape(28.dp),
        colors = TextFieldDefaults.colors(
            focusedContainerColor = colors.surfaceContainerHigh,
            unfocusedContainerColor = colors.surfaceContainerHigh,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
        ),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { onSearch() }),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).focusRequester(requester).onFocusChanged { onFocus(it.isFocused) },
    )
}

@Composable
private fun Suggestions(list: List<String>, onPick: (String) -> Unit) {
    LazyColumn(contentPadding = PaddingValues(vertical = 8.dp)) {
        items(list) { text ->
            Row(Modifier.fillMaxWidth().clickable { onPick(text) }.padding(horizontal = 20.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(AppIcons.Search, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(16.dp))
                Text(text, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun RecentSearches(onOpen: (Item) -> Unit) {
    val changes by MusicDb.changes.collectAsStateWithLifecycle()
    var recent by remember { mutableStateOf<List<Item>>(emptyList()) }
    LaunchedEffect(changes) { recent = MusicDb.recentSearches() }
    LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
        if (recent.isNotEmpty()) item { SectionTitle(stringResource(R.string.recent_searches)) }
        items(recent, key = { it.javaClass.simpleName + it.id }) { item ->
            ItemRow(item, onClick = { onOpen(item) }) {
                IconButton(onClick = { MusicDb.removeRecentSearch(item) }) {
                    Icon(AppIcons.Close, contentDescription = stringResource(R.string.remove), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        if (recent.isNotEmpty()) {
            item {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    TextButton(onClick = { MusicDb.clearRecentSearches() }) { Text(stringResource(R.string.clear_recent_searches)) }
                }
            }
        }
    }
}

@Composable
private fun Results(onImport: () -> Unit) {
    val s = SearchState
    val nav = LocalNav.current
    Column {
        if (!SearchState.isLink(s.submitted)) {
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(Kind.entries) { k ->
                    FilterChip(
                        selected = s.kind == k,
                        onClick = { if (s.kind != k) s.run(s.submitted, k) },
                        label = { Text(stringResource(k.label)) },
                        shape = RoundedCornerShape(50),
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primary,
                            selectedLabelColor = Color.White,
                        ),
                    )
                }
            }
        }
        when {
            s.searching -> Loading()
            s.failed -> LoadError { s.run(s.submitted) }
            else -> {
                val (top, items) = if (s.kind == Kind.ALL || SearchState.isLink(s.submitted)) {
                    s.all?.top to s.all?.items.orEmpty()
                } else {
                    null to s.list.orEmpty()
                }
                if (top == null && items.isEmpty()) {
                    Text(
                        stringResource(R.string.no_results), color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(32.dp),
                    )
                } else {
                    LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
                        top?.let { t -> item { TopResult(t) { openResult(nav, t, s.submitted) } } }
                        items(items, key = { it.javaClass.simpleName + it.id }) { item ->
                            if (item is Song) {
                                SongRow(item, onClick = { openResult(nav, item, s.submitted) }, subtitle = itemSubtitle(item))
                            } else {
                                ItemRow(item, onClick = { openResult(nav, item, s.submitted) })
                            }
                        }
                        item {
                            Box(Modifier.fillMaxWidth().padding(top = 8.dp), contentAlignment = Alignment.Center) {
                                AssistChip(
                                    onClick = onImport,
                                    label = { Text(stringResource(R.string.import_file)) },
                                    leadingIcon = { Icon(AppIcons.Folder, contentDescription = null, modifier = Modifier.size(AssistChipDefaults.IconSize)) },
                                    shape = RoundedCornerShape(50),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TopResult(item: Item, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick),
    ) {
        Column(Modifier.padding(16.dp)) {
            Thumbnail(
                sized(item.thumbnail, 272), Modifier.size(92.dp).clip(if (item is ArtistRef) CircleShape else RoundedCornerShape(6.dp)),
                seed = item.title, icon = iconFor(item),
            )
            Spacer(Modifier.height(14.dp))
            Text(item.title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(itemSubtitle(item), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** No search yet: a video from Instagram or YouTube, import a file, and the genres and moods to browse. */
@Composable
private fun BrowseAll(importError: Boolean, onImport: () -> Unit, onMood: (Mood) -> Unit) {
    val moods = load(Unit) { Catalog.moods() }
    LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
        item {
            VideoLinkButtons(Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 8.dp))
            Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                AssistChip(
                    onClick = onImport,
                    label = { Text(stringResource(R.string.import_file)) },
                    leadingIcon = { Icon(AppIcons.Folder, contentDescription = null, modifier = Modifier.size(AssistChipDefaults.IconSize)) },
                    shape = RoundedCornerShape(50),
                )
            }
            if (importError) {
                Text(stringResource(R.string.import_failed), color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 20.dp))
            }
        }
        val list = moods.value
        when {
            moods.failed -> item { LoadError(moods.retry) }
            list == null -> item { Loading() }
            else -> list.groupBy { it.group }.forEach { (group, entries) ->
                item { SectionTitle(group) }
                items(entries.chunked(2)) { pair ->
                    Row(Modifier.padding(horizontal = 16.dp, vertical = 5.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        pair.forEach { mood -> MoodTile(mood, Modifier.weight(1f)) { onMood(mood) } }
                        if (pair.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
private fun MoodTile(mood: Mood, modifier: Modifier, onClick: () -> Unit) {
    val hue = ((mood.title.hashCode() % 360) + 360) % 360
    Box(
        modifier.height(72.dp).clip(RoundedCornerShape(8.dp)).background(Color.hsv(hue.toFloat(), 0.55f, 0.55f)).clickable(onClick = onClick)
            .padding(12.dp),
    ) {
        Text(mood.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = Color.White)
    }
}

/** Copies an imported file into the app's cache (the job reads it later, maybe after the picker's permission is gone). */
private fun copyImport(context: Context, uri: Uri): Jobs.Job? = runCatching {
    val resolver = context.contentResolver
    val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
        if (c.moveToFirst()) c.getString(0) else null
    } ?: "audio"
    val id = "import-" + UUID.randomUUID().toString()
    val dir = File(context.cacheDir, "imports").apply { mkdirs() }
    val file = File(dir, id + "." + name.substringAfterLast('.', "bin"))
    resolver.openInputStream(uri)!!.use { input -> file.outputStream().use { input.copyTo(it) } }
    Jobs.Job(id = id, title = name.substringBeforeLast('.'), source = Jobs.Source.LocalFile(file.absolutePath))
}.getOrNull()
