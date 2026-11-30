package tn.onedropmusic.app.youtube

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import tn.onedropmusic.app.R
import tn.onedropmusic.app.player.formatTime
import tn.onedropmusic.app.ui.AppIcons
import tn.onedropmusic.app.ui.Thumbnail

/** The YouTube result being listened to, above the tabs: pause / play, where it is (drag to move), close. */
@Composable
fun ListenBar(s: Listen.State, modifier: Modifier = Modifier) {
    val video = s.video ?: return
    val colors = MaterialTheme.colorScheme
    var position by remember { mutableIntStateOf(0) }
    var dragging by remember { mutableStateOf(false) }
    var dragValue by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(video.id, s.playing) {
        do {
            if (!dragging) position = Listen.position()
            delay(250)
        } while (s.playing)
    }
    Surface(
        shape = RoundedCornerShape(18.dp), color = colors.surfaceContainerHigh, shadowElevation = 8.dp,
        modifier = modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
    ) {
        Column(Modifier.padding(start = 8.dp, end = 4.dp, top = 8.dp, bottom = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Thumbnail(video.thumbnail, Modifier.size(42.dp).clip(RoundedCornerShape(10.dp)), seed = video.title)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.listening), style = MaterialTheme.typography.labelSmall, color = colors.primary)
                    Text(video.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                }
                when {
                    s.loading -> Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                    }
                    s.error == null -> IconButton(onClick = { if (s.playing) Listen.pause() else Listen.play() }) {
                        Icon(
                            if (s.playing) AppIcons.Pause else AppIcons.Play,
                            contentDescription = stringResource(if (s.playing) R.string.pause else R.string.play),
                            modifier = Modifier.size(28.dp),
                        )
                    }
                }
                IconButton(onClick = Listen::stop) { Icon(AppIcons.Close, contentDescription = stringResource(R.string.close)) }
            }
            when {
                s.error != null -> Text(
                    stringResource(R.string.listen_failed), style = MaterialTheme.typography.bodySmall, color = colors.error,
                    modifier = Modifier.padding(start = 4.dp, top = 4.dp, bottom = 8.dp),
                )
                !s.loading && s.duration > 0 -> Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 4.dp, end = 8.dp)) {
                    val shown = if (dragging) dragValue else position.toFloat()
                    Text(formatTime(shown / 1000.0), style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                    Slider(
                        value = shown.coerceIn(0f, s.duration.toFloat()),
                        onValueChange = { dragging = true; dragValue = it },
                        onValueChangeFinished = {
                            Listen.seek(dragValue.toInt())
                            position = dragValue.toInt()
                            dragging = false
                        },
                        valueRange = 0f..s.duration.toFloat(),
                        modifier = Modifier.weight(1f).padding(horizontal = 8.dp).height(28.dp),
                    )
                    Text(formatTime(s.duration / 1000.0), style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                }
                else -> Spacer(Modifier.height(4.dp))
            }
        }
    }
}
