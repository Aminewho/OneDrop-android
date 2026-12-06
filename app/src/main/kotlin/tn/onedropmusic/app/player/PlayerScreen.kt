package tn.onedropmusic.app.player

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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import tn.onedropmusic.app.R
import tn.onedropmusic.app.library.Chord
import tn.onedropmusic.app.metronome.Metronome
import tn.onedropmusic.app.music.Transpose
import tn.onedropmusic.app.ui.AppIcons
import tn.onedropmusic.app.ui.Artwork
import tn.onedropmusic.app.ui.InfoChip
import tn.onedropmusic.app.ui.LetterToggle
import tn.onedropmusic.app.ui.RepeatButton
import tn.onedropmusic.app.ui.stemColor
import kotlin.math.roundToInt

/** The song open, full screen over the tabs; [onClose] goes back to them (the song keeps playing). */
@Composable
fun PlayerScreen(vm: Playback, onClose: () -> Unit) {
    val ui by vm.state.collectAsStateWithLifecycle()
    val track = ui.track ?: return
    val colors = MaterialTheme.colorScheme

    // The playhead follows the audio every frame; the engine stops by itself at the end.
    var position by remember { mutableDoubleStateOf(0.0) }
    LaunchedEffect(vm, ui.loading) {
        while (true) {
            withFrameNanos { }
            position = vm.position()
            vm.syncPlaying()
        }
    }
    var stats by remember { mutableStateOf("") }
    LaunchedEffect(vm, ui.loading) {
        while (true) {
            stats = vm.stats()
            delay(1000)
        }
    }

    Box(Modifier.fillMaxSize().background(colors.background)) {
        Box(
            Modifier.fillMaxWidth().height(360.dp)
                .background(Brush.verticalGradient(listOf(colors.primary.copy(alpha = 0.30f), colors.primary.copy(alpha = 0.06f), Color.Transparent))),
        )
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onClose) {
                    Icon(AppIcons.Down, contentDescription = stringResource(R.string.back), modifier = Modifier.size(30.dp))
                }
                Text(
                    stringResource(R.string.now_playing), modifier = Modifier.weight(1f), textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant,
                )
                Spacer(Modifier.width(48.dp))
            }
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Artwork(track, Modifier.size(72.dp).clip(RoundedCornerShape(18.dp)))
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(track.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleLarge)
                        Spacer(Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            ui.shownKey?.let {
                                InfoChip(it, color = if (ui.semitones != 0) colors.primary else colors.onSurfaceVariant)
                            }
                            ui.bpm?.let {
                                InfoChip(stringResource(R.string.bpm_value, formatBpm(it)), color = if (it != ui.originalBpm) colors.primary else colors.onSurfaceVariant)
                            }
                        }
                    }
                }
                Spacer(Modifier.height(18.dp))
                when {
                    ui.loading -> Column(Modifier.fillMaxWidth().padding(vertical = 64.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator()
                        Spacer(Modifier.height(16.dp))
                        Text(stringResource(R.string.player_preparing), color = colors.onSurfaceVariant)
                    }
                    ui.error != null -> Text(
                        stringResource(R.string.player_error, ui.error ?: ""), textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(vertical = 48.dp),
                    )
                    else -> Content(ui, vm, track.chords, position, stats)
                }
            }
        }
    }
}

@Composable
private fun Content(ui: Playback.UiState, vm: Playback, chords: List<Chord>, position: Double, stats: String) {
    val colors = MaterialTheme.colorScheme
    if (chords.isNotEmpty()) {
        ChordStrip(chords, position, ui.semitones, ui.shownKey)
        Spacer(Modifier.height(14.dp))
    }
    Surface(shape = RoundedCornerShape(20.dp), color = colors.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Waveform(
                peaks = ui.waveform,
                duration = ui.duration,
                position = position,
                loopOn = ui.loopOn,
                loopA = ui.loopA,
                loopB = ui.loopB,
                onSeek = vm::seek,
                onMoveLoopPoint = vm::setLoopPoint,
                modifier = Modifier.fillMaxWidth().height(84.dp),
            )
            Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                Text(formatTime(position), style = MaterialTheme.typography.labelMedium)
                Spacer(Modifier.weight(1f))
                Text(formatTime(ui.duration), style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
            }
        }
    }
    Spacer(Modifier.height(14.dp))
    Transport(ui, vm)
    if (ui.loopOn) LoopRow(ui, vm, position)
    Spacer(Modifier.height(18.dp))

    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        val bpm = ui.bpm
        val original = ui.originalBpm
        ValueCard(
            label = stringResource(R.string.tempo),
            value = bpm?.let { formatBpm(it) } ?: stringResource(R.string.unknown),
            detail = when {
                bpm == null || original == null -> stringResource(R.string.bpm)
                bpm != original -> stringResource(R.string.bpm_percent, (bpm / original * 100).roundToInt())
                else -> stringResource(R.string.bpm)
            },
            changed = bpm != null && bpm != original,
            canDown = bpm != null && bpm > Playback.MIN_BPM,
            canUp = bpm != null && bpm < (original ?: 0.0),
            downLabel = stringResource(R.string.slower),
            upLabel = stringResource(R.string.faster),
            onDown = { vm.changeBpm(-1.0) },
            onUp = { vm.changeBpm(+1.0) },
            onReset = vm::resetBpm,
            modifier = Modifier.weight(1f),
        )
        ValueCard(
            label = stringResource(R.string.key),
            value = Transpose.formatSemitones(ui.semitones),
            detail = ui.shownKey ?: stringResource(R.string.semitones),
            changed = ui.semitones != 0,
            canDown = ui.semitones > Transpose.MIN_SEMITONES,
            canUp = ui.semitones < Transpose.MAX_SEMITONES,
            downLabel = stringResource(R.string.key_down),
            upLabel = stringResource(R.string.key_up),
            onDown = { vm.transpose(-1) },
            onUp = { vm.transpose(+1) },
            onReset = vm::resetTranspose,
            modifier = Modifier.weight(1f),
        )
    }
    Spacer(Modifier.height(22.dp))
    Text(
        stringResource(R.string.mixer).uppercase(), style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant,
        modifier = Modifier.padding(start = 4.dp, bottom = 6.dp),
    )
    Surface(shape = RoundedCornerShape(22.dp), color = colors.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(vertical = 6.dp)) {
            val anySolo = ui.stems.any { it.solo }
            ui.stems.forEachIndexed { i, stem -> StemRow(stem, i, vm, audible = !stem.muted && (!anySolo || stem.solo)) }
        }
    }
    Spacer(Modifier.height(16.dp))
    Text(stats, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant.copy(alpha = 0.5f))
    Spacer(Modifier.height(24.dp))
}

