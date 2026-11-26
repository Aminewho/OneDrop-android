package tn.onedropmusic.app.separate

import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tn.onedropmusic.app.R
import tn.onedropmusic.app.player.formatTime
import tn.onedropmusic.app.ui.AppIcons
import tn.onedropmusic.app.ui.Thumbnail
import tn.onedropmusic.app.youtube.YouTube
import java.io.File
import java.util.UUID

/** Adding a song: a YouTube search (or a pasted link), or a file from the phone. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddScreen(inLibrary: (String) -> Boolean, onBack: () -> Unit, onQueued: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current
    var query by rememberSaveable { mutableStateOf("") }
    var results by remember { mutableStateOf<List<YouTube.Video>?>(null) }
    var searching by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    fun search() {
        if (query.isBlank() || searching) return
        keyboard?.hide()
        searching = true
        error = null
        scope.launch {
            runCatching { withContext(Dispatchers.IO) { YouTube.lookup(context, query) } }
                .onSuccess { results = it }
                .onFailure { error = it.message ?: it.javaClass.simpleName }
            searching = false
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
                error = context.getString(R.string.import_failed)
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.add_song)) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(AppIcons.Back, stringResource(R.string.back)) } },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text(stringResource(R.string.search_hint)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { search() }),
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Button(onClick = ::search, enabled = query.isNotBlank() && !searching) { Text(stringResource(R.string.search)) }
            }
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = { importFile.launch(arrayOf("audio/*")) }, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.import_file))
            }
            Spacer(Modifier.height(8.dp))
            when {
                searching -> Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                error != null -> Text(stringResource(R.string.search_failed, error ?: ""), color = MaterialTheme.colorScheme.error)
                results?.isEmpty() == true -> Text(stringResource(R.string.no_results), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(results.orEmpty(), key = { it.id }) { video ->
                    VideoRow(video, inLibrary(video.id)) {
                        Jobs.add(context, Jobs.Job(id = video.id, title = video.title, source = Jobs.Source.YouTube(video.id)))
                        onQueued()
                    }
                }
            }
        }
    }
}

@Composable
private fun VideoRow(video: YouTube.Video, inLibrary: Boolean, onSeparate: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Thumbnail(video.thumbnail, Modifier.size(width = 96.dp, height = 54.dp).clip(RoundedCornerShape(6.dp)))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(video.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
            val details = listOfNotNull(video.channel, video.durationSeconds?.let { formatTime(it.toDouble()) })
            Text(details.joinToString(" · "), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(8.dp))
        FilledTonalButton(onClick = onSeparate, enabled = !inLibrary) {
            Text(stringResource(if (inLibrary) R.string.in_library else R.string.separate))
        }
    }
}

/** Copies an imported file into the app's cache (the job reads it later, maybe after the picker's permission is gone). */
private fun copyImport(context: android.content.Context, uri: Uri): Jobs.Job? = runCatching {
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
