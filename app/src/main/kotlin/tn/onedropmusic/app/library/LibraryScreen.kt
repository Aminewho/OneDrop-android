package tn.onedropmusic.app.library

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import tn.onedropmusic.app.separate.Jobs
import tn.onedropmusic.app.separate.Models
import tn.onedropmusic.app.R
import tn.onedropmusic.app.player.formatBpm
import tn.onedropmusic.app.player.formatTime

/** A song being added: what it's doing, how far, Cancel; or why it failed. */
@Composable
private fun JobRow(job: Jobs.Job, onCancel: () -> Unit, onDismiss: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(job.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
                val stage = when (job.stage) {
                    Jobs.Stage.QUEUED -> stringResource(R.string.stage_queued)
                    Jobs.Stage.MODELS -> stringResource(R.string.stage_models, Models.TOTAL_MB) + " ${(job.progress * 100).toInt()} %"
                    Jobs.Stage.DOWNLOADING -> stringResource(R.string.stage_downloading) + " ${(job.progress * 100).toInt()} %"
                    Jobs.Stage.PREPARING -> stringResource(R.string.stage_preparing)
                    Jobs.Stage.SEPARATING -> stringResource(R.string.stage_separating) + " ${(job.progress * 100).toInt()} %"
                    Jobs.Stage.CHORDS -> stringResource(R.string.stage_chords)
                    Jobs.Stage.DONE -> stringResource(R.string.stage_done)
                    Jobs.Stage.FAILED -> stringResource(R.string.stage_failed, job.message ?: "")
                    Jobs.Stage.CANCELLED -> stringResource(R.string.stage_cancelled)
                }
                Text(
                    stage, style = MaterialTheme.typography.bodySmall,
                    color = if (job.stage == Jobs.Stage.FAILED) colors.error else colors.onSurfaceVariant,
                )
            }
            if (job.active) {
                TextButton(onClick = onCancel) { Text(stringResource(R.string.cancel)) }
            } else {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.dismiss)) }
            }
        }
        if (job.active) {
            Spacer(Modifier.height(6.dp))
            if (job.stage == Jobs.Stage.PREPARING || job.stage == Jobs.Stage.CHORDS || job.stage == Jobs.Stage.QUEUED) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            } else {
                LinearProgressIndicator(progress = { job.progress }, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun LibraryScreen(
    tracks: List<Track>,
    jobs: List<Jobs.Job>,
    onOpen: (Track) -> Unit,
    onDelete: (Track) -> Unit,
    onAdd: () -> Unit,
    onCancelJob: (String) -> Unit,
    onDismissJob: (String) -> Unit,
) {
    var toDelete by remember { mutableStateOf<Track?>(null) }
    Scaffold(
        topBar = { TopAppBar(title = { Text(stringResource(R.string.library)) }) },
        floatingActionButton = {
            FloatingActionButton(onClick = onAdd, containerColor = MaterialTheme.colorScheme.primary) {
                Text("+", fontSize = 28.sp, color = MaterialTheme.colorScheme.onPrimary)
            }
        },
    ) { padding ->
        if (tracks.isEmpty() && jobs.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(padding).padding(32.dp), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.library_empty), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            return@Scaffold
        }
        LazyColumn(Modifier.fillMaxSize().padding(padding)) {
            items(jobs, key = { "job-" + it.id }) { job ->
                JobRow(job, onCancel = { onCancelJob(job.id) }, onDismiss = { onDismissJob(job.id) })
                HorizontalDivider()
            }
            items(tracks, key = { it.id }) { track ->
                Column(
                    Modifier.fillMaxWidth()
                        .combinedClickable(onClick = { onOpen(track) }, onLongClick = { toDelete = track })
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(track.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
                    val details = listOfNotNull(
                        formatTime(track.duration),
                        track.key,
                        track.bpm?.let { stringResource(R.string.bpm_value, formatBpm(it)) },
                    )
                    Text(details.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                HorizontalDivider()
            }
        }
    }
    toDelete?.let { track ->
        AlertDialog(
            onDismissRequest = { toDelete = null },
            title = { Text(stringResource(R.string.delete_title)) },
            text = { Text(stringResource(R.string.delete_text, track.title)) },
            confirmButton = {
                TextButton(onClick = { onDelete(track); toDelete = null }) { Text(stringResource(R.string.delete)) }
            },
            dismissButton = { TextButton(onClick = { toDelete = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}
