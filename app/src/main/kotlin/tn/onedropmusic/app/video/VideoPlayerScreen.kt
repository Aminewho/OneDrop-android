package tn.onedropmusic.app.video

import android.view.TextureView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import tn.onedropmusic.app.R
import tn.onedropmusic.app.player.RoundToggle
import tn.onedropmusic.app.player.SkipButton
import tn.onedropmusic.app.player.Waveform
import tn.onedropmusic.app.player.formatTime
import tn.onedropmusic.app.ui.AppIcons
import tn.onedropmusic.app.ui.RepeatButton

/**
 * The video open ([VideoPlayer]), full screen over the tabs: the video as large as it fits, under it
 * the sound's waveform with the A-B loop, the transport, the tempo. A tap on the video hides the
 * rest (and shows it again). It pauses when the app is left or the screen goes off.
 */
@Composable
fun VideoPlayerScreen(onClose: () -> Unit) {
    val ui by VideoPlayer.state.collectAsStateWithLifecycle()
    val video = ui.video ?: return
    var controls by rememberSaveable { mutableStateOf(true) }

    var position by remember { mutableDoubleStateOf(0.0) }
    LaunchedEffect(video.id) {
        while (true) {
            withFrameNanos { }
            position = VideoPlayer.position()
            VideoPlayer.checkLoop(position)
        }
    }

    // The app left or the screen off (ON_STOP for both): paused.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) VideoPlayer.pause() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    // The screen stays on while it plays (no touch for minutes while practising).
    val view = LocalView.current
    DisposableEffect(ui.playing) {
        view.keepScreenOn = ui.playing
        onDispose { view.keepScreenOn = false }
    }

    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize().background(Color.Black).statusBarsPadding().navigationBarsPadding()) {
        AnimatedVisibility(controls, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
            Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onClose) {
                    Icon(AppIcons.Down, contentDescription = stringResource(R.string.back), modifier = Modifier.size(30.dp), tint = Color.White)
                }
                SiteLogo(video.site, Modifier.size(22.dp))
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(video.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall, color = Color.White)
                    video.subtitle?.let {
                        Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                    }
                }
            }
        }

        // The video: as large as it fits, its shape kept. A tap shows or hides the rest.
        Box(
            Modifier.weight(1f).fillMaxWidth()
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { controls = !controls },
            contentAlignment = Alignment.Center,
        ) {
            key(video.id) {
                AndroidView(
                    factory = { context -> TextureView(context).also(VideoPlayer::attach) },
                    onRelease = VideoPlayer::detach,
                    modifier = Modifier.aspectRatio(ui.aspect.coerceIn(0.2f, 5f)),
                )
            }
            when {
                ui.error != null -> Text(
                    stringResource(R.string.video_player_error, ui.error ?: ""), color = Color.White, textAlign = TextAlign.Center,
                    modifier = Modifier.padding(32.dp),
                )
                !ui.ready -> CircularProgressIndicator()
            }
        }

        AnimatedVisibility(controls, enter = expandVertically(expandFrom = Alignment.Top) + fadeIn(), exit = shrinkVertically(shrinkTowards = Alignment.Top) + fadeOut()) {
            Controls(ui, position)
        }
    }
}

@Composable
private fun Controls(ui: VideoPlayer.UiState, position: Double) {
    val colors = MaterialTheme.colorScheme
    // A Surface, for its content colour: the icons drawn without one are black on black.
    Surface(color = colors.background, modifier = Modifier.fillMaxWidth()) { Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
        Surface(shape = RoundedCornerShape(18.dp), color = colors.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                Waveform(
                    peaks = ui.peaks,
                    duration = ui.duration,
                    position = position,
                    loopOn = ui.loopOn,
                    loopA = ui.loopA,
                    loopB = ui.loopB,
                    onSeek = VideoPlayer::seek,
                    onMoveLoopPoint = VideoPlayer::setLoopPoint,
                    modifier = Modifier.fillMaxWidth().height(64.dp),
                )
                Row(Modifier.fillMaxWidth().padding(top = 2.dp)) {
                    Text(formatTime(position), style = MaterialTheme.typography.labelMedium)
                    Spacer(Modifier.weight(1f))
                    Text(formatTime(ui.duration), style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            RoundToggle(AppIcons.Loop, stringResource(R.string.loop), on = ui.loopOn, onClick = VideoPlayer::toggleLoop)
            SkipButton(back = true, label = stringResource(R.string.back_5)) { VideoPlayer.skip(-5.0) }
            Box(
                Modifier.size(68.dp).clip(CircleShape).background(colors.primary)
                    .clickable(onClickLabel = stringResource(if (ui.playing) R.string.pause else R.string.play), onClick = VideoPlayer::togglePlay),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    if (ui.playing) AppIcons.Pause else AppIcons.Play,
                    contentDescription = stringResource(if (ui.playing) R.string.pause else R.string.play),
                    tint = Color.White, modifier = Modifier.size(34.dp),
                )
            }
            SkipButton(back = false, label = stringResource(R.string.forward_5)) { VideoPlayer.skip(+5.0) }
            Spacer(Modifier.size(48.dp))  // the stem player's metronome is here; the row stays centred
        }
        if (ui.loopOn) {
            Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                FilledTonalButton(onClick = { VideoPlayer.setLoopPoint(true, position) }, contentPadding = PaddingValues(horizontal = 16.dp)) {
                    Text(stringResource(R.string.loop_set_a))
                }
                Text(
                    "${formatTime(ui.loopA)} – ${formatTime(ui.loopB)}",
                    modifier = Modifier.weight(1f), textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.labelLarge, color = colors.primary,
                )
                FilledTonalButton(onClick = { VideoPlayer.setLoopPoint(false, position) }, contentPadding = PaddingValues(horizontal = 16.dp)) {
                    Text(stringResource(R.string.loop_set_b))
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        TempoRow(ui.tempo)
    } }
}

/** The tempo on one line (the video needs the height): − 75 % +, the pitch kept; Reset when changed. */
@Composable
private fun TempoRow(tempo: Int) {
    val colors = MaterialTheme.colorScheme
    val changed = tempo != 100
    Surface(shape = RoundedCornerShape(18.dp), color = colors.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.tempo), style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant)
                Text(stringResource(R.string.video_tempo_pitch), style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant.copy(alpha = 0.7f))
            }
            if (changed) {
                Text(
                    stringResource(R.string.reset), style = MaterialTheme.typography.labelMedium, color = colors.primary,
                    modifier = Modifier.clip(RoundedCornerShape(50)).clickable(onClick = VideoPlayer::resetTempo).padding(horizontal = 10.dp, vertical = 6.dp),
                )
                Spacer(Modifier.width(6.dp))
            }
            RepeatButton(AppIcons.Minus, stringResource(R.string.slower), { VideoPlayer.changeTempo(-5) }, enabled = tempo > VideoPlayer.MIN_TEMPO, size = 36.dp)
            Text(
                stringResource(R.string.video_tempo_value, tempo),
                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center,
                color = if (changed) colors.primary else colors.onSurface,
                modifier = Modifier.widthIn(min = 72.dp),
            )
            RepeatButton(AppIcons.Plus, stringResource(R.string.faster), { VideoPlayer.changeTempo(+5) }, enabled = tempo < 100, size = 36.dp)
        }
    }
}
