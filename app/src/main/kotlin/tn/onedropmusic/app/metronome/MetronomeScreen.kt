package tn.onedropmusic.app.metronome

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import tn.onedropmusic.app.R
import tn.onedropmusic.app.player.formatBpm
import tn.onedropmusic.app.ui.AppIcons
import tn.onedropmusic.app.ui.RepeatButton
import tn.onedropmusic.app.ui.ScreenTitle
import kotlin.math.roundToInt

/**
 * The metronome tab: the beats of a bar (tap one: normal → accent → silent), the BPM (− / +, held
 * to run, a slider), tap tempo, start / stop, the song's BPM; then the desktop's settings.
 * [songBpm]: the open song's BPM at its current speed, if any.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MetronomeScreen(songBpm: Double?, modifier: Modifier = Modifier) {
    val s by Metronome.state.collectAsStateWithLifecycle()
    val colors = MaterialTheme.colorScheme
    // The beat being heard, every frame while it runs.
    var beat by remember { mutableIntStateOf(-1) }
    LaunchedEffect(s.running) {
        beat = -1
        while (s.running) {
            withFrameNanos { }
            beat = Metronome.heardBeat()
        }
    }

    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        ScreenTitle(stringResource(R.string.metronome))
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.height(12.dp))
            BeatDots(s.levels, beat)
            Spacer(Modifier.height(6.dp))
            Text(stringResource(R.string.metronome_pattern_hint), style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)

            Spacer(Modifier.height(20.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                RepeatButton(AppIcons.Minus, stringResource(R.string.slower), { Metronome.nudge(-1) }, enabled = s.bpm > Metronome.MIN_BPM, size = 56.dp)
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(s.bpm.toString(), fontSize = 88.sp, fontWeight = FontWeight.Bold, letterSpacing = (-3).sp, lineHeight = 92.sp)
                    Text(stringResource(R.string.bpm), style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant)
                }
                RepeatButton(AppIcons.Plus, stringResource(R.string.faster), { Metronome.nudge(+1) }, enabled = s.bpm < Metronome.MAX_BPM, size = 56.dp)
            }
            Slider(
                value = s.bpm.toFloat(),
                onValueChange = { Metronome.setBpm(it.roundToInt()) },
                valueRange = Metronome.MIN_BPM.toFloat()..Metronome.MAX_BPM.toFloat(),
                modifier = Modifier.fillMaxWidth(),
            )

            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                SideButton(AppIcons.Tap, stringResource(R.string.tap_tempo), highlighted = s.tapped, onClick = Metronome::tap)
                val running = s.running
                val scale by animateFloatAsState(if (running) 1.06f else 1f, label = "start")
                Box(
                    Modifier.size(88.dp).scale(scale).clip(CircleShape).background(colors.primary)
                        .clickable(onClickLabel = stringResource(if (running) R.string.metronome_stop else R.string.metronome_start)) { Metronome.toggle() },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        if (running) AppIcons.Stop else AppIcons.Play,
                        contentDescription = stringResource(if (running) R.string.metronome_stop else R.string.metronome_start),
                        tint = Color.White, modifier = Modifier.size(42.dp),
                    )
                }
                SideButton(
                    AppIcons.Note,
                    songBpm?.let { stringResource(R.string.song_bpm_value, formatBpm(it)) } ?: stringResource(R.string.song_bpm),
                    enabled = songBpm != null,
                    onClick = { songBpm?.let(Metronome::setFromSong) },
                )
            }
            if (s.failed) {
                Spacer(Modifier.height(8.dp))
                Text(stringResource(R.string.metronome_failed), color = colors.error, style = MaterialTheme.typography.bodySmall)
            }

            Spacer(Modifier.height(24.dp))
            Surface(shape = RoundedCornerShape(24.dp), color = colors.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Label(stringResource(R.string.beats_per_measure))
                    Choice(Metronome.BEATS.map { it.toString() }, Metronome.BEATS.indexOf(s.beats)) { Metronome.setBeats(Metronome.BEATS[it]) }
                    Spacer(Modifier.height(6.dp))
                    Label(stringResource(R.string.clicks_per_beat))
                    Choice(Metronome.SUBDIVISIONS.map { it.toString() }, Metronome.SUBDIVISIONS.indexOf(s.subdivision)) {
                        Metronome.setSubdivision(Metronome.SUBDIVISIONS[it])
                    }
                    Spacer(Modifier.height(6.dp))
                    Label(stringResource(R.string.click_sound))
                    Choice(
                        listOf(stringResource(R.string.sound_classic), stringResource(R.string.sound_wood), stringResource(R.string.sound_beep)),
                        s.sound.ordinal,
                    ) { Metronome.setSound(Metronome.Sound.entries[it]) }
                    Spacer(Modifier.height(6.dp))
                    Label(stringResource(R.string.click_volume))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(AppIcons.Volume, contentDescription = null, tint = colors.onSurfaceVariant, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Slider(value = s.volume, onValueChange = Metronome::setVolume, modifier = Modifier.weight(1f))
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

/** The bar's beats: big for an accent, hollow when silent, lit when heard; tap to change one. */
@Composable
private fun BeatDots(levels: List<Int>, heard: Int) {
    val colors = MaterialTheme.colorScheme
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
        levels.forEachIndexed { i, level ->
            val lit = i == heard
            val size = when (level) {
                Metronome.ACCENT -> 40.dp
                Metronome.NORMAL -> 30.dp
                else -> 24.dp
            }
            val fill by animateColorAsState(
                when {
                    lit && level != Metronome.SILENT -> colors.primary
                    level == Metronome.SILENT -> Color.Transparent
                    level == Metronome.ACCENT -> colors.onSurface.copy(alpha = 0.55f)
                    else -> colors.onSurface.copy(alpha = 0.28f)
                },
                animationSpec = tween(if (lit) 0 else 180),
                label = "beat",
            )
            val label = stringResource(
                when (level) {
                    Metronome.ACCENT -> R.string.beat_accent
                    Metronome.NORMAL -> R.string.beat_normal
                    else -> R.string.beat_silent
                },
                i + 1,
            )
            Box(Modifier.size(44.dp).clickable(onClickLabel = label) { Metronome.cycleLevel(i) }, contentAlignment = Alignment.Center) {
                Box(
                    Modifier.size(size).scale(if (lit) 1.15f else 1f).clip(CircleShape).background(fill)
                        .border(2.dp, if (level == Metronome.SILENT) colors.outline else Color.Transparent, CircleShape)
                        .semantics { contentDescription = label },
                )
            }
        }
    }
}

