package tn.onedropmusic.app.separate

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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tn.onedropmusic.app.R
import tn.onedropmusic.app.player.formatTime
import tn.onedropmusic.app.ui.AppIcons
import tn.onedropmusic.app.ui.InfoChip
import tn.onedropmusic.app.ui.ScreenTitle
import tn.onedropmusic.app.ui.Thumbnail
import tn.onedropmusic.app.youtube.Listen
import tn.onedropmusic.app.youtube.YouTube
import java.io.File
import java.util.UUID

/** The last search, kept while the app runs (the tab can be left and come back to). */
private object LastSearch {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    var query by mutableStateOf("")
    var results by mutableStateOf<List<YouTube.Video>?>(null)
    var searching by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
}

/**
 * Finding a song: a YouTube search (or a pasted link), each result to listen to (its audio only)
 * or separate; or a file from the phone.
 */
@Composable
fun SearchScreen(inLibrary: (String) -> Boolean, onQueued: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current
    val search = LastSearch
    var importError by remember { mutableStateOf(false) }
    val listen by Listen.state.collectAsStateWithLifecycle()

    // Listening stops with the screen, or when the app goes to the background.
    DisposableEffect(Unit) { onDispose { Listen.stop() } }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { Listen.stop() }

    fun runSearch() {
        if (search.query.isBlank() || search.searching) return
        keyboard?.hide()
        search.searching = true
        search.error = null
        val app = context.applicationContext
        search.scope.launch {
            runCatching { withContext(Dispatchers.IO) { YouTube.lookup(app, search.query) } }
                .onSuccess { search.results = it }
                .onFailure { search.error = it.message ?: it.javaClass.simpleName }
            search.searching = false
        }
    }

    val importFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val job = withContext(Dispatchers.IO) { copyImport(context, uri) }
            if (job != null) {
                Jobs.add(context, job)
                onQueued()
            } else {
                importError = true
            }
        }
    }

    Column(modifier.fillMaxSize()) {
        ScreenTitle(stringResource(R.string.search))
        SearchField(search.query, { search.query = it }, ::runSearch)
        Row(Modifier.padding(horizontal = 16.dp)) {
            AssistChip(
                onClick = { importFile.launch(arrayOf("audio/*")) },
                label = { Text(stringResource(R.string.import_file)) },
                leadingIcon = { Icon(AppIcons.Folder, contentDescription = null, modifier = Modifier.size(AssistChipDefaults.IconSize)) },
                shape = RoundedCornerShape(50),
            )
        }
        if (importError) Message(stringResource(R.string.import_failed), error = true)
        Box(Modifier.weight(1f)) {
            val results = search.results
            when {
                search.searching -> Box(Modifier.fillMaxWidth().padding(40.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                search.error != null -> Message(stringResource(R.string.search_failed, search.error ?: ""), error = true)
                results == null -> Message(stringResource(R.string.search_tip))
                results.isEmpty() -> Message(stringResource(R.string.no_results))
                else -> LazyColumn(contentPadding = PaddingValues(top = 4.dp, bottom = 12.dp)) {
                    items(results, key = { it.id }) { video ->
                        ResultRow(
                            video,
                            inLibrary = inLibrary(video.id),
                            listening = listen.video?.id == video.id,
                            loading = listen.video?.id == video.id && listen.loading,
                            playing = listen.video?.id == video.id && listen.playing,
                            onListen = { Listen.toggle(context, video) },
                            onSeparate = {
                                Listen.stop()
                                Jobs.add(context, Jobs.Job(id = video.id, title = video.title, source = Jobs.Source.YouTube(video.id)))
                                onQueued()
                            },
                        )
                    }
                }
            }
        }
        listen.video?.let { ListenBar(it, listen) }
    }
}

@Composable
private fun SearchField(query: String, onChange: (String) -> Unit, onSearch: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    TextField(
        value = query,
        onValueChange = onChange,
        placeholder = { Text(stringResource(R.string.search_hint)) },
        leadingIcon = { Icon(AppIcons.Search, contentDescription = null) },
        trailingIcon = {
            if (query.isNotEmpty()) {
                IconButton(onClick = { onChange("") }) { Icon(AppIcons.Close, contentDescription = stringResource(R.string.clear)) }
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
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
    )
}

@Composable
private fun Message(text: String, error: Boolean = false) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        textAlign = TextAlign.Center,
        color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 24.dp),
    )
}

