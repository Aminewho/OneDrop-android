package tn.onedropmusic.app.library

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import tn.onedropmusic.app.R
import tn.onedropmusic.app.player.formatBpm
import tn.onedropmusic.app.player.formatTime
import tn.onedropmusic.app.separate.Jobs
import tn.onedropmusic.app.separate.Models
import tn.onedropmusic.app.ui.AppIcons
import tn.onedropmusic.app.ui.Artwork
import tn.onedropmusic.app.ui.InfoChip
import tn.onedropmusic.app.ui.ScreenTitle
import tn.onedropmusic.app.ui.Thumbnail
import tn.onedropmusic.app.ui.youTubeThumbnail

/** The songs separated, the ones being added above them; open one, or delete it (its menu, or a long press). */
@Composable
fun LibraryScreen(
    tracks: List<Track>,
    jobs: List<Jobs.Job>,
    playingId: String?,
    onOpen: (Track) -> Unit,
    onDelete: (Track) -> Unit,
    onSearch: () -> Unit,
    onCancelJob: (String) -> Unit,
    onDismissJob: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var toDelete by remember { mutableStateOf<Track?>(null) }
    LazyColumn(modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
        item { ScreenTitle(stringResource(R.string.app_name), logo = true) }
        if (jobs.isNotEmpty()) {
            item { SectionLabel(stringResource(R.string.in_progress)) }
            items(jobs, key = { "job-" + it.id }) { job ->
                JobCard(job, onCancel = { onCancelJob(job.id) }, onDismiss = { onDismissJob(job.id) })
            }
        }
        if (tracks.isEmpty()) {
            if (jobs.isEmpty()) item { EmptyLibrary(onSearch) }
        } else {
            item { SectionLabel(pluralLabel(tracks.size)) }
            items(tracks, key = { it.id }) { track ->
                TrackRow(track, playing = track.id == playingId, onOpen = { onOpen(track) }, onDelete = { toDelete = track })
            }
        }
    }
    toDelete?.let { track ->
        AlertDialog(
            onDismissRequest = { toDelete = null },
            title = { Text(stringResource(R.string.delete_title)) },
            text = { Text(stringResource(R.string.delete_text, track.title)) },
            confirmButton = {
                TextButton(onClick = { onDelete(track); toDelete = null }) {
                    Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { toDelete = null }) { Text(stringResource(R.string.cancel)) } },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        )
    }
}

@Composable
private fun pluralLabel(n: Int) = if (n == 1) stringResource(R.string.one_song) else stringResource(R.string.n_songs, n)

@Composable
private fun SectionLabel(text: String) {
    Text(
        text.uppercase(),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 6.dp),
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TrackRow(track: Track, playing: Boolean, onOpen: () -> Unit, onDelete: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    var menu by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth()
            .combinedClickable(onClick = onOpen, onLongClick = onDelete, onLongClickLabel = stringResource(R.string.delete))
            .padding(start = 20.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Artwork(track, Modifier.size(60.dp).clip(RoundedCornerShape(14.dp)))
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                track.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall,
                color = if (playing) colors.primary else colors.onSurface,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                track.key?.let { InfoChip(it) }
                track.bpm?.let { InfoChip(stringResource(R.string.bpm_value, formatBpm(it))) }
                Text(formatTime(track.duration), style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
            }
        }
        Box {
            IconButton(onClick = { menu = true }) {
                Icon(AppIcons.More, contentDescription = stringResource(R.string.more), tint = colors.onSurfaceVariant)
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, containerColor = colors.surfaceContainerHigh) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.delete)) },
                    leadingIcon = { Icon(AppIcons.Delete, contentDescription = null) },
                    onClick = { menu = false; onDelete() },
                )
            }
        }
    }
}

/** A song being added: what it's doing, how far, Cancel; or why it failed. */
@Composable
private fun JobCard(job: Jobs.Job, onCancel: () -> Unit, onDismiss: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(20.dp), color = colors.surfaceContainer,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Thumbnail(youTubeThumbnail(job.id), Modifier.size(52.dp).clip(RoundedCornerShape(12.dp)), seed = job.title)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(job.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                val percent = " ${(job.progress * 100).toInt()} %"
                val stage = when (job.stage) {
                    Jobs.Stage.QUEUED -> stringResource(R.string.stage_queued)
                    Jobs.Stage.MODELS -> stringResource(R.string.stage_models, Models.TOTAL_MB) + percent
                    Jobs.Stage.DOWNLOADING -> stringResource(R.string.stage_downloading) + percent
                    Jobs.Stage.PREPARING -> stringResource(R.string.stage_preparing)
                    Jobs.Stage.SEPARATING -> stringResource(R.string.stage_separating) + percent
                    Jobs.Stage.CHORDS -> stringResource(R.string.stage_chords)
                    Jobs.Stage.DONE -> stringResource(R.string.stage_done)
                    Jobs.Stage.FAILED -> stringResource(R.string.stage_failed, job.message ?: "")
                    Jobs.Stage.CANCELLED -> stringResource(R.string.stage_cancelled)
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    stage, style = MaterialTheme.typography.bodySmall, maxLines = 3,
                    color = if (job.stage == Jobs.Stage.FAILED) colors.error else colors.onSurfaceVariant,
                )
                if (job.active) {
                    Spacer(Modifier.height(8.dp))
                    val bar = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp))
                    if (job.stage == Jobs.Stage.PREPARING || job.stage == Jobs.Stage.CHORDS || job.stage == Jobs.Stage.QUEUED) {
                        LinearProgressIndicator(bar, trackColor = colors.surfaceContainerHighest, strokeCap = StrokeCap.Round)
                    } else {
                        LinearProgressIndicator(
                            progress = { job.progress }, modifier = bar, trackColor = colors.surfaceContainerHighest,
                            strokeCap = StrokeCap.Round, gapSize = 0.dp, drawStopIndicator = {},
                        )
                    }
                }
            }
            Spacer(Modifier.width(4.dp))
            if (job.active) {
                TextButton(onClick = onCancel) { Text(stringResource(R.string.cancel)) }
            } else {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.dismiss)) }
            }
        }
    }
}

@Composable
private fun EmptyLibrary(onSearch: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Image(painterResource(R.drawable.logo_drop), contentDescription = null, modifier = Modifier.size(width = 84.dp, height = 120.dp))
        Spacer(Modifier.height(20.dp))
        Text(stringResource(R.string.library_empty_title), style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(R.string.library_empty), textAlign = TextAlign.Center,
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(24.dp))
        Button(onClick = onSearch) {
            Icon(AppIcons.Search, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.find_a_song))
        }
    }
}
