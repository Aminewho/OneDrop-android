package tn.onedropmusic.app.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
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
import tn.onedropmusic.app.ui.AppIcons
import tn.onedropmusic.app.ui.Artwork

/** The song open, above the tabs: play / pause, how far; tap to open the player. */
@Composable
fun MiniPlayer(ui: Playback.UiState, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val track = ui.track ?: return
    val colors = MaterialTheme.colorScheme
    var position by remember { mutableDoubleStateOf(0.0) }
    LaunchedEffect(track.id, ui.playing, ui.loading) {
        do {
            position = Playback.position()
            delay(250)
        } while (ui.playing)
    }
    Surface(
        shape = RoundedCornerShape(18.dp), color = colors.surfaceContainerHigh, shadowElevation = 8.dp,
        modifier = modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
    ) {
        Column(Modifier.clickable(onClickLabel = stringResource(R.string.open_player), onClick = onOpen)) {
            Row(Modifier.padding(start = 8.dp, end = 4.dp, top = 8.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Artwork(track, Modifier.size(42.dp).clip(RoundedCornerShape(10.dp)))
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(track.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                    val details = listOfNotNull(ui.shownKey, ui.bpm?.let { stringResource(R.string.bpm_value, formatBpm(it)) })
                    if (details.isNotEmpty()) {
                        Text(details.joinToString(" · "), maxLines = 1, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                    }
                }
                if (ui.loading) {
                    Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp) }
                } else {
                    IconButton(onClick = Playback::togglePlay) {
                        Icon(
                            if (ui.playing) AppIcons.Pause else AppIcons.Play,
                            contentDescription = stringResource(if (ui.playing) R.string.pause else R.string.play),
                            modifier = Modifier.size(28.dp),
                        )
                    }
                }
            }
            val progress = if (ui.duration > 0) (position / ui.duration).toFloat().coerceIn(0f, 1f) else 0f
            Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp).height(3.dp).clip(RoundedCornerShape(2.dp)).background(colors.surfaceContainerHighest)) {
                Box(Modifier.fillMaxWidth(progress).fillMaxHeight().background(colors.primary))
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}
