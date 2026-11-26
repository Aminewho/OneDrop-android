package tn.onedropmusic.app.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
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
import tn.onedropmusic.app.music.Transpose
import tn.onedropmusic.app.ui.AppIcons
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayerScreen(vm: PlayerViewModel, onBack: () -> Unit) {
    val ui by vm.state.collectAsStateWithLifecycle()
    val track = ui.track ?: return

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

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(track.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                        val details = listOfNotNull(ui.shownKey, ui.bpm?.let { stringResource(R.string.bpm_value, formatBpm(it)) })
                        if (details.isNotEmpty()) {
                            Text(details.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(AppIcons.Back, contentDescription = stringResource(R.string.back)) }
                },
            )
        },
    ) { padding ->
        when {
            ui.loading -> Column(
                Modifier.fillMaxSize().padding(padding),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                CircularProgressIndicator()
                Spacer(Modifier.height(16.dp))
                Text(stringResource(R.string.player_preparing), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            ui.error != null -> Box(Modifier.fillMaxSize().padding(padding).padding(24.dp), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.player_error, ui.error ?: ""), textAlign = TextAlign.Center)
            }
            else -> Column(
                Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            ) {
                if (track.chords.isNotEmpty()) {
                    ChordStrip(track.chords, position, ui.semitones, ui.shownKey)
                    Spacer(Modifier.height(12.dp))
                }
                Waveform(
                    peaks = ui.waveform,
                    duration = ui.duration,
                    position = position,
                    loopOn = ui.loopOn,
                    loopA = ui.loopA,
                    loopB = ui.loopB,
                    onSeek = vm::seek,
                    onMoveLoopPoint = vm::setLoopPoint,
                    modifier = Modifier.fillMaxWidth().height(96.dp),
                )
                Row(Modifier.fillMaxWidth()) {
                    Text(formatTime(position), style = MaterialTheme.typography.labelMedium)
                    Spacer(Modifier.weight(1f))
                    Text(formatTime(ui.duration), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.height(8.dp))
                Transport(ui, vm)
                if (ui.loopOn) LoopRow(ui, vm, position)
                Spacer(Modifier.height(12.dp))
                val bpm = ui.bpm
                Stepper(
                    label = stringResource(R.string.tempo),
                    value = bpm?.let { stringResource(R.string.bpm_value, formatBpm(it)) } ?: stringResource(R.string.unknown),
                    changed = bpm != null && bpm != ui.originalBpm,
                    canDown = bpm != null && bpm > PlayerViewModel.MIN_BPM,
                    canUp = bpm != null && bpm < (ui.originalBpm ?: 0.0),
                    onDown = { vm.changeBpm(-1.0) },
                    onUp = { vm.changeBpm(+1.0) },
                    onReset = vm::resetBpm,
                )
                Stepper(
                    label = stringResource(R.string.key),
                    value = Transpose.formatSemitones(ui.semitones),
                    changed = ui.semitones != 0,
                    canDown = ui.semitones > Transpose.MIN_SEMITONES,
                    canUp = ui.semitones < Transpose.MAX_SEMITONES,
                    onDown = { vm.transpose(-1) },
                    onUp = { vm.transpose(+1) },
                    onReset = vm::resetTranspose,
                )
                Spacer(Modifier.height(12.dp))
                ui.stems.forEachIndexed { i, stem -> StemRow(stem, i, vm) }
                Spacer(Modifier.height(16.dp))
                Text(stats, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f))
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

@Composable
private fun Transport(ui: PlayerViewModel.UiState, vm: PlayerViewModel) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
        IconToggleButton(checked = ui.loopOn, onCheckedChange = { vm.toggleLoop() }) {
            Icon(
                AppIcons.Loop, contentDescription = stringResource(R.string.loop),
                tint = if (ui.loopOn) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        TextButton(onClick = { vm.skip(-5.0) }) { Text(stringResource(R.string.back_5), fontSize = 16.sp) }
        FilledIconButton(onClick = vm::togglePlay, modifier = Modifier.size(64.dp)) {
            Icon(
                if (ui.playing) AppIcons.Pause else AppIcons.Play,
                contentDescription = stringResource(if (ui.playing) R.string.pause else R.string.play),
                modifier = Modifier.size(32.dp),
            )
        }
        TextButton(onClick = { vm.skip(+5.0) }) { Text(stringResource(R.string.forward_5), fontSize = 16.sp) }
        Spacer(Modifier.width(48.dp))
    }
}

@Composable
private fun LoopRow(ui: PlayerViewModel.UiState, vm: PlayerViewModel, position: Double) {
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedButton(onClick = { vm.setLoopPoint(true, position) }) { Text(stringResource(R.string.loop_set_a)) }
        Text(
            "${formatTime(ui.loopA)} – ${formatTime(ui.loopB)}",
            modifier = Modifier.weight(1f),
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
        )
        OutlinedButton(onClick = { vm.setLoopPoint(false, position) }) { Text(stringResource(R.string.loop_set_b)) }
    }
}

@Composable
private fun Stepper(
    label: String,
    value: String,
    changed: Boolean,
    canDown: Boolean,
    canUp: Boolean,
    onDown: () -> Unit,
    onUp: () -> Unit,
    onReset: () -> Unit,
) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, modifier = Modifier.width(72.dp), style = MaterialTheme.typography.labelLarge)
        FilledTonalButton(onClick = onDown, enabled = canDown, modifier = Modifier.size(width = 48.dp, height = 40.dp), contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
            Text("−", fontSize = 20.sp)
        }
        Text(
            value,
            modifier = Modifier.weight(1f),
            textAlign = TextAlign.Center,
            fontWeight = if (changed) FontWeight.Bold else FontWeight.Normal,
            color = if (changed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
        )
        FilledTonalButton(onClick = onUp, enabled = canUp, modifier = Modifier.size(width = 48.dp, height = 40.dp), contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
            Text("+", fontSize = 20.sp)
        }
        TextButton(onClick = onReset, enabled = changed) { Text(stringResource(R.string.reset)) }
    }
}