@Composable
private fun Transport(ui: Playback.UiState, vm: Playback) {
    val colors = MaterialTheme.colorScheme
    val metronome by Metronome.state.collectAsStateWithLifecycle()
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        RoundToggle(AppIcons.Loop, stringResource(R.string.loop), on = ui.loopOn, onClick = vm::toggleLoop)
        SkipButton(back = true, label = stringResource(R.string.back_5)) { vm.skip(-5.0) }
        Box(
            Modifier.size(76.dp).clip(CircleShape).background(colors.primary)
                .clickable(onClickLabel = stringResource(if (ui.playing) R.string.pause else R.string.play), onClick = vm::togglePlay),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                if (ui.playing) AppIcons.Pause else AppIcons.Play,
                contentDescription = stringResource(if (ui.playing) R.string.pause else R.string.play),
                tint = Color.White, modifier = Modifier.size(38.dp),
            )
        }
        SkipButton(back = false, label = stringResource(R.string.forward_5)) { vm.skip(+5.0) }
        // The metronome at the song's tempo as played (set from it when it starts here).
        RoundToggle(
            AppIcons.Metronome,
            stringResource(if (metronome.running) R.string.metronome_stop else R.string.metronome_start),
            on = metronome.running,
        ) {
            if (!metronome.running) ui.bpm?.let(Metronome::setFromSong)
            Metronome.toggle()
        }
    }
}

@Composable
internal fun RoundToggle(icon: ImageVector, label: String, on: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Box(
        Modifier.size(48.dp).clip(CircleShape).background(if (on) colors.primary.copy(alpha = 0.2f) else Color.Transparent)
            .clickable(onClickLabel = label, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = label, tint = if (on) colors.primary else colors.onSurfaceVariant)
    }
}

/** Material's "replay" with a 5 in it; mirrored for forward. */
@Composable
internal fun SkipButton(back: Boolean, label: String, onClick: () -> Unit) {
    Box(Modifier.size(56.dp).clip(CircleShape).clickable(onClickLabel = label, onClick = onClick), contentAlignment = Alignment.Center) {
        // Coloured here: outside a Surface the content colour is black (on the players' dark background).
        val color = MaterialTheme.colorScheme.onSurface
        Icon(
            AppIcons.Replay, contentDescription = label, tint = color,
            modifier = Modifier.size(36.dp).graphicsLayer { if (!back) scaleX = -1f },
        )
        Text("5", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = color, modifier = Modifier.padding(top = 4.dp))
    }
}

@Composable
private fun LoopRow(ui: Playback.UiState, vm: Playback, position: Double) {
    Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        FilledTonalButton(onClick = { vm.setLoopPoint(true, position) }, contentPadding = PaddingValues(horizontal = 16.dp)) {
            Text(stringResource(R.string.loop_set_a))
        }
        Text(
            "${formatTime(ui.loopA)} – ${formatTime(ui.loopB)}",
            modifier = Modifier.weight(1f),
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
        )
        FilledTonalButton(onClick = { vm.setLoopPoint(false, position) }, contentPadding = PaddingValues(horizontal = 16.dp)) {
            Text(stringResource(R.string.loop_set_b))
        }
    }
}

