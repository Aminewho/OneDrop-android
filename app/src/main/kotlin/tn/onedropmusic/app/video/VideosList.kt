package tn.onedropmusic.app.video

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import tn.onedropmusic.app.R
import tn.onedropmusic.app.music.ui.LocalNav
import tn.onedropmusic.app.player.formatTime
import tn.onedropmusic.app.ui.AppIcons
import tn.onedropmusic.app.ui.Thumbnail

/** Library › Videos: the videos being downloaded (progress, Cancel), then the videos, newest first. */
@Composable
fun VideosList(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val nav = LocalNav.current
    val jobs by VideoDownloads.jobs.collectAsStateWithLifecycle()
    val changed by VideoDownloads.changed.collectAsStateWithLifecycle()
    var videos by remember { mutableStateOf<List<Video>?>(null) }
    LaunchedEffect(changed) { videos = withContext(Dispatchers.IO) { Videos.list(context) } }
    val playing by VideoPlayer.state.collectAsStateWithLifecycle()
    var toDelete by remember { mutableStateOf<Video?>(null) }
    val list = rememberLazyListState()
    // A download just added: its card in view. The list keeps its first row in place when rows come
    // in above it, so a shared link's card was above the screen.
    val newest = jobs.maxOfOrNull { it.serial }
    LaunchedEffect(newest) { if (newest != null) list.scrollToItem(0) }

    LazyColumn(modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(top = 4.dp, bottom = 16.dp)) {
        items(jobs, key = { "job-" + it.id }) { job ->
            JobCard(job, onCancel = { VideoDownloads.cancel(context, job.id) }, onDismiss = { VideoDownloads.dismiss(job.id) })
        }
        val shown = videos
        if (shown != null && shown.isEmpty() && jobs.isEmpty()) item { EmptyVideos() }
        items(shown.orEmpty(), key = { it.id }) { video ->
            VideoRow(
                video,
                playing = playing.video?.id == video.id,
                onOpen = {
                    VideoPlayer.open(context, video)
                    nav.showVideoPlayer()
                },
                onDelete = { toDelete = video },
            )
        }
    }
    toDelete?.let { video ->
        AlertDialog(
            onDismissRequest = { toDelete = null },
            title = { Text(stringResource(R.string.video_delete_title)) },
            text = { Text(stringResource(R.string.video_delete_text, video.title)) },
            confirmButton = {
                TextButton(onClick = {
                    toDelete = null
                    if (VideoPlayer.state.value.video?.id == video.id) {
                        nav.videoPlayer = false
                        VideoPlayer.close()
                    }
                    Videos.delete(video)
                    VideoDownloads.libraryChanged()
                }) { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { toDelete = null }) { Text(stringResource(R.string.cancel)) } },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun VideoRow(video: Video, playing: Boolean, onOpen: () -> Unit, onDelete: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    var menu by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth()
            .combinedClickable(onClick = onOpen, onLongClick = onDelete, onLongClickLabel = stringResource(R.string.delete))
            .padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box {
            // The site's picture of it (a frame of the video when it gave none).
            Thumbnail(video.cover.absolutePath, Modifier.size(64.dp).clip(RoundedCornerShape(12.dp)), seed = video.id)
            Box(
                Modifier.align(Alignment.BottomEnd).padding(3.dp).size(20.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.6f)),
                contentAlignment = Alignment.Center,
            ) { SiteLogo(video.site, Modifier.size(13.dp)) }
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                video.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall,
                color = if (playing) colors.primary else colors.onSurface,
            )
            video.subtitle?.let {
                Text(it, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
            if (video.duration > 0) {
                Text(formatTime(video.duration), style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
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

/** A video being downloaded: how far, Cancel; or why it failed. */
@Composable
private fun JobCard(job: VideoDownloads.Job, onCancel: () -> Unit, onDismiss: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(20.dp), color = colors.surfaceContainer,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(52.dp).clip(RoundedCornerShape(12.dp)).background(colors.surfaceContainerHighest), contentAlignment = Alignment.Center) {
                SiteLogo(job.link.site, Modifier.size(28.dp))
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    stringResource(if (job.link.site == VideoLink.Site.INSTAGRAM) R.string.video_job_instagram else R.string.video_job_youtube),
                    maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall,
                )
                val stage = when (job.stage) {
                    VideoDownloads.Stage.QUEUED -> stringResource(R.string.stage_queued)
                    VideoDownloads.Stage.DOWNLOADING -> stringResource(R.string.stage_downloading) + " ${(job.progress * 100).toInt()} %"
                    VideoDownloads.Stage.FINISHING -> stringResource(R.string.video_stage_finishing)
                    VideoDownloads.Stage.DONE -> stringResource(R.string.video_stage_done)
                    VideoDownloads.Stage.FAILED -> stringResource(R.string.stage_failed, job.message ?: "")
                    VideoDownloads.Stage.CANCELLED -> stringResource(R.string.stage_cancelled)
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    stage, style = MaterialTheme.typography.bodySmall, maxLines = 3,
                    color = if (job.stage == VideoDownloads.Stage.FAILED) colors.error else colors.onSurfaceVariant,
                )
                if (job.active) {
                    Spacer(Modifier.height(8.dp))
                    val bar = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp))
                    if (job.stage == VideoDownloads.Stage.DOWNLOADING && job.progress > 0f) {
                        LinearProgressIndicator(
                            progress = { job.progress }, modifier = bar, trackColor = colors.surfaceContainerHighest,
                            strokeCap = StrokeCap.Round, gapSize = 0.dp, drawStopIndicator = {},
                        )
                    } else {
                        LinearProgressIndicator(bar, trackColor = colors.surfaceContainerHighest, strokeCap = StrokeCap.Round)
                    }
                }
            }
            Spacer(Modifier.width(4.dp))
            // While it's being saved: neither (Cancel no longer stops it, it's nearly done).
            if (job.cancellable) {
                TextButton(onClick = onCancel) { Text(stringResource(R.string.cancel)) }
            } else if (!job.active) {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.dismiss)) }
            }
        }
    }
}

@Composable
private fun EmptyVideos() {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(stringResource(R.string.videos_empty_title), style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(R.string.videos_empty), textAlign = TextAlign.Center,
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(24.dp))
        VideoLinkButtons()
    }
}