@Composable
private fun StemRow(stem: PlayerViewModel.StemState, index: Int, vm: PlayerViewModel) {
    val name = when (stem.name) {
        "vocals" -> stringResource(R.string.stem_vocals)
        "drums" -> stringResource(R.string.stem_drums)
        "bass" -> stringResource(R.string.stem_bass)
        "other" -> stringResource(R.string.stem_other)
        "guitar" -> stringResource(R.string.stem_guitar)
        "piano" -> stringResource(R.string.stem_piano)
        else -> stem.name
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(name, modifier = Modifier.width(72.dp), style = MaterialTheme.typography.labelLarge)
        Slider(value = stem.gain, onValueChange = { vm.setStemGain(index, it) }, modifier = Modifier.weight(1f))
        Toggle(stringResource(R.string.mute_short), stem.muted) { vm.toggleMute(index) }
        Toggle(stringResource(R.string.solo_short), stem.solo) { vm.toggleSolo(index) }
    }
}

@Composable
private fun Toggle(text: String, on: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    TextButton(onClick = onClick, modifier = Modifier.padding(start = 4.dp).size(40.dp), contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
        Box(
            Modifier.size(32.dp).background(if (on) colors.primary else colors.surfaceVariant, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Text(text, color = if (on) colors.onPrimary else colors.onSurfaceVariant, fontWeight = FontWeight.Bold)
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
    Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(if (i > 0) text(chords[i - 1]) else "", Modifier.weight(1f), textAlign = TextAlign.Center, color = colors.onSurfaceVariant)
        Box(
            Modifier.weight(1.4f)
                .background(colors.primary.copy(alpha = if (i >= 0) 0.15f else 0f), RoundedCornerShape(8.dp))
                .border(1.dp, colors.primary.copy(alpha = if (i >= 0) 0.4f else 0f), RoundedCornerShape(8.dp))
                .padding(vertical = 6.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                if (i >= 0) text(chords[i]) else "–",
                fontSize = 26.sp, fontWeight = FontWeight.Bold,
                color = if (i >= 0) colors.primary else colors.onSurfaceVariant,
            )
        }
        Text(if (i >= 0 && i < chords.size - 1) text(chords[i + 1]) else "", Modifier.weight(1f), textAlign = TextAlign.Center, color = colors.onSurfaceVariant)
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