/** Tempo or key: the value, − / + (held to run), Reset when changed. */
@Composable
internal fun ValueCard(
    label: String,
    value: String,
    detail: String,
    changed: Boolean,
    canDown: Boolean,
    canUp: Boolean,
    downLabel: String,
    upLabel: String,
    onDown: () -> Unit,
    onUp: () -> Unit,
    onReset: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Surface(shape = RoundedCornerShape(20.dp), color = colors.surfaceContainer, modifier = modifier) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.height(24.dp)) {
                Text(label, style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant, modifier = Modifier.weight(1f))
                if (changed) {
                    Text(
                        stringResource(R.string.reset), style = MaterialTheme.typography.labelMedium, color = colors.primary,
                        modifier = Modifier.clip(RoundedCornerShape(50)).clickable(onClick = onReset).padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                RepeatButton(AppIcons.Minus, downLabel, onDown, enabled = canDown, size = 36.dp)
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        value, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, maxLines = 1,
                        color = if (changed) colors.primary else colors.onSurface,
                    )
                    Text(detail, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                RepeatButton(AppIcons.Plus, upLabel, onUp, enabled = canUp, size = 36.dp)
            }
        }
    }
}

@Composable
private fun StemRow(stem: Playback.StemState, index: Int, vm: Playback, audible: Boolean) {
    val name = when (stem.name) {
        "vocals" -> stringResource(R.string.stem_vocals)
        "drums" -> stringResource(R.string.stem_drums)
        "bass" -> stringResource(R.string.stem_bass)
        "other" -> stringResource(R.string.stem_other)
        "guitar" -> stringResource(R.string.stem_guitar)
        "piano" -> stringResource(R.string.stem_piano)
        else -> stem.name
    }
    val color = stemColor(stem.name)
    Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 10.dp, top = 2.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(color.copy(alpha = if (audible) 1f else 0.3f)))
        Spacer(Modifier.width(10.dp))
        Text(name, modifier = Modifier.width(60.dp), style = MaterialTheme.typography.labelLarge, maxLines = 1)
        Slider(
            value = stem.gain,
            onValueChange = { vm.setStemGain(index, it) },
            colors = SliderDefaults.colors(
                thumbColor = color, activeTrackColor = color, inactiveTrackColor = color.copy(alpha = 0.18f),
            ),
            modifier = Modifier.weight(1f).alpha(if (audible) 1f else 0.4f),
        )
        Spacer(Modifier.width(6.dp))
        LetterToggle(stringResource(R.string.mute_short), stem.muted, onColor = MaterialTheme.colorScheme.primary, contentDescription = stringResource(R.string.mute, name)) {
            vm.toggleMute(index)
        }
        Spacer(Modifier.width(6.dp))
        LetterToggle(stringResource(R.string.solo_short), stem.solo, onColor = Color(0xFFFBBF24), contentDescription = stringResource(R.string.solo, name)) {
            vm.toggleSolo(index)
        }
    }
}

/** The previous, current and next chord, transposed and written as a chart writes them (as the desktop's strip). */
@Composable
private fun ChordStrip(chords: List<Chord>, position: Double, semitones: Int, shownKey: String?) {
    val i = activeChord(chords, position)
    val spelling = Transpose.keySpelling(shownKey)
    fun text(c: Chord) = Transpose.formatChord(Transpose.transposeChord(c.label, semitones, spelling))
    val colors = MaterialTheme.colorScheme
    Surface(shape = RoundedCornerShape(20.dp), color = colors.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (i > 0) text(chords[i - 1]) else "", Modifier.weight(1f), textAlign = TextAlign.Center,
                color = colors.onSurfaceVariant, fontSize = 18.sp, maxLines = 1,
            )
            Box(
                Modifier.weight(1.5f).clip(RoundedCornerShape(14.dp))
                    .background(if (i >= 0) colors.primary.copy(alpha = 0.18f) else Color.Transparent)
                    .padding(vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    if (i >= 0) text(chords[i]) else "–",
                    fontSize = 34.sp, fontWeight = FontWeight.Bold, maxLines = 1,
                    color = if (i >= 0) colors.onSurface else colors.onSurfaceVariant,
                )
            }
            Text(
                if (i >= 0 && i < chords.size - 1) text(chords[i + 1]) else "", Modifier.weight(1f), textAlign = TextAlign.Center,
                color = colors.onSurfaceVariant, fontSize = 18.sp, maxLines = 1,
            )
        }
    }
}

/** The chord playing at [t], or -1. */
internal fun activeChord(chords: List<Chord>, t: Double): Int {
    var lo = 0
    var hi = chords.size - 1
    while (lo <= hi) {
        val mid = (lo + hi) / 2
        val c = chords[mid]
        when {
            t < c.start -> hi = mid - 1
            t >= c.end -> lo = mid + 1
            else -> return mid
        }
    }
    return -1
}

internal fun formatTime(seconds: Double): String {
    val s = seconds.coerceAtLeast(0.0).toInt()
    return "%d:%02d".format(s / 60, s % 60)
}

internal fun formatBpm(bpm: Double): String =
    if (bpm == bpm.roundToInt().toDouble()) bpm.roundToInt().toString() else "%.1f".format(bpm)
