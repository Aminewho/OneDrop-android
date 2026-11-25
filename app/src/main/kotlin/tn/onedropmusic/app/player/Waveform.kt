package tn.onedropmusic.app.player

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.max

/**
 * The song's waveform (the mix), the part already played in the primary color, the playhead, and
 * the A-B loop. Tap or drag to move the playhead; with the loop on, a drag that starts on A or B
 * moves that marker instead.
 */
@Composable
fun Waveform(
    peaks: FloatArray,
    duration: Double,
    position: Double,
    loopOn: Boolean,
    loopA: Double,
    loopB: Double,
    onSeek: (Double) -> Unit,
    onMoveLoopPoint: (isA: Boolean, seconds: Double) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val grab = with(LocalDensity.current) { 24.dp.toPx() }
    val state by rememberUpdatedState(Triple(loopOn, loopA, loopB))
    val seek by rememberUpdatedState(onSeek)
    val moveLoop by rememberUpdatedState(onMoveLoopPoint)
    val length by rememberUpdatedState(duration)

    Canvas(
        modifier.pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown()
                val width = size.width.toFloat()
                fun secondsAt(x: Float) = (x / width).coerceIn(0f, 1f) * length
                val (on, a, b) = state
                val ax = (a / length * width).toFloat()
                val bx = (b / length * width).toFloat()
                // Which marker, if the touch starts on one (the nearer of the two).
                val marker: Boolean? = when {
                    !on || length <= 0 -> null
                    abs(down.position.x - ax) <= grab && abs(down.position.x - ax) <= abs(down.position.x - bx) -> true
                    abs(down.position.x - bx) <= grab -> false
                    else -> null
                }
                fun apply(x: Float) {
                    if (marker != null) moveLoop(marker, secondsAt(x)) else seek(secondsAt(x))
                }
                apply(down.position.x)
                horizontalDrag(down.id) { change ->
                    change.consume()
                    apply(change.position.x)
                }
            }
        },
    ) {
        if (duration <= 0) return@Canvas
        val played = (position / duration).toFloat().coerceIn(0f, 1f)
        if (loopOn) {
            val ax = (loopA / duration).toFloat() * size.width
            val bx = (loopB / duration).toFloat() * size.width
            drawRect(colors.primary.copy(alpha = 0.12f), Offset(ax, 0f), Size(bx - ax, size.height))
        }
        drawBars(peaks, played, colors.primary, colors.onSurfaceVariant.copy(alpha = 0.45f))
        if (loopOn) {
            for (t in listOf(loopA, loopB)) {
                val x = (t / duration).toFloat() * size.width
                drawLine(colors.primary, Offset(x, 0f), Offset(x, size.height), strokeWidth = 2.dp.toPx())
                drawCircle(colors.primary, radius = 5.dp.toPx(), center = Offset(x, 5.dp.toPx()))
            }
        }
        val px = played * size.width
        drawLine(colors.onSurface, Offset(px, 0f), Offset(px, size.height), strokeWidth = 2.dp.toPx())
    }
}

private fun DrawScope.drawBars(peaks: FloatArray, played: Float, playedColor: androidx.compose.ui.graphics.Color, restColor: androidx.compose.ui.graphics.Color) {
    val buckets = peaks.size / 2
    if (buckets == 0) return
    val bars = max(1, (size.width / 3.dp.toPx()).toInt())  // one bar every 3 dp
    val barWidth = size.width / bars
    val mid = size.height / 2
    for (bar in 0 until bars) {
        val from = bar * buckets / bars
        val to = max(from + 1, (bar + 1) * buckets / bars)
        var lo = 0f
        var hi = 0f
        for (i in from until to) {
            lo = minOf(lo, peaks[2 * i])
            hi = maxOf(hi, peaks[2 * i + 1])
        }
        val x = bar * barWidth + barWidth / 2
        val top = mid - hi * mid * 0.95f
        val bottom = mid - lo * mid * 0.95f
        drawLine(
            if (x / size.width <= played) playedColor else restColor,
            Offset(x, top), Offset(x, max(bottom, top + 1.dp.toPx())),
            strokeWidth = barWidth * 0.6f,
        )
    }
}