@Composable
private fun ResultRow(
    video: YouTube.Video,
    inLibrary: Boolean,
    listening: Boolean,
    loading: Boolean,
    playing: Boolean,
    onListen: () -> Unit,
    onSeparate: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val listenLabel = stringResource(if (playing) R.string.pause else R.string.listen)
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(width = 136.dp, height = 77.dp).clip(RoundedCornerShape(14.dp)).clickable(onClickLabel = listenLabel, onClick = onListen)) {
            Thumbnail(video.thumbnail, Modifier.fillMaxSize(), seed = video.title)
            Box(
                Modifier.align(Alignment.Center).size(40.dp).clip(CircleShape)
                    .background(if (listening) colors.primary else Color.Black.copy(alpha = 0.55f)),
                contentAlignment = Alignment.Center,
            ) {
                if (loading) {
                    CircularProgressIndicator(Modifier.size(20.dp), color = Color.White, strokeWidth = 2.dp)
                } else {
                    Icon(if (playing) AppIcons.Pause else AppIcons.Play, contentDescription = listenLabel, tint = Color.White, modifier = Modifier.size(22.dp))
                }
            }
            video.durationSeconds?.let {
                Text(
                    formatTime(it.toDouble()), color = Color.White, style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.align(Alignment.BottomEnd).padding(5.dp).clip(RoundedCornerShape(4.dp))
                        .background(Color.Black.copy(alpha = 0.7f)).padding(horizontal = 4.dp, vertical = 1.dp),
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                video.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall,
                color = if (listening) colors.primary else colors.onSurface,
            )
            video.channel?.let {
                Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
            Spacer(Modifier.height(6.dp))
            if (inLibrary) {
                InfoChip(stringResource(R.string.in_library), color = colors.primary)
            } else {
                FilledTonalButton(
                    onClick = onSeparate, contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                    modifier = Modifier.height(34.dp),
                ) {
                    Icon(AppIcons.Split, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.separate), style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}

/** What's being listened to: pause / play, where it is (drag to move), close. */
@Composable
private fun ListenBar(video: YouTube.Video, s: Listen.State) {
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    var position by remember { mutableIntStateOf(0) }
    var duration by remember { mutableIntStateOf(0) }
    var dragging by remember { mutableStateOf(false) }
    var dragValue by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(video.id) {
        while (true) {
            if (!dragging) position = Listen.position()
            duration = Listen.duration()
            delay(250)
        }
    }
    Surface(
        shape = RoundedCornerShape(22.dp), color = colors.surfaceContainerHigh, shadowElevation = 6.dp,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Column(Modifier.padding(start = 12.dp, end = 4.dp, top = 10.dp, bottom = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Thumbnail(video.thumbnail, Modifier.size(44.dp).clip(RoundedCornerShape(10.dp)), seed = video.title)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.listening), style = MaterialTheme.typography.labelSmall, color = colors.primary)
                    Text(video.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                }
                if (s.loading) {
                    Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp) }
                } else if (s.error == null) {
                    IconButton(onClick = { Listen.toggle(context, video) }) {
                        Icon(if (s.playing) AppIcons.Pause else AppIcons.Play, contentDescription = stringResource(if (s.playing) R.string.pause else R.string.play))
                    }
                }
                IconButton(onClick = Listen::stop) { Icon(AppIcons.Close, contentDescription = stringResource(R.string.close)) }
            }
            when {
                s.error != null -> Text(
                    stringResource(R.string.listen_failed), style = MaterialTheme.typography.bodySmall, color = colors.error,
                    modifier = Modifier.padding(vertical = 6.dp),
                )
                !s.loading && duration > 0 -> Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(end = 8.dp)) {
                    val shown = if (dragging) dragValue else position.toFloat()
                    Text(formatTime(shown / 1000.0), style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                    Slider(
                        value = shown.coerceIn(0f, duration.toFloat()),
                        onValueChange = { dragging = true; dragValue = it },
                        onValueChangeFinished = {
                            Listen.seek(dragValue.toInt())
                            position = dragValue.toInt()
                            dragging = false
                        },
                        valueRange = 0f..duration.toFloat(),
                        modifier = Modifier.weight(1f).padding(horizontal = 8.dp).height(28.dp),
                    )
                    Text(formatTime(duration / 1000.0), style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                }
            }
        }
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