@Composable
private fun SideButton(icon: ImageVector, label: String, onClick: () -> Unit, enabled: Boolean = true, highlighted: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    val background by animateColorAsState(if (highlighted) colors.primary.copy(alpha = 0.35f) else colors.surfaceContainerHighest, label = "side")
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.width(96.dp)) {
        Box(
            Modifier.size(60.dp).clip(CircleShape).background(background).clickable(enabled = enabled, onClickLabel = label, onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = if (enabled) colors.onSurface else colors.onSurface.copy(alpha = 0.3f), modifier = Modifier.size(26.dp))
        }
        Spacer(Modifier.height(6.dp))
        Text(
            label, style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center, maxLines = 2,
            color = if (enabled) colors.onSurfaceVariant else colors.onSurfaceVariant.copy(alpha = 0.4f),
        )
    }
}

@Composable
private fun Label(text: String) {
    Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Choice(options: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        options.forEachIndexed { i, option ->
            SegmentedButton(
                selected = i == selected,
                onClick = { onSelect(i) },
                shape = SegmentedButtonDefaults.itemShape(i, options.size),
                icon = {},
                colors = SegmentedButtonDefaults.colors(
                    activeContainerColor = MaterialTheme.colorScheme.primary,
                    activeContentColor = Color.White,
                    activeBorderColor = MaterialTheme.colorScheme.primary,
                ),
            ) { Text(option, maxLines = 1) }
        }
    }
}
